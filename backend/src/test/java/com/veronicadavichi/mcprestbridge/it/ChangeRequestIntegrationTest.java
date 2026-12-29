package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.change.service.ChangeRequestService;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.notifications.NotificationEvent;
import com.veronicadavichi.mcprestbridge.notifications.RecordingNotificationPublisher;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 010 draft approval invariants R1-R7, six target×action combinations, masking,
 * list/mine/detail, reject/withdraw, rollback/retry and concurrency. Runs as the
 * dev ROOT principal; role/mode permissions are covered by
 * {@code ChangeRequestAuthIntegrationTest} in the JWT context.
 */
class ChangeRequestIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private ChangeRequestService changeRequestService;
    @Autowired
    private RecordingNotificationPublisher notifications;
    @Autowired
    private ConfigService configService;
    @Autowired
    private Clock clock;

    @BeforeEach
    void clean() {
        notifications.clear();
        jdbc().update("DELETE FROM mcp_change_request");
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_config");
        jdbc().update("DELETE FROM mcp_operation_log");
        jdbc().update("DELETE FROM mcp_user_notification");
        jdbc().update("DELETE FROM mcp_agent_audit");
        configService.invalidate(1L);
    }

    @AfterEach
    void restoreSharedContext() {
        clean();
    }

    @Test
    void createServiceApprovalMasksDraftAndAppliesAfterApproval() throws Exception {
        String draftId = null;
        Map<String, Object> draft = draftService("Order Service", "orders", "http://127.0.0.1:9/api",
                "orders api", true, List.of(authParam(null, "svc-secret-1", true)));
        String requestId = submit(createPayload("SERVICE", null, null, null, draft));

        // R1: nothing exists in mcp_service before approval.
        assertThat(count("SELECT COUNT(*) FROM mcp_service")).isZero();
        assertThat(ok(getPath("/api/v1/services?keyword=Order")).get("total").asLong()).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT dedup_key FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(requestId))).isEqualTo("C:SERVICE:order service");
        assertThat(jdbc().queryForObject(
                "SELECT status FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(requestId))).isEqualTo("PENDING");

        // Detail masks the draft sensitive value, for everyone.
        JsonNode detail = ok(getPath("/api/v1/change-requests/" + requestId));
        assertThat(detail.get("status").asString()).isEqualTo("PENDING");
        assertThat(detail.get("targetType").asString()).isEqualTo("SERVICE");
        assertThat(detail.get("action").asString()).isEqualTo("CREATE");
        assertThat(detail.get("targetName").asString()).isEqualTo("Order Service");
        assertThat(detail.get("requesterName").asString()).isEqualTo("dev");
        assertThat(detail.get("draft").get("authParams").get(0).get("value").asString()).isEqualTo("***");
        assertThat(detail.get("draft").get("authParams").get(0).get("sensitive").asBoolean()).isTrue();
        assertThat(detail.get("targetCurrent").isNull()).isTrue();
        assertThat(detail.get("targetMissing").asBoolean()).isFalse();
        draftId = detail.get("draft").get("name").asString();
        assertThat(draftId).isEqualTo("Order Service");

        // Audit has no secret; the REQUEST_SUBMITTED event is emitted after commit.
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'REQUEST_SUBMIT'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'REQUEST_SUBMIT' AND "
                + detailText() + " LIKE '%svc-secret-1%'")).isZero();
        assertThat(eventsFor(requestId)).extracting(NotificationEvent::type).containsExactly("REQUEST_SUBMITTED");
        NotificationEvent submitted = eventsFor(requestId).get(0);
        assertThat(submitted.tenantId()).isEqualTo(1L);
        assertThat(submitted.actorUserId()).isZero();
        assertThat(submitted.requesterUserId()).isZero();
        assertThat(submitted.targetType()).isEqualTo("SERVICE");
        assertThat(submitted.targetName()).isEqualTo("Order Service");
        assertThat(submitted.action()).isEqualTo("CREATE");
        assertThat(submitted.requestId()).isEqualTo(Long.parseLong(requestId));

        JsonNode approved = ok(approve(requestId, "looks good"));
        assertThat(approved.get("status").asString()).isEqualTo("APPROVED");
        long appliedId = id(approved.get("appliedObjectId"));
        assertThat(approved.get("appliedAt").isNull()).isFalse();
        assertThat(jdbc().queryForObject(
                "SELECT applied_object_id FROM mcp_change_request WHERE id = ?", Long.class,
                Long.parseLong(requestId))).isEqualTo(appliedId);
        assertThat(jdbc().queryForObject(
                "SELECT dedup_key FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(requestId))).isEqualTo("D:" + requestId);

        // Object exists with draft.enabled and the real secret; API detail stays masked.
        JsonNode service = ok(getPath("/api/v1/services/" + appliedId));
        assertThat(service.get("name").asString()).isEqualTo("Order Service");
        assertThat(service.get("enabled").asBoolean()).isTrue();
        assertThat(service.get("version").asInt()).isZero();
        assertThat(service.get("authParams").get(0).get("value").asString()).isEqualTo("***");
        assertThat(jdbc().queryForObject(
                "SELECT value FROM mcp_service_auth_param WHERE service_id = ? AND deleted_seq = 0",
                String.class, appliedId)).isEqualTo("svc-secret-1");
        assertThat(count("SELECT COUNT(*) FROM mcp_service")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'SERVICE_CREATE'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'REQUEST_APPROVE'")).isEqualTo(1);

        assertThat(eventsFor(requestId)).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_APPROVED", "OBJECT_CREATED");
        NotificationEvent approvedEvent = eventsFor(requestId).get(1);
        assertThat(approvedEvent.targetId()).isEqualTo(appliedId);
        assertThat(approvedEvent.targetName()).isEqualTo("Order Service");
        assertThat(approvedEvent.comment()).isEqualTo("looks good");
        NotificationEvent objectEvent = eventsFor(requestId).get(2);
        assertThat(objectEvent.targetType()).isEqualTo("SERVICE");
        assertThat(objectEvent.targetId()).isEqualTo(appliedId);
        assertThat(objectEvent.action()).isEqualTo("CREATE");
        assertThat(objectEvent.actorUserId()).isZero();

        // Terminal states cannot be processed again.
        assertBiz(approve(requestId, "again"), 400, 40003);
        assertBiz(reject(requestId, "no"), 400, 40003);
        assertBiz(withdraw(requestId), 400, 40003);
        assertThat(count("SELECT COUNT(*) FROM mcp_service")).isEqualTo(1);
        assertThat(eventsFor(requestId)).hasSize(3);
        assertThat(draftId).isNotBlank();
    }

    @Test
    void updateServiceAndToolKeepMaskedSecretsAndEnabledAndRevalidateVersion() throws Exception {
        Map<String, Object> serviceDraft = draftService("Payments", "pay", "http://127.0.0.1:9/api",
                "payments v0", true, List.of(authParam(null, "svc-secret-1", true)));
        JsonNode serviceCreated = ok(postJson("/api/v1/services", withVersion(serviceDraft, null)));
        long serviceId = id(serviceCreated.get("id"));
        String authParamId = serviceCreated.get("authParams").get(0).get("id").asString();
        JsonNode toolCreated = ok(postJson("/api/v1/tools",
                draftTool("payTool", String.valueOf(serviceId), "tool v0", "tool-secret-1")));
        long toolId = id(toolCreated.get("id"));
        assertThat(toolCreated.get("enabled").asBoolean()).isTrue();

        // R5 at submit: stale baseVersion -> 40901 with the current snapshot.
        Map<String, Object> staleDraft = withVersion(draftService("Payments", "pay", "http://127.0.0.1:9/api",
                "stale", true, List.of(authParam(authParamId, "***", true))), null);
        MvcResult stale = postJson("/api/v1/change-requests",
                updatePayload("SERVICE", String.valueOf(serviceId), 99, staleDraft));
        assertBiz(stale, 409, 40901);
        assertThat(body(stale).get("data").get("current").get("version").asInt()).isZero();
        assertThat(body(stale).get("data").get("current").get("authParams").get(0).get("value").asString())
                .isEqualTo("***");
        assertThat(count("SELECT COUNT(*) FROM mcp_change_request")).isZero();

        // R4: validation happens at submit and creates no row.
        Map<String, Object> badDraft = draftService("", "bad", "http://127.0.0.1:9/api", "bad", true,
                List.of());
        MvcResult bad = postJson("/api/v1/change-requests", createPayload("SERVICE", null, null, null, badDraft));
        assertBiz(bad, 400, 40001);
        assertThat(body(bad).get("data").get("errors").get(0).get("field").asString()).isEqualTo("draft.name");
        assertThat(count("SELECT COUNT(*) FROM mcp_change_request")).isZero();

        // UPDATE SERVICE with *** resolves against the current auth param.
        Map<String, Object> updateServiceDraft = draftService("Payments", "pay", "http://127.0.0.1:9/api",
                "payments v1", true, List.of(authParam(authParamId, "***", true)));
        String updateServiceReq = submit(updatePayload("SERVICE", String.valueOf(serviceId), 0, updateServiceDraft));
        JsonNode svcDetail = ok(getPath("/api/v1/change-requests/" + updateServiceReq));
        assertThat(svcDetail.get("draft").get("authParams").get(0).get("value").asString()).isEqualTo("***");
        assertThat(svcDetail.get("targetCurrent").get("authParams").get(0).get("value").asString()).isEqualTo("***");
        assertThat(svcDetail.get("targetCurrent").get("version").asInt()).isZero();
        assertThat(svcDetail.get("targetMissing").asBoolean()).isFalse();
        JsonNode svcApproved = ok(approve(updateServiceReq, null));
        assertThat(id(svcApproved.get("appliedObjectId"))).isEqualTo(serviceId);
        JsonNode serviceAfter = ok(getPath("/api/v1/services/" + serviceId));
        assertThat(serviceAfter.get("version").asInt()).isEqualTo(1);
        assertThat(serviceAfter.get("description").asString()).isEqualTo("payments v1");
        assertThat(serviceAfter.get("authParams").get(0).get("value").asString()).isEqualTo("***");
        assertThat(jdbc().queryForObject(
                "SELECT value FROM mcp_service_auth_param WHERE id = ?", String.class,
                Long.parseLong(authParamId))).isEqualTo("svc-secret-1");
        assertThat(eventsFor(updateServiceReq)).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_APPROVED", "OBJECT_UPDATED");

        // UPDATE TOOL: serviceId omitted -> derived; enabled stays true; *** keeps the real value.
        Map<String, Object> toolDraft = draftTool("payTool", String.valueOf(serviceId), "tool v1", "***");
        toolDraft.remove("serviceId");
        String updateToolReq = submit(updatePayload("TOOL", String.valueOf(toolId), 0, toolDraft));
        JsonNode toolDetailReq = ok(getPath("/api/v1/change-requests/" + updateToolReq));
        assertThat(toolDetailReq.get("draft").get("serviceId").asString()).isEqualTo(String.valueOf(serviceId));
        assertThat(toolDetailReq.get("draft").get("request").get("headers").get(0).get("value").asString())
                .isEqualTo("***");
        assertThat(toolDetailReq.get("targetCurrent").get("request").get("headers").get(0).get("value").asString())
                .isEqualTo("***");
        assertThat(toolDetailReq.get("targetCurrent").get("enabled").asBoolean()).isTrue();
        ok(approve(updateToolReq, null));
        JsonNode toolAfter = ok(getPath("/api/v1/tools/" + toolId));
        assertThat(toolAfter.get("description").asString()).isEqualTo("tool v1");
        assertThat(toolAfter.get("enabled").asBoolean()).isTrue();
        assertThat(toolAfter.get("version").asInt()).isEqualTo(1);
        assertThat(toolAfter.get("request").get("headers").get(0).get("value").asString()).isEqualTo("***");
        assertThat(jdbc().queryForObject(
                "SELECT request_json FROM mcp_tool WHERE id = ?", String.class, toolId))
                .contains("tool-secret-1");
        assertThat(eventsFor(updateToolReq)).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_APPROVED", "OBJECT_UPDATED");

        // R5 at approve: an admin direct edit after submission must roll the approval back to PENDING.
        Map<String, Object> pendingDraft = draftService("Payments", "pay", "http://127.0.0.1:9/api",
                "from pending request", true, List.of(authParam(authParamId, "***", true)));
        String pendingReq = submit(updatePayload("SERVICE", String.valueOf(serviceId), 1, pendingDraft));
        ok(putJson("/api/v1/services/" + serviceId,
                withVersion(draftService("Payments", "pay", "http://127.0.0.1:9/api",
                        "direct edit", true, List.of(authParam(authParamId, "***", true))), 1)));
        MvcResult conflict = approve(pendingReq, null);
        assertBiz(conflict, 409, 40901);
        assertThat(body(conflict).get("data").get("current").get("version").asInt()).isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT status FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(pendingReq))).isEqualTo("PENDING");
        assertThat(eventsFor(pendingReq)).extracting(NotificationEvent::type).containsExactly("REQUEST_SUBMITTED");
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'REQUEST_APPROVE'"
                + " AND target_id = ?", Long.parseLong(pendingReq))).isZero();
        ok(withdraw(pendingReq));
    }

    @Test
    void deleteServiceCascadesWithSingleEventAndDeleteToolSoftDeletes() throws Exception {
        Map<String, Object> svcBody = withVersion(draftService("Cascade Svc", "cascade",
                "http://127.0.0.1:9/api", "cascade", true,
                List.of(authParam(null, "svc-secret-1", true))), null);
        long serviceId = id(ok(postJson("/api/v1/services", svcBody)).get("id"));
        ok(postJson("/api/v1/tools", noVersion(draftTool("t1", String.valueOf(serviceId), "one", "x"))));
        ok(postJson("/api/v1/tools", noVersion(draftTool("t2", String.valueOf(serviceId), "two", "y"))));
        assertThat(count("SELECT COUNT(*) FROM mcp_tool WHERE service_id = ? AND deleted_seq = 0", serviceId))
                .isEqualTo(2);

        String deleteSvcReq = submit(deletePayload("SERVICE", String.valueOf(serviceId), 0, null));
        JsonNode detail = ok(getPath("/api/v1/change-requests/" + deleteSvcReq));
        assertThat(detail.get("draft").isNull()).isTrue();
        assertThat(id(detail.get("targetCurrent").get("id"))).isEqualTo(serviceId);
        assertThat(detail.get("targetMissing").asBoolean()).isFalse();
        assertThat(eventsFor(deleteSvcReq)).extracting(NotificationEvent::type).containsExactly("REQUEST_SUBMITTED");

        ok(approve(deleteSvcReq, null));
        assertBiz(getPath("/api/v1/services/" + serviceId), 404, 40401);
        assertThat(jdbc().queryForObject(
                "SELECT deleted_seq FROM mcp_service WHERE id = ?", Long.class, serviceId)).isPositive();
        assertThat(count("SELECT COUNT(*) FROM mcp_tool WHERE service_id = ? AND deleted_seq = 0", serviceId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM mcp_service_auth_param WHERE service_id = ? AND deleted_seq = 0",
                serviceId)).isZero();
        assertThat(eventsFor(deleteSvcReq)).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_APPROVED", "OBJECT_DELETED");
        NotificationEvent deleted = eventsFor(deleteSvcReq).get(2);
        assertThat(deleted.cascadeToolCount()).isEqualTo(2);
        assertThat(deleted.targetId()).isEqualTo(serviceId);
        assertThat(eventsFor(deleteSvcReq).stream()
                .filter(e -> "OBJECT_DELETED".equals(e.type())).count()).isEqualTo(1);
        JsonNode afterDelete = ok(getPath("/api/v1/change-requests/" + deleteSvcReq));
        assertThat(afterDelete.get("targetCurrent").isNull()).isTrue();
        assertThat(afterDelete.get("targetMissing").asBoolean()).isTrue();

        // DELETE TOOL; parentServiceId is optional but must match when supplied.
        long service2 = id(ok(postJson("/api/v1/services", withVersion(draftService("Tool Svc", "toolsvc",
                "http://127.0.0.1:9/api", "tools", true, List.of()), null))).get("id"));
        long toolId = id(ok(postJson("/api/v1/tools", noVersion(draftTool("td", String.valueOf(service2),
                "to delete", "z")))).get("id"));
        assertBiz(postJson("/api/v1/change-requests",
                deletePayload("TOOL", String.valueOf(toolId), 0, "999999999")), 400, 40001);
        Map<String, Object> payload = deletePayload("TOOL", String.valueOf(toolId), 0, String.valueOf(service2));
        String deleteToolReq = submit(payload);
        ok(approve(deleteToolReq, null));
        assertBiz(getPath("/api/v1/tools/" + toolId), 404, 40401);
        ok(getPath("/api/v1/services/" + service2));
        assertThat(eventsFor(deleteToolReq)).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_APPROVED", "OBJECT_DELETED");
        assertThat(eventsFor(deleteToolReq).get(2).cascadeToolCount()).isNull();

        // DELETE with a draft is rejected before any row is created.
        assertBiz(postJson("/api/v1/change-requests", deletePayloadWithDraft(
                "SERVICE", String.valueOf(service2), 0)), 400, 40001);
        assertThat(count("SELECT COUNT(*) FROM mcp_change_request WHERE target_id = ? AND status = 'PENDING'",
                service2)).isZero();
    }

    @Test
    void rejectWithdrawR2R3AndCreateToolApproval() throws Exception {
        Map<String, Object> dupDraft = draftService("Dup Svc", "dup", "http://127.0.0.1:9/api", "dup", true,
                List.of());
        String id1 = submit(createPayload("SERVICE", null, null, null, dupDraft));
        MvcResult r2 = postJson("/api/v1/change-requests", createPayload("SERVICE", null, null, null, dupDraft));
        assertBiz(r2, 400, 40002);
        assertThat(body(r2).get("data").get("existingRequestId").asString()).isEqualTo(id1);
        assertThat(count("SELECT COUNT(*) FROM mcp_change_request")).isEqualTo(1);

        // Reject requires a comment and releases the dedup key only after commit.
        assertBiz(reject(id1, null), 400, 40001);
        assertBiz(reject(id1, "   "), 400, 40001);
        JsonNode rejected = ok(reject(id1, "not now"));
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(jdbc().queryForObject(
                "SELECT dedup_key FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(id1))).isEqualTo("D:" + id1);
        assertThat(eventsFor(id1)).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_REJECTED");
        assertThat(eventsFor(id1).get(1).comment()).isEqualTo("not now");
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'REQUEST_REJECT'")).isEqualTo(1);
        assertBiz(reject(id1, "again"), 400, 40003);
        assertBiz(approve(id1, null), 400, 40003);
        assertThat(count("SELECT COUNT(*) FROM mcp_service")).isZero();

        // Same name can be submitted again after rejection, then withdrawn and re-submitted.
        String id2 = submit(createPayload("SERVICE", null, null, null, dupDraft));
        JsonNode withdrawn = ok(withdraw(id2));
        assertThat(withdrawn.get("status").asString()).isEqualTo("WITHDRAWN");
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'REQUEST_WITHDRAW'")).isEqualTo(1);
        assertBiz(withdraw(id2), 400, 40003);
        assertBiz(approve(id2, null), 400, 40003);
        assertThat(eventsFor(id2)).extracting(NotificationEvent::type).containsExactly("REQUEST_SUBMITTED");
        String id3 = submit(createPayload("SERVICE", null, null, null, dupDraft));
        assertThat(ok(getPath("/api/v1/change-requests/" + id3)).get("status").asString()).isEqualTo("PENDING");
        ok(withdraw(id3));

        // R3: a pending SERVICE request blocks new TOOL requests under that service.
        long parentId = id(ok(postJson("/api/v1/services", withVersion(draftService("Parent Svc", "parent",
                "http://127.0.0.1:9/api", "parent v0", true, List.of()), null))).get("id"));
        Map<String, Object> parentUpdate = withVersion(draftService("Parent Svc", "parent",
                "http://127.0.0.1:9/api", "parent v1", true, List.of()), null);
        String serviceReq = submit(updatePayload("SERVICE", String.valueOf(parentId), 0, parentUpdate));
        MvcResult r3 = postJson("/api/v1/change-requests", createPayload("TOOL", String.valueOf(parentId),
                null, null, draftTool("newTool", String.valueOf(parentId), "new tool", "secret-1")));
        assertBiz(r3, 400, 40002);
        assertThat(body(r3).get("data").get("existingRequestId").asString()).isEqualTo(serviceReq);
        ok(reject(serviceReq, "rework"));

        // CREATE TOOL approval: new tool is enabled=true, version=0; dedup then releases.
        Map<String, Object> toolDraft = draftTool("newTool", String.valueOf(parentId), "new tool", "secret-1");
        String toolReq = submit(createPayload("TOOL", String.valueOf(parentId), null, null, toolDraft));
        assertThat(eventsFor(toolReq)).extracting(NotificationEvent::type).containsExactly("REQUEST_SUBMITTED");
        JsonNode toolApproved = ok(approve(toolReq, null));
        long toolId = id(toolApproved.get("appliedObjectId"));
        JsonNode tool = ok(getPath("/api/v1/tools/" + toolId));
        assertThat(tool.get("enabled").asBoolean()).isTrue();
        assertThat(tool.get("version").asInt()).isZero();
        assertThat(tool.get("name").asString()).isEqualTo("newTool");
        assertThat(eventsFor(toolReq)).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_APPROVED", "OBJECT_CREATED");
        assertThat(jdbc().queryForObject(
                "SELECT dedup_key FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(toolReq))).isEqualTo("D:" + toolReq);
        String toolReq2 = submit(createPayload("TOOL", String.valueOf(parentId), null, null,
                draftTool("newTool2", String.valueOf(parentId), "second tool", "secret-2")));
        assertThat(ok(getPath("/api/v1/change-requests/" + toolReq2)).get("status").asString()).isEqualTo("PENDING");
        ok(withdraw(toolReq2));
    }

    @Test
    void approvalRollsBackOnCreateNameConflictAndMissingTarget() throws Exception {
        Map<String, Object> raceDraft = draftService("Race Svc", "race", "http://127.0.0.1:9/api", "race", true,
                List.of());
        String req = submit(createPayload("SERVICE", null, null, null, raceDraft));
        long directId = id(ok(postJson("/api/v1/services", withVersion(raceDraft, null))).get("id"));
        MvcResult conflict = approve(req, null);
        assertBiz(conflict, 400, 40002);
        assertThat(jdbc().queryForObject(
                "SELECT status FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(req))).isEqualTo("PENDING");
        assertThat(jdbc().queryForObject(
                "SELECT dedup_key FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(req))).isEqualTo("C:SERVICE:race svc");
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'REQUEST_APPROVE'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM mcp_service WHERE deleted_seq = 0")).isEqualTo(1);
        assertThat(eventsFor(req)).extracting(NotificationEvent::type).containsExactly("REQUEST_SUBMITTED");

        // After removing the conflicting object the same request can be approved.
        ok(deletePath("/api/v1/services/" + directId + "?version=0"));
        JsonNode retried = ok(approve(req, null));
        assertThat(retried.get("status").asString()).isEqualTo("APPROVED");
        assertThat(eventsFor(req)).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_APPROVED", "OBJECT_CREATED");
        assertThat(count("SELECT COUNT(*) FROM mcp_service WHERE deleted_seq = 0")).isEqualTo(1);

        // targetMissing at approval -> 40901 + current=null; status rolls back to PENDING.
        long goneId = id(ok(postJson("/api/v1/services", withVersion(draftService("Gone Svc", "gone",
                "http://127.0.0.1:9/api", "gone", true, List.of()), null))).get("id"));
        Map<String, Object> updateDraft = withVersion(draftService("Gone Svc", "gone",
                "http://127.0.0.1:9/api", "gone v1", true, List.of()), null);
        String updateReq = submit(updatePayload("SERVICE", String.valueOf(goneId), 0, updateDraft));
        ok(deletePath("/api/v1/services/" + goneId + "?version=0"));
        MvcResult missing = approve(updateReq, null);
        assertBiz(missing, 409, 40901);
        assertThat(body(missing).get("data").has("current")).isTrue();
        assertThat(body(missing).get("data").get("current").isNull()).isTrue();
        assertThat(jdbc().queryForObject(
                "SELECT status FROM mcp_change_request WHERE id = ?", String.class,
                Long.parseLong(updateReq))).isEqualTo("PENDING");
        assertThat(eventsFor(updateReq)).extracting(NotificationEvent::type).containsExactly("REQUEST_SUBMITTED");
        JsonNode missingDetail = ok(getPath("/api/v1/change-requests/" + updateReq));
        assertThat(missingDetail.get("targetCurrent").isNull()).isTrue();
        assertThat(missingDetail.get("targetMissing").asBoolean()).isTrue();
        ok(withdraw(updateReq));
    }

    @Test
    void concurrentApprovalOnlyOneAppliesAndEmitsNoDuplicateEvents() throws Exception {
        Map<String, Object> draft = draftService("Concurrent Svc", "concur", "http://127.0.0.1:9/api",
                "concurrent", true, List.of());
        String requestId = submit(createPayload("SERVICE", null, null, null, draft));
        long id = Long.parseLong(requestId);
        Principal actor = new Principal(0L, "dev", "dev", "ROOT", 1L, "default", "DEV", null, null, false);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return TenantContext.callAs(1L, () -> {
                        try {
                            return changeRequestService.approve(id, null, actor);
                        } catch (RuntimeException ex) {
                            return ex;
                        }
                    });
                }));
            }
            start.countDown();
            int success = 0;
            int conflicts = 0;
            for (Future<Object> future : futures) {
                Object outcome = future.get(20, TimeUnit.SECONDS);
                if (outcome instanceof com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestApproveResponse) {
                    success++;
                } else if (outcome instanceof com.veronicadavichi.mcprestbridge.common.BizException ex) {
                    assertThat(ex.errorCode()).isIn(
                            com.veronicadavichi.mcprestbridge.common.ErrorCode.CONFLICT,
                            com.veronicadavichi.mcprestbridge.common.ErrorCode.STATE_NOT_ALLOWED);
                    conflicts++;
                } else {
                    throw new AssertionError("unexpected outcome: " + outcome);
                }
            }
            assertThat(success).isEqualTo(1);
            assertThat(conflicts).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM mcp_service WHERE name = 'Concurrent Svc'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM mcp_change_request WHERE id = ? AND status = 'APPROVED'", id))
                .isEqualTo(1);
        assertThat(eventsFor(requestId).stream().filter(e -> "REQUEST_APPROVED".equals(e.type())).count())
                .isEqualTo(1);
        assertThat(eventsFor(requestId).stream().filter(e -> "OBJECT_CREATED".equals(e.type())).count())
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'REQUEST_APPROVE' AND target_id = ?",
                id)).isEqualTo(1);
    }

    @Test
    void concurrentSubmitOfTheSameNameOnlyCreatesOnePendingRequest() throws Exception {
        Map<String, Object> draft = draftService("Concurrent Submit", "consub", "http://127.0.0.1:9/api",
                "concurrent submit", true, List.of());
        Map<String, Object> payload = createPayload("SERVICE", null, null, null, draft);
        Principal actor = new Principal(0L, "dev", "dev", "ROOT", 1L, "default", "DEV", null, null, false);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return TenantContext.callAs(1L, () -> {
                        try {
                            return changeRequestService.submit(
                                    new com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestSubmitRequest(
                                            "SERVICE", "CREATE", null, null, null,
                                            JSON.readTree(JSON.writeValueAsString(draft))), actor);
                        } catch (RuntimeException ex) {
                            return ex;
                        }
                    });
                }));
            }
            start.countDown();
            int success = 0;
            String winnerId = null;
            List<Long> existingIds = new ArrayList<>();
            for (Future<Object> future : futures) {
                Object outcome = future.get(20, TimeUnit.SECONDS);
                if (outcome instanceof com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestSubmitResponse response) {
                    success++;
                    winnerId = String.valueOf(response.id());
                } else if (outcome instanceof com.veronicadavichi.mcprestbridge.common.BizException ex) {
                    assertThat(ex.errorCode()).isEqualTo(com.veronicadavichi.mcprestbridge.common.ErrorCode.DUPLICATE);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> data = (Map<String, Object>) ex.data();
                    existingIds.add(((Number) data.get("existingRequestId")).longValue());
                } else {
                    throw new AssertionError("unexpected outcome: " + outcome);
                }
            }
            assertThat(success).isEqualTo(1);
            assertThat(existingIds).hasSize(1);
            assertThat(winnerId).isEqualTo(String.valueOf(existingIds.get(0)));
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM mcp_change_request")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM mcp_change_request WHERE dedup_key = 'C:SERVICE:concurrent submit'"))
                .isEqualTo(1);
        assertThat(notifications.events().stream().filter(e -> "REQUEST_SUBMITTED".equals(e.type())).count())
                .isEqualTo(1);
    }

    @Test
    void listMineFiltersPaginationAndDetailNotFound() throws Exception {
        String a = submit(createPayload("SERVICE", null, null, null,
                draftService("List A", "lista", "http://127.0.0.1:9/api", "a", true, List.of())));
        String b = submit(createPayload("SERVICE", null, null, null,
                draftService("List B", "listb", "http://127.0.0.1:9/api", "b", true, List.of())));
        ok(reject(b, "no"));
        String c = submit(createPayload("SERVICE", null, null, null,
                draftService("List C", "listc", "http://127.0.0.1:9/api", "c", true, List.of())));

        JsonNode pending = ok(getPath("/api/v1/change-requests"));
        assertThat(pending.get("total").asLong()).isEqualTo(2);
        assertThat(ids(pending)).containsExactlyInAnyOrder(a, c);
        assertThat(pending.get("list").get(0).has("draft")).isFalse();
        assertThat(pending.get("list").get(0).has("targetCurrent")).isFalse();

        JsonNode rejected = ok(getPath("/api/v1/change-requests?status=REJECTED"));
        assertThat(rejected.get("total").asLong()).isEqualTo(1);
        assertThat(rejected.get("list").get(0).get("id").asString()).isEqualTo(b);
        assertThat(rejected.get("list").get(0).get("reviewerName").isNull()).isTrue();
        assertThat(rejected.get("list").get(0).get("reviewedAt").isNull()).isFalse();

        JsonNode filtered = ok(getPath(
                "/api/v1/change-requests?status=PENDING&targetType=SERVICE&action=CREATE&requesterId=0"));
        assertThat(filtered.get("total").asLong()).isEqualTo(2);
        assertThat(ok(getPath("/api/v1/change-requests?targetType=TOOL")).get("total").asLong()).isZero();
        assertThat(ok(getPath("/api/v1/change-requests?status=PENDING&page=1&pageSize=1"))
                .get("list").size()).isEqualTo(1);
        assertThat(ok(getPath("/api/v1/change-requests?status=PENDING&page=2&pageSize=1"))
                .get("list").size()).isEqualTo(1);
        assertBiz(getPath("/api/v1/change-requests?status=NOPE"), 400, 40001);
        assertBiz(getPath("/api/v1/change-requests?targetType=PROMPT"), 400, 40001);
        assertBiz(getPath("/api/v1/change-requests?page=0"), 400, 40001);

        JsonNode mine = ok(getPath("/api/v1/change-requests/mine"));
        assertThat(mine.get("total").asLong()).isEqualTo(3);
        assertThat(ok(getPath("/api/v1/change-requests/mine?status=REJECTED")).get("total").asLong()).isEqualTo(1);
        assertThat(ok(getPath("/api/v1/change-requests/mine?status=PENDING")).get("total").asLong()).isEqualTo(2);
        assertBiz(getPath("/api/v1/change-requests/mine?status=NOPE"), 400, 40001);

        assertBiz(getPath("/api/v1/change-requests/999999999"), 404, 40401);
        assertBiz(getPath("/api/v1/change-requests/not-a-number"), 404, 40401);
        assertBiz(approve("999999999", null), 404, 40401);

        // Invalid combinations/types before any write.
        assertBiz(postJson("/api/v1/change-requests", createPayload("PROMPT", null, null, null,
                draftService("P", "p", "http://127.0.0.1:9/api", "p", true, List.of()))), 400, 40001);
        Map<String, Object> createWithId = createPayload("SERVICE", null, "123", null,
                draftService("X", "x", "http://127.0.0.1:9/api", "x", true, List.of()));
        assertBiz(postJson("/api/v1/change-requests", createWithId), 400, 40001);
        Map<String, Object> updateNoBase = updatePayload("SERVICE", String.valueOf(c), 0, Map.of());
        updateNoBase.remove("baseVersion");
        assertBiz(postJson("/api/v1/change-requests", updateNoBase), 400, 40001);
        Map<String, Object> updateNoDraft = updatePayload("SERVICE", String.valueOf(c), 0, null);
        updateNoDraft.remove("draft");
        assertBiz(postJson("/api/v1/change-requests", updateNoDraft), 400, 40001);
        assertBiz(postJson("/api/v1/change-requests", createPayload("TOOL", null, null, null,
                draftTool("orphanTool", String.valueOf(c), "orphan", "x"))), 400, 40001);
    }

    // ---- helpers -------------------------------------------------------------

    private String submit(Map<String, Object> payload) throws Exception {
        JsonNode data = ok(postJson("/api/v1/change-requests", payload));
        assertThat(data.get("status").asString()).isEqualTo("PENDING");
        return data.get("id").asString();
    }

    private static Map<String, Object> createPayload(
            String targetType, String parentServiceId, String targetId, Integer baseVersion, Object draft) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetType", targetType);
        payload.put("action", "CREATE");
        if (parentServiceId != null) {
            payload.put("parentServiceId", parentServiceId);
        }
        if (targetId != null) {
            payload.put("targetId", targetId);
        }
        if (baseVersion != null) {
            payload.put("baseVersion", baseVersion);
        }
        payload.put("draft", draft);
        return payload;
    }

    private static Map<String, Object> updatePayload(
            String targetType, String targetId, int baseVersion, Object draft) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetType", targetType);
        payload.put("action", "UPDATE");
        payload.put("targetId", targetId);
        payload.put("baseVersion", baseVersion);
        payload.put("draft", draft);
        return payload;
    }

    private static Map<String, Object> deletePayload(
            String targetType, String targetId, int baseVersion, String parentServiceId) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetType", targetType);
        payload.put("action", "DELETE");
        payload.put("targetId", targetId);
        payload.put("baseVersion", baseVersion);
        if (parentServiceId != null) {
            payload.put("parentServiceId", parentServiceId);
        }
        return payload;
    }

    private static Map<String, Object> deletePayloadWithDraft(
            String targetType, String targetId, int baseVersion) {
        Map<String, Object> payload = deletePayload(targetType, targetId, baseVersion, null);
        payload.put("draft", Map.of());
        return payload;
    }

    private static Map<String, Object> draftService(
            String name, String shortName, String urlPrefix, String description, Boolean enabled,
            List<Map<String, Object>> authParams) {
        LinkedHashMap<String, Object> draft = new LinkedHashMap<>();
        draft.put("name", name);
        draft.put("shortName", shortName);
        draft.put("urlPrefix", urlPrefix);
        draft.put("description", description);
        draft.put("enabled", enabled);
        draft.put("tagIds", List.of());
        draft.put("authParams", authParams);
        return draft;
    }

    private static Map<String, Object> authParam(String id, String value, boolean sensitive) {
        LinkedHashMap<String, Object> param = new LinkedHashMap<>();
        if (id != null) {
            param.put("id", id);
        }
        param.put("location", "HEADER");
        param.put("originName", "X-Key");
        param.put("mcpName", "apiKey");
        param.put("description", "service key");
        param.put("value", value);
        param.put("sensitive", sensitive);
        param.put("relation", "AND");
        return param;
    }

    private static Map<String, Object> draftTool(
            String name, String serviceId, String description, String headerValue) {
        LinkedHashMap<String, Object> header = new LinkedHashMap<>();
        header.put("originName", "X-Tool");
        header.put("mcpName", "toolKey");
        header.put("type", "string");
        header.put("value", headerValue);
        header.put("required", false);
        header.put("sensitive", true);
        header.put("description", "tool key");
        LinkedHashMap<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of(header));
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        LinkedHashMap<String, Object> draft = new LinkedHashMap<>();
        draft.put("name", name);
        draft.put("description", description);
        draft.put("httpMethod", "POST");
        draft.put("serviceId", serviceId);
        draft.put("originPath", "/echo");
        draft.put("request", request);
        draft.put("response", Map.of("success", Map.of("type", "json")));
        return draft;
    }

    private static Map<String, Object> withVersion(Map<String, Object> source, Integer version) {
        LinkedHashMap<String, Object> copy = new LinkedHashMap<>(source);
        if (version != null) {
            copy.put("version", version);
        }
        return copy;
    }

    private static Map<String, Object> noVersion(Map<String, Object> source) {
        return new LinkedHashMap<>(source);
    }

    private MvcResult postJson(String path, Object payload) throws Exception {
        return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(payload))).andReturn();
    }

    private MvcResult putJson(String path, Object payload) throws Exception {
        return mockMvc.perform(put(path).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(payload))).andReturn();
    }

    private MvcResult postNoBody(String path) throws Exception {
        return mockMvc.perform(post(path)).andReturn();
    }

    private MvcResult approve(String id, String comment) throws Exception {
        return comment == null ? postNoBody("/api/v1/change-requests/" + id + "/approve")
                : postJson("/api/v1/change-requests/" + id + "/approve", Map.of("comment", comment));
    }

    private MvcResult reject(String id, String comment) throws Exception {
        return comment == null ? postNoBody("/api/v1/change-requests/" + id + "/reject")
                : postJson("/api/v1/change-requests/" + id + "/reject", Map.of("comment", comment));
    }

    private MvcResult withdraw(String id) throws Exception {
        return postNoBody("/api/v1/change-requests/" + id + "/withdraw");
    }

    private MvcResult getPath(String path) throws Exception {
        return mockMvc.perform(get(path)).andReturn();
    }

    private MvcResult deletePath(String path) throws Exception {
        return mockMvc.perform(delete(path)).andReturn();
    }

    private static JsonNode ok(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode body = body(result);
        assertThat(body.get("code").asInt()).as(body.toString()).isEqualTo(20000);
        return body.get("data");
    }

    private static void assertBiz(MvcResult result, int httpStatus, int code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(httpStatus);
        assertThat(body(result).get("code").asInt())
                .as(result.getResponse().getContentAsString()).isEqualTo(code);
    }

    private List<NotificationEvent> eventsFor(String requestId) {
        long id = Long.parseLong(requestId);
        return notifications.events().stream()
                .filter(event -> event.requestId() != null && event.requestId() == id)
                .toList();
    }

    private static long id(JsonNode node) {
        return Long.parseLong(node.asString());
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        for (JsonNode item : page.get("list")) {
            ids.add(item.get("id").asString());
        }
        return ids;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc().queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static String detailText() {
        return "postgresql".equals(TEST_DIALECT) ? "CAST(detail_json AS TEXT)" : "CAST(detail_json AS CHAR)";
    }

    private static JsonNode body(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString());
    }
}
