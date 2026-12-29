package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.veronicadavichi.mcprestbridge.notifications.NotificationEvent;
import com.veronicadavichi.mcprestbridge.notifications.RecordingNotificationPublisher;
import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * 010 permissions and SIMPLE/APPROVAL semantics in the JWT console context:
 * config read/write roles, tenant overrides, USER submit/mine/detail/withdraw,
 * ADMIN review/list, visibility and notification event actor/requester fields.
 * Recipient fan-out is owned by 011's NotificationService.
 */
class ChangeRequestAuthIntegrationTest extends AbstractJwtIntegrationTest {

    @Autowired
    private RecordingNotificationPublisher notifications;

    @BeforeEach
    void clearNotifications() {
        notifications.clear();
    }

    @Test
    void configPermissionsRootSuperAdminAdminAndTenantOverride() throws Exception {
        String root = rootToken();
        String alice = createUser(root, "alice", "USER", "AlicePass123");
        String bob = createUser(root, "bob", "ADMIN", "BobPass123");
        String[] acme = createTenantAdmin(root, "acme", "boss", "BossPass12345");
        String boss = acme[0];
        long acmeId = Long.parseLong(acme[1]);

        // GET is ROOT/SUPER_ADMIN only; PUT requires ROOT/SUPER_ADMIN for TENANT and ROOT for GLOBAL.
        assertCode(authGet(root, "/api/v1/configs"), 200, 20000);
        assertCode(authGet(alice, "/api/v1/configs"), 403, 40300);
        assertCode(authGet(bob, "/api/v1/configs"), 403, 40300);
        assertCode(authGet(boss, "/api/v1/configs"), 200, 20000);
        assertCode(authPut(alice, "/api/v1/configs", single("log.retention_days", 30, "TENANT")), 403, 40300);
        assertCode(authPut(bob, "/api/v1/configs", single("log.retention_days", 30, "TENANT")), 403, 40300);

        // SUPER_ADMIN can write TENANT but not GLOBAL; permission precedes value validation.
        assertCode(authPut(boss, "/api/v1/configs", single("import.max_file_mb", 20, "TENANT")), 200, 20000);
        assertCode(authPut(boss, "/api/v1/configs", single("artifact.ttl_hours", 48, "GLOBAL")), 403, 40300);
        assertCode(authPut(boss, "/api/v1/configs", Map.of("items", List.of(
                configItem("import.max_file_mb", 25, "TENANT"),
                configItem("artifact.ttl_hours", 9999, "GLOBAL")))), 403, 40300);
        assertCode(authPut(root, "/api/v1/configs", single("artifact.ttl_hours", 48, "GLOBAL")), 200, 20000);
        assertCode(authPut(boss, "/api/v1/configs", single("artifact.ttl_hours", 12, "TENANT")), 200, 20000);
        assertCode(authPut(root, "/api/v1/configs", single("mcp.file_interface_enabled", false, "GLOBAL")), 200, 20000);

        JsonNode rootConfig = body(authGet(root, "/api/v1/configs")).get("data");
        assertThat(findItem(rootConfig, "artifact.ttl_hours").get("effectiveValue").asInt()).isEqualTo(48);
        assertThat(findItem(rootConfig, "artifact.ttl_hours").get("tenantValue").isNull()).isTrue();
        assertThat(findItem(rootConfig, "mcp.file_interface_enabled").get("effectiveValue").asBoolean()).isFalse();
        assertThat(findItem(rootConfig, "import.max_file_mb").get("effectiveValue").asInt()).isEqualTo(10);
        assertThat(findItem(rootConfig, "artifact.ttl_hours").get("editable").asBoolean()).isTrue();

        JsonNode bossConfig = body(authGet(boss, "/api/v1/configs")).get("data");
        assertThat(findItem(bossConfig, "artifact.ttl_hours").get("effectiveValue").asInt()).isEqualTo(12);
        assertThat(findItem(bossConfig, "artifact.ttl_hours").get("globalValue").asInt()).isEqualTo(48);
        assertThat(findItem(bossConfig, "artifact.ttl_hours").get("tenantValue").asInt()).isEqualTo(12);
        assertThat(findItem(bossConfig, "import.max_file_mb").get("effectiveValue").asInt()).isEqualTo(20);
        assertThat(findItem(bossConfig, "mcp.file_interface_enabled").get("effectiveValue").asBoolean()).isFalse();
        assertThat(findItem(bossConfig, "artifact.ttl_hours").get("editable").asBoolean()).isTrue();

        // Row scope/tenant_id: GLOBAL -> 0, TENANT -> current tenant.
        assertThat(jdbc().queryForObject(
                "SELECT tenant_id FROM mcp_config WHERE scope = 'GLOBAL' AND config_key = 'artifact.ttl_hours'",
                Long.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT tenant_id FROM mcp_config WHERE scope = 'TENANT' AND config_key = 'artifact.ttl_hours'",
                Long.class)).isEqualTo(acmeId);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'CONFIG_UPDATE' AND user_name = 'boss'",
                Integer.class)).isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'CONFIG_UPDATE' AND user_name = 'root'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void approvalModePermissionsVisibilityAndNotificationFields() throws Exception {
        String root = rootToken();
        String alice = createUser(root, "alice", "USER", "AlicePass123");
        String bob = createUser(root, "bob", "ADMIN", "BobPass123");
        long aliceId = userId("alice");
        long bobId = userId("bob");

        Map<String, Object> createPayload = createPayload("SERVICE", null,
                draftService("User Svc", "usersvc", "http://127.0.0.1:9/api", "user service", true,
                        List.of(authParam(null, "user-secret-1", true))));

        // SIMPLE: USER cannot use approval endpoints; ADMIN+ can still list/approve.
        assertCode(authPost(alice, "/api/v1/change-requests", createPayload), 403, 40300);
        assertCode(authGet(alice, "/api/v1/change-requests/mine"), 403, 40300);
        assertCode(authGet(alice, "/api/v1/change-requests"), 403, 40300);
        assertCode(authGet(bob, "/api/v1/change-requests"), 200, 20000);
        assertCode(authPost(bob, "/api/v1/services", draftService("Direct Svc", "direct",
                "http://127.0.0.1:9/api", "direct", true, List.of())), 200, 20000);

        // Enable APPROVAL for the default tenant.
        assertCode(authPut(root, "/api/v1/configs", single("access.change_mode", "APPROVAL", "TENANT")),
                200, 20000);

        // USER submits; R1 holds; requester can see own request with masked draft.
        MvcResult submitResult = authPost(alice, "/api/v1/change-requests", createPayload);
        assertCode(submitResult, 200, 20000);
        String requestId = body(submitResult).get("data").get("id").asString();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service WHERE name = 'User Svc' AND deleted_seq = 0",
                Integer.class)).isZero();
        assertCode(authPost(alice, "/api/v1/change-requests", createPayload), 400, 40002);
        assertCode(authGet(alice, "/api/v1/change-requests/mine"), 200, 20000);
        JsonNode mine = body(authGet(alice, "/api/v1/change-requests/mine")).get("data");
        assertThat(mine.get("total").asLong()).isEqualTo(1);
        assertThat(mine.get("list").get(0).get("requesterName").asString()).isEqualTo("alice");
        JsonNode aliceDetail = body(authGet(alice, "/api/v1/change-requests/" + requestId)).get("data");
        assertThat(aliceDetail.get("draft").get("authParams").get(0).get("value").asString()).isEqualTo("***");
        assertThat(Long.parseLong(aliceDetail.get("requesterUserId").asString())).isEqualTo(aliceId);
        assertCode(authGet(alice, "/api/v1/change-requests"), 403, 40300);
        assertCode(authPost(alice, "/api/v1/change-requests/" + requestId + "/approve", Map.of()), 403, 40300);
        assertCode(authPost(alice, "/api/v1/change-requests/" + requestId + "/withdraw", Map.of()), 200, 20000);
        // Withdraw released dedup_key -> resubmit the same name.
        MvcResult resubmit = authPost(alice, "/api/v1/change-requests", createPayload);
        assertCode(resubmit, 200, 20000);
        requestId = body(resubmit).get("data").get("id").asString();

        // ADMIN reviews all and sees the same masked draft; approve creates the object.
        assertCode(authGet(bob, "/api/v1/change-requests"), 200, 20000);
        JsonNode list = body(authGet(bob, "/api/v1/change-requests")).get("data");
        assertThat(list.get("total").asLong()).isEqualTo(1);
        assertThat(list.get("list").get(0).get("targetName").asString()).isEqualTo("User Svc");
        JsonNode bobDetail = body(authGet(bob, "/api/v1/change-requests/" + requestId)).get("data");
        assertThat(bobDetail.get("draft").get("authParams").get(0).get("value").asString()).isEqualTo("***");
        assertThat(bobDetail.get("requesterName").asString()).isEqualTo("alice");

        MvcResult approved = authPost(bob, "/api/v1/change-requests/" + requestId + "/approve",
                Map.of("comment", "ok"));
        assertCode(approved, 200, 20000);
        long serviceId = Long.parseLong(body(approved).get("data").get("appliedObjectId").asString());
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service WHERE id = ? AND deleted_seq = 0", Integer.class, serviceId))
                .isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT value FROM mcp_service_auth_param WHERE service_id = ? AND deleted_seq = 0",
                String.class, serviceId)).isEqualTo("user-secret-1");

        // Events carry actor/requester/target fields; fan-out recipients belong to 011.
        String approvedRequestId = requestId;
        List<NotificationEvent> events = notifications.events().stream()
                .filter(e -> String.valueOf(e.requestId()).equals(approvedRequestId))
                .collect(Collectors.toList());
        assertThat(events).extracting(NotificationEvent::type)
                .containsExactly("REQUEST_SUBMITTED", "REQUEST_APPROVED", "OBJECT_CREATED");
        assertThat(events.get(0).actorUserId()).isEqualTo(aliceId);
        assertThat(events.get(0).requesterUserId()).isEqualTo(aliceId);
        assertThat(events.get(1).actorUserId()).isEqualTo(bobId);
        assertThat(events.get(1).requesterUserId()).isEqualTo(aliceId);
        assertThat(events.get(1).comment()).isEqualTo("ok");
        assertThat(events.get(2).actorUserId()).isEqualTo(bobId);
        assertThat(events.get(2).targetId()).isEqualTo(serviceId);
        assertThat(events.get(2).targetName()).isEqualTo("User Svc");

        // Alice cannot review; bob cannot withdraw alice's request; rejection needs a comment.
        Map<String, Object> rejectPayload = createPayload("SERVICE", null,
                draftService("Reject Svc", "reject", "http://127.0.0.1:9/api", "reject", true, List.of()));
        MvcResult toReject = authPost(alice, "/api/v1/change-requests", rejectPayload);
        assertCode(toReject, 200, 20000);
        String rejectId = body(toReject).get("data").get("id").asString();
        assertCode(authPost(alice, "/api/v1/change-requests/" + rejectId + "/approve", Map.of()), 403, 40300);
        assertCode(authPost(bob, "/api/v1/change-requests/" + rejectId + "/withdraw", Map.of()), 403, 40300);
        assertCode(authPost(bob, "/api/v1/change-requests/" + rejectId + "/reject", Map.of("comment", "")),
                400, 40001);
        assertCode(authPost(bob, "/api/v1/change-requests/" + rejectId + "/reject",
                Map.of("comment", "not acceptable")), 200, 20000);
        JsonNode rejectedDetail = body(authGet(alice, "/api/v1/change-requests/" + rejectId)).get("data");
        assertThat(rejectedDetail.get("status").asString()).isEqualTo("REJECTED");
        assertThat(Long.parseLong(rejectedDetail.get("reviewerUserId").asString())).isEqualTo(bobId);
        assertThat(rejectedDetail.get("reviewerName").asString()).isEqualTo("bob");
        assertThat(authPost(bob, "/api/v1/change-requests/" + rejectId + "/approve", Map.of())
                .getResponse().getStatus()).isEqualTo(400);

        // Another user's request is invisible; mine only lists own; ADMIN can also submit and withdraw own.
        Map<String, Object> bobDraft = createPayload("SERVICE", null,
                draftService("Admin Svc", "adminsvc", "http://127.0.0.1:9/api", "admin", true, List.of()));
        MvcResult bobRequest = authPost(bob, "/api/v1/change-requests", bobDraft);
        assertCode(bobRequest, 200, 20000);
        String bobRequestId = body(bobRequest).get("data").get("id").asString();
        assertCode(authGet(alice, "/api/v1/change-requests/" + bobRequestId), 403, 40300);
        JsonNode aliceMine = body(authGet(alice, "/api/v1/change-requests/mine")).get("data");
        assertThat(listIds(aliceMine)).doesNotContain(bobRequestId);
        JsonNode bobMine = body(authGet(bob, "/api/v1/change-requests/mine")).get("data");
        assertThat(listIds(bobMine)).contains(bobRequestId);
        assertCode(authPost(bob, "/api/v1/change-requests/" + bobRequestId + "/withdraw", Map.of()), 200, 20000);
    }

    // ---- helpers -------------------------------------------------------------

    private String createUser(String root, String username, String role, String password) throws Exception {
        MvcResult created = authPost(root, "/api/v1/users", Map.of(
                "username", username, "displayName", username, "role", role, "password", password));
        assertCode(created, 200, 20000);
        long id = Long.parseLong(body(created).get("data").get("id").asString());
        clearMustChange(id, 1L);
        return loginToken("default", username, password);
    }

    /** Creates a tenant with a SUPER_ADMIN; returns {token, tenantId}. */
    private String[] createTenantAdmin(String root, String code, String username, String password) throws Exception {
        MvcResult created = authPost(root, "/api/v1/tenants", Map.of(
                "code", code, "name", "Tenant " + code,
                "adminUsername", username, "adminPassword", password));
        assertCode(created, 200, 20000);
        JsonNode data = body(created).get("data");
        long tenantId = Long.parseLong(data.get("id").asString());
        long adminId = Long.parseLong(data.get("adminUserId").asString());
        clearMustChange(adminId, tenantId);
        return new String[]{loginToken(code, username, password), String.valueOf(tenantId)};
    }

    private static Map<String, Object> single(String key, Object value, String scope) {
        return Map.of("items", List.of(configItem(key, value, scope)));
    }

    private static Map<String, Object> configItem(String key, Object value, String scope) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("value", value);
        item.put("scope", scope);
        return item;
    }

    private static Map<String, Object> createPayload(String targetType, String parentServiceId, Object draft) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetType", targetType);
        payload.put("action", "CREATE");
        if (parentServiceId != null) {
            payload.put("parentServiceId", parentServiceId);
        }
        payload.put("draft", draft);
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

    private static JsonNode findItem(JsonNode data, String key) {
        for (JsonNode item : data.get("items")) {
            if (key.equals(item.get("key").asString())) {
                return item;
            }
        }
        return null;
    }

    private static List<String> listIds(JsonNode page) {
        List<String> ids = new java.util.ArrayList<>();
        for (JsonNode item : page.get("list")) {
            ids.add(item.get("id").asString());
        }
        return ids;
    }

    private String rootToken() throws Exception {
        return loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
    }

    private MvcResult authGet(String token, String path) throws Exception {
        return mockMvc.perform(get(path).header("Authorization", "Bearer " + token)).andReturn();
    }

    private MvcResult authPost(String token, String path, Object payload) throws Exception {
        return mockMvc.perform(post(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(payload))).andReturn();
    }

    private MvcResult authPut(String token, String path, Object payload) throws Exception {
        return mockMvc.perform(put(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(payload))).andReturn();
    }

    private static void assertCode(MvcResult result, int httpStatus, int code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as("HTTP status, body=%s", result.getResponse().getContentAsString())
                .isEqualTo(httpStatus);
        assertThat(body(result).get("code").asInt())
                .as("business code, body=%s", result.getResponse().getContentAsString())
                .isEqualTo(code);
    }
}
