package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.veronicadavichi.mcprestbridge.infra.service.CleanupService;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.notifications.NotificationEvent;
import com.veronicadavichi.mcprestbridge.notifications.NotificationService;
import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * 011 notifications: six-event fan-out recipients/templates/cascade/default
 * retention, 5 notification APIs (ownership/read/dismiss/dismiss-all/paging),
 * tenant retention override + cleanup, and real 010 approval -> notification
 * rows through the public APIs.
 */
class NotificationIntegrationTest extends AbstractJwtIntegrationTest {

    @Autowired
    private NotificationService notificationService;
    @Autowired
    private CleanupService cleanupService;
    @Autowired
    private Clock clock;
    @Autowired
    private PlatformTransactionManager transactionManager;

    record Row(long id, long userId, String type, String title, String body, String targetType,
               Long targetId, String targetName, Long actorUserId, String actorName,
               Long requestId, Instant expireAt, Instant createdAt) {
    }

    @Test
    void fanoutRecipientsTemplatesCascadeAndDefaultRetention() throws Exception {
        String root = rootToken();
        String alice = createUser(root, "alice", "USER", "AlicePass123");
        String bob = createUser(root, "bob", "ADMIN", "BobPass123");
        String carol = createUser(root, "carol", "USER", "CarolPass123");
        long rootId = rootUserId();
        long aliceId = userId("alice");
        long bobId = userId("bob");
        long carolId = userId("carol");
        assertThat(alice).isNotBlank();
        assertThat(bob).isNotBlank();
        assertThat(carol).isNotBlank();

        Instant t0 = clock.instant();
        notificationService.publish(NotificationEvent.builder(NotificationEvent.REQUEST_SUBMITTED, 1L)
                .actor(aliceId, "alice").target("SERVICE", null, "User Svc")
                .request(7001L, "CREATE").requester(aliceId, "alice").createdAt(t0).build());
        notificationService.publish(NotificationEvent.builder(NotificationEvent.REQUEST_APPROVED, 1L)
                .actor(bobId, "bob").target("SERVICE", 501L, "User Svc")
                .request(7001L, "CREATE").requester(aliceId, "alice").comment("ok").createdAt(t0).build());
        notificationService.publish(NotificationEvent.builder(NotificationEvent.REQUEST_REJECTED, 1L)
                .actor(bobId, "bob").target("SERVICE", null, "Reject Svc")
                .request(7002L, "CREATE").requester(aliceId, "alice").comment("no").createdAt(t0).build());
        notificationService.publish(NotificationEvent.builder(NotificationEvent.OBJECT_CREATED, 1L)
                .actor(bobId, "bob").target("SERVICE", 501L, "User Svc")
                .request(7001L, "CREATE").createdAt(t0).build());
        notificationService.publish(NotificationEvent.builder(NotificationEvent.OBJECT_UPDATED, 1L)
                .actor(bobId, "bob").target("SERVICE", 501L, "User Svc v2")
                .request(7003L, "UPDATE").createdAt(t0).build());
        notificationService.publish(NotificationEvent.builder(NotificationEvent.OBJECT_DELETED, 1L)
                .actor(bobId, "bob").target("SERVICE", 502L, "Cascade Svc")
                .request(7004L, "DELETE").cascadeToolCount(2).createdAt(t0).build());
        awaitTotalRows(13);

        // REQUEST_SUBMITTED -> active ROOT/ADMIN/SUPER_ADMIN excluding requester.
        List<Row> submitted = rowsForRequest(7001L, "REQUEST_SUBMITTED");
        assertThat(submitted).hasSize(2);
        assertThat(userIds(submitted)).containsExactlyInAnyOrder(rootId, bobId);
        Row first = submitted.get(0);
        assertThat(first.title()).isEqualTo("待审批：SERVICE CREATE「User Svc」");
        assertThat(first.body()).isEqualTo("申请人：alice");
        assertThat(first.targetType()).isEqualTo("SERVICE");
        assertThat(first.actorUserId()).isEqualTo(aliceId);
        assertThat(first.actorName()).isEqualTo("alice");
        assertThat(first.requestId()).isEqualTo(7001L);
        assertThat(first.expireAt()).isBetween(first.createdAt().plus(Duration.ofDays(30)).minusSeconds(60),
                first.createdAt().plus(Duration.ofDays(30)).plusSeconds(60));

        // APPROVED/REJECTED -> requester only, comment in body.
        List<Row> approved = rowsForRequest(7001L, "REQUEST_APPROVED");
        assertThat(approved).hasSize(1);
        assertThat(approved.get(0).userId()).isEqualTo(aliceId);
        assertThat(approved.get(0).title()).isEqualTo("申请已通过：User Svc");
        assertThat(approved.get(0).body()).isEqualTo("审批人：bob；意见：ok");
        assertThat(approved.get(0).targetId()).isEqualTo(501L);
        assertThat(approved.get(0).actorUserId()).isEqualTo(bobId);

        List<Row> rejected = rowsForRequest(7002L, "REQUEST_REJECTED");
        assertThat(rejected).hasSize(1);
        assertThat(rejected.get(0).userId()).isEqualTo(aliceId);
        assertThat(rejected.get(0).title()).isEqualTo("申请被驳回：Reject Svc");
        assertThat(rejected.get(0).body()).isEqualTo("审批人：bob；原因：no");

        // OBJECT_CREATED/UPDATED -> active users except the actor; one row each.
        for (String type : List.of("OBJECT_CREATED", "OBJECT_UPDATED")) {
            List<Row> rows = rowsForRequest("OBJECT_CREATED".equals(type) ? 7001L : 7003L, type);
            assertThat(rows).as(type).hasSize(3);
            assertThat(userIds(rows)).as(type).containsExactlyInAnyOrder(rootId, aliceId, carolId);
            assertThat(userIds(rows)).doesNotContain(bobId);
            assertThat(rows.get(0).title()).isEqualTo(
                    "OBJECT_CREATED".equals(type) ? "新增服务：User Svc" : "更新服务：User Svc v2");
            assertThat(rows.get(0).body()).isEqualTo("操作人：bob");
            assertThat(rows.get(0).actorUserId()).isEqualTo(bobId);
            assertThat(rows.get(0).actorName()).isEqualTo("bob");
        }

        // Service delete is a single OBJECT_DELETED event; body mentions the cascade count.
        List<Row> deleted = rowsForRequest(7004L, "OBJECT_DELETED");
        assertThat(deleted).hasSize(3);
        assertThat(userIds(deleted)).containsExactlyInAnyOrder(rootId, aliceId, carolId);
        assertThat(deleted.get(0).title()).isEqualTo("删除服务：Cascade Svc");
        assertThat(deleted.get(0).body()).isEqualTo("操作人：bob；级联删除 2 个工具");
        assertThat(rowsForRequest(7004L, "REQUEST_APPROVED")).isEmpty();
    }

    @Test
    void notificationApisOwnershipReadDismissRetentionAndCleanup() throws Exception {
        String root = rootToken();
        String alice = createUser(root, "alice", "USER", "AlicePass123");
        String bob = createUser(root, "bob", "ADMIN", "BobPass123");
        long aliceId = userId("alice");
        long bobId = userId("bob");
        Instant now = clock.instant();
        Instant past = now.minus(Duration.ofDays(31));
        // bob: 3 rows (one already read); alice: 2 rows (one already expired for cleanup).
        insertFixture(820001L, bobId, "REQUEST_SUBMITTED", "bob one", now.minus(Duration.ofMinutes(3)),
                past, null, null);
        insertFixture(820002L, bobId, "OBJECT_CREATED", "bob two", now.minus(Duration.ofMinutes(2)),
                past, null, null);
        insertFixture(820003L, bobId, "OBJECT_UPDATED", "bob three", now.minus(Duration.ofMinutes(1)),
                past, now.minus(Duration.ofSeconds(30)), null);
        insertFixture(820011L, aliceId, "REQUEST_APPROVED", "alice one", now.minus(Duration.ofHours(2)),
                now.minus(Duration.ofHours(1)), null, null);
        insertFixture(820012L, aliceId, "REQUEST_REJECTED", "alice two", now.minus(Duration.ofMinutes(5)),
                now.plus(Duration.ofDays(10)), null, null);

        // Only own rows; default excludes dismissed; order created_at DESC, id DESC; fields complete.
        JsonNode bobPage = body(authGet(bob, "/api/v1/notifications")).get("data");
        assertThat(bobPage.get("total").asLong()).isEqualTo(3);
        assertThat(ids(bobPage)).containsExactly("820003", "820002", "820001");
        JsonNode item = item(bobPage, 820001L);
        assertThat(item.get("type").asString()).isEqualTo("REQUEST_SUBMITTED");
        assertThat(item.get("title").asString()).isEqualTo("bob one");
        assertThat(item.get("read").asBoolean()).isFalse();
        assertThat(item.get("dismissed").asBoolean()).isFalse();
        assertThat(item.has("createdAt")).isTrue();
        assertThat(item.get("readAt").isNull()).isTrue();
        assertThat(item.get("dismissedAt").isNull()).isTrue();
        assertThat(item(bobPage, 820003L).get("read").asBoolean()).isTrue();
        JsonNode alicePage = body(authGet(alice, "/api/v1/notifications")).get("data");
        assertThat(alicePage.get("total").asLong()).isEqualTo(2);
        assertThat(ids(alicePage)).containsExactly("820012", "820011");
        JsonNode page2 = body(authGet(bob, "/api/v1/notifications?page=1&pageSize=2")).get("data");
        assertThat(page2.get("list").size()).isEqualTo(2);
        assertThat(page2.get("total").asLong()).isEqualTo(3);

        // Unread = read_at IS NULL AND dismissed_at IS NULL.
        assertThat(body(authGet(bob, "/api/v1/notifications/unread-count")).get("data").get("count").asLong())
                .isEqualTo(2);
        assertThat(body(authGet(alice, "/api/v1/notifications/unread-count")).get("data").get("count").asLong())
                .isEqualTo(2);

        // Ownership: others' and unknown rows are 40401; read/dismiss are idempotent.
        assertCode(authPatch(alice, "/api/v1/notifications/820001/read", Map.of()), 404, 40401);
        assertCode(authPatch(alice, "/api/v1/notifications/820001/dismiss", Map.of()), 404, 40401);
        assertCode(authPatch(bob, "/api/v1/notifications/999999/read", Map.of()), 404, 40401);
        assertCode(authPatch(bob, "/api/v1/notifications/not-a-number/read", Map.of()), 404, 40401);
        assertCode(authGet(bob, "/api/v1/notifications/unread-count?page=0"), 200, 20000);

        JsonNode read1 = body(authPatch(bob, "/api/v1/notifications/820001/read", Map.of())).get("data");
        Instant readAt = Instant.parse(read1.get("readAt").asString());
        JsonNode readAgain = body(authPatch(bob, "/api/v1/notifications/820001/read", Map.of())).get("data");
        assertThat(Instant.parse(readAgain.get("readAt").asString())).isEqualTo(readAt);
        assertThat(body(authGet(bob, "/api/v1/notifications/unread-count")).get("data").get("count").asLong())
                .isEqualTo(1);
        // Already-read row keeps its original readAt.
        JsonNode read3 = body(authPatch(bob, "/api/v1/notifications/820003/read", Map.of())).get("data");
        assertThat(Instant.parse(read3.get("readAt").asString()))
                .isBefore(readAt.plusSeconds(60));

        JsonNode dismissed = body(authPatch(bob, "/api/v1/notifications/820002/dismiss", Map.of())).get("data");
        Instant dismissedAt = Instant.parse(dismissed.get("dismissedAt").asString());
        assertThat(Instant.parse(body(authPatch(bob, "/api/v1/notifications/820002/dismiss", Map.of()))
                .get("data").get("dismissedAt").asString())).isEqualTo(dismissedAt);
        assertThat(body(authGet(bob, "/api/v1/notifications/unread-count")).get("data").get("count").asLong())
                .isZero();
        assertThat(body(authGet(bob, "/api/v1/notifications")).get("data").get("total").asLong()).isEqualTo(2);
        JsonNode withDismissed = body(authGet(bob, "/api/v1/notifications?includeDismissed=true")).get("data");
        assertThat(withDismissed.get("total").asLong()).isEqualTo(3);
        assertThat(item(withDismissed, 820002L).get("dismissed").asBoolean()).isTrue();
        assertThat(item(withDismissed, 820002L).get("read").asBoolean()).isFalse();

        // dismiss-all only touches current user's un-dismissed rows (including read ones).
        JsonNode dismissAll = body(authPost(bob, "/api/v1/notifications/dismiss-all", Map.of())).get("data");
        assertThat(dismissAll.get("dismissedCount").asInt()).isEqualTo(2);
        JsonNode dismissAgain = body(authPost(bob, "/api/v1/notifications/dismiss-all", Map.of())).get("data");
        assertThat(dismissAgain.get("dismissedCount").asInt()).isZero();
        assertThat(body(authGet(bob, "/api/v1/notifications")).get("data").get("total").asLong()).isZero();
        assertThat(body(authGet(bob, "/api/v1/notifications?includeDismissed=true")).get("data")
                .get("total").asLong()).isEqualTo(3);
        assertThat(body(authGet(bob, "/api/v1/notifications/unread-count")).get("data").get("count").asLong())
                .isZero();
        assertThat(body(authGet(alice, "/api/v1/notifications")).get("data").get("total").asLong()).isEqualTo(2);

        // Tenant override changes only new notifications' expire_at; cleanup deletes only expired rows.
        Instant aliceOldExpire = jdbc().queryForObject(
                "SELECT expire_at FROM mcp_user_notification WHERE id = 820012", Timestamp.class).toInstant();
        assertCode(authPut(root, "/api/v1/configs", Map.of("items", List.of(
                configItem("notify.retention_days", 5, "TENANT")))), 200, 20000);
        notificationService.publish(NotificationEvent.builder(NotificationEvent.REQUEST_APPROVED, 1L)
                .actor(userId("bob"), "bob").target("SERVICE", 601L, "Retention Svc")
                .request(7301L, "CREATE").requester(aliceId, "alice").comment("ok").build());
        awaitRowsForRequest(7301L, 1);
        Row newRow = rowsForRequest(7301L, "REQUEST_APPROVED").get(0);
        assertThat(newRow.expireAt()).isBetween(newRow.createdAt().plus(Duration.ofDays(5)).minusSeconds(60),
                newRow.createdAt().plus(Duration.ofDays(5)).plusSeconds(60));
        assertThat(jdbc().queryForObject(
                "SELECT expire_at FROM mcp_user_notification WHERE id = 820012", Timestamp.class).toInstant())
                .isEqualTo(aliceOldExpire);

        var cleanup = cleanupService.cleanupExpiredNotifications(clock.instant());
        assertThat(cleanup.deleted()).isGreaterThanOrEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user_notification WHERE id = 820011", Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user_notification WHERE id = 820012", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user_notification WHERE id = 820012 AND expire_at > ?",
                Integer.class, Timestamp.from(clock.instant()))).isEqualTo(1);
    }

    @Test
    void approvalEventsFanOutThroughNotificationApis() throws Exception {
        String root = rootToken();
        String alice = createUser(root, "alice", "USER", "AlicePass123");
        String bob = createUser(root, "bob", "ADMIN", "BobPass123");
        String carol = createUser(root, "carol", "USER", "CarolPass123");
        long aliceId = userId("alice");
        long bobId = userId("bob");
        long carolId = userId("carol");
        long rootId = rootUserId();
        assertCode(authPut(root, "/api/v1/configs", Map.of("items", List.of(
                configItem("access.change_mode", "APPROVAL", "TENANT")))), 200, 20000);

        MvcResult submitted = authPost(alice, "/api/v1/change-requests", createPayload(
                "SERVICE", draftService("Notify Svc", "notify", "http://127.0.0.1:9/api", "notify", true)));
        assertCode(submitted, 200, 20000);
        String requestId = body(submitted).get("data").get("id").asString();
        long reqId = Long.parseLong(requestId);
        awaitUserCount(bobId, 1);
        awaitUserCount(rootId, 1);
        assertThat(userCount(aliceId)).isZero();
        assertThat(userCount(carolId)).isZero();
        JsonNode bobList = body(authGet(bob, "/api/v1/notifications")).get("data");
        assertThat(bobList.get("total").asLong()).isEqualTo(1);
        JsonNode bobFirst = bobList.get("list").get(0);
        assertThat(bobFirst.get("type").asString()).isEqualTo("REQUEST_SUBMITTED");
        assertThat(bobFirst.get("title").asString()).isEqualTo("待审批：SERVICE CREATE「Notify Svc」");
        assertThat(bobFirst.get("requestId").asString()).isEqualTo(requestId);
        assertThat(bobFirst.get("read").asBoolean()).isFalse();

        MvcResult approved = authPost(bob, "/api/v1/change-requests/" + requestId + "/approve",
                Map.of("comment", "ok"));
        assertCode(approved, 200, 20000);
        long serviceId = Long.parseLong(body(approved).get("data").get("appliedObjectId").asString());
        awaitUserCount(aliceId, 2);
        awaitUserCount(carolId, 1);
        assertThat(userCount(bobId)).isEqualTo(1); // actor is excluded from OBJECT_CREATED
        JsonNode aliceList = body(authGet(alice, "/api/v1/notifications")).get("data");
        assertThat(aliceList.get("total").asLong()).isEqualTo(2);
        Set<String> aliceTypes = new TreeSet<>();
        for (JsonNode n : aliceList.get("list")) {
            aliceTypes.add(n.get("type").asString());
        }
        assertThat(aliceTypes).containsExactlyInAnyOrder("REQUEST_APPROVED", "OBJECT_CREATED");
        JsonNode aliceCreated = itemByType(aliceList, "OBJECT_CREATED");
        assertThat(aliceCreated.get("title").asString()).isEqualTo("新增服务：Notify Svc");
        assertThat(aliceCreated.get("targetId").asString()).isEqualTo(String.valueOf(serviceId));
        assertThat(aliceCreated.get("actorName").asString()).isEqualTo("bob");
        JsonNode carolList = body(authGet(carol, "/api/v1/notifications")).get("data");
        assertThat(carolList.get("total").asLong()).isEqualTo(1);
        assertThat(carolList.get("list").get(0).get("type").asString()).isEqualTo("OBJECT_CREATED");

        // Reject: comment in body, only requester gets REQUEST_REJECTED.
        MvcResult second = authPost(alice, "/api/v1/change-requests", createPayload(
                "SERVICE", draftService("Reject Svc", "reject", "http://127.0.0.1:9/api", "reject", true)));
        assertCode(second, 200, 20000);
        String rejectId = body(second).get("data").get("id").asString();
        awaitUserCount(bobId, 2);
        assertCode(authPost(bob, "/api/v1/change-requests/" + rejectId + "/reject",
                Map.of("comment", "not acceptable")), 200, 20000);
        awaitUserCount(aliceId, 3);
        JsonNode aliceAfterReject = body(authGet(alice, "/api/v1/notifications")).get("data");
        assertThat(aliceAfterReject.get("total").asLong()).isEqualTo(3);
        JsonNode rejected = itemByType(aliceAfterReject, "REQUEST_REJECTED");
        assertThat(rejected.get("title").asString()).isEqualTo("申请被驳回：Reject Svc");
        assertThat(rejected.get("body").asString()).contains("not acceptable");
        assertThat(rejected.get("requestId").asString()).isEqualTo(rejectId);
        assertThat(body(authGet(alice, "/api/v1/notifications/unread-count")).get("data").get("count").asLong())
                .isEqualTo(3);
    }

    // ---- helpers -------------------------------------------------------------

    @Test
    void rollbackSuppressesFanoutAndFailedDispatchNeverBreaksTheCaller() throws Exception {
        String root = rootToken();
        String alice = createUser(root, "alice", "USER", "AlicePass123");
        String bob = createUser(root, "bob", "ADMIN", "BobPass123");
        long aliceId = userId("alice");
        long bobId = userId("bob");
        assertThat(alice).isNotBlank();
        assertThat(bob).isNotBlank();

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        // Committed transaction: fan-out uses the explicit event tenant, not the
        // ambient tenant of the publishing thread.
        tx.executeWithoutResult(status -> TenantContext.runAs(999L,
                () -> notificationService.publish(NotificationEvent.builder(NotificationEvent.REQUEST_APPROVED, 1L)
                        .actor(bobId, "bob").target("SERVICE", 9101L, "Committed Svc")
                        .request(7501L, "UPDATE").requester(aliceId, "alice").comment("ok").build())));
        awaitRowsForRequest(7501L, 1);
        assertThat(jdbc().queryForObject(
                "SELECT tenant_id FROM mcp_user_notification WHERE request_id = 7501", Long.class))
                .isEqualTo(1L);

        // Rolled-back transaction: afterCommit never fires, so no row is written.
        tx.executeWithoutResult(status -> {
            notificationService.publish(NotificationEvent.builder(NotificationEvent.REQUEST_APPROVED, 1L)
                    .actor(bobId, "bob").target("SERVICE", 9102L, "Rollback Svc")
                    .request(7502L, "UPDATE").requester(aliceId, "alice").comment("rollback").build());
            status.setRollbackOnly();
        });
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user_notification WHERE request_id = 7502", Integer.class)).isZero();

        // A row that cannot be inserted (target_name > VARCHAR(200)) is skipped
        // with only a log; publish returns normally and later events still fan out.
        notificationService.publish(NotificationEvent.builder(NotificationEvent.OBJECT_CREATED, 1L)
                .actor(bobId, "bob").target("SERVICE", 9103L, "T".repeat(300))
                .request(7503L, "CREATE").createdAt(clock.instant()).build());
        notificationService.publish(NotificationEvent.builder(NotificationEvent.OBJECT_CREATED, 1L)
                .actor(bobId, "bob").target("SERVICE", 9104L, "Good Svc")
                .request(7504L, "CREATE").createdAt(clock.instant()).build());
        awaitRowsForRequest(7504L, 2); // root + alice; bob is the excluded actor
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user_notification WHERE request_id = 7503", Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user_notification WHERE request_id = 7504", Integer.class)).isEqualTo(2);
    }

    private void awaitTotalRows(int expected) throws Exception {
        long deadline = System.currentTimeMillis() + 5000L;
        int count = 0;
        while (System.currentTimeMillis() < deadline) {
            count = jdbc().queryForObject("SELECT COUNT(*) FROM mcp_user_notification", Integer.class);
            if (count >= expected) {
                break;
            }
            Thread.sleep(25L);
        }
        assertThat(count).isEqualTo(expected);
    }

    private void awaitRowsForRequest(long requestId, int expected) throws Exception {
        long deadline = System.currentTimeMillis() + 5000L;
        int count = 0;
        while (System.currentTimeMillis() < deadline) {
            count = jdbc().queryForObject(
                    "SELECT COUNT(*) FROM mcp_user_notification WHERE request_id = ?", Integer.class, requestId);
            if (count >= expected) {
                break;
            }
            Thread.sleep(25L);
        }
        assertThat(count).isEqualTo(expected);
    }

    private void awaitUserCount(long userId, int expected) throws Exception {
        long deadline = System.currentTimeMillis() + 5000L;
        int count = 0;
        while (System.currentTimeMillis() < deadline) {
            count = userCount(userId);
            if (count >= expected) {
                break;
            }
            Thread.sleep(25L);
        }
        assertThat(count).isEqualTo(expected);
    }

    private int userCount(long userId) {
        Integer value = jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user_notification WHERE user_id = ?", Integer.class, userId);
        return value == null ? 0 : value;
    }

    private List<Row> rowsForRequest(long requestId, String type) {
        return jdbc().query(
                "SELECT id, user_id, type, title, body, target_type, target_id, target_name,"
                        + " actor_user_id, actor_name, request_id, expire_at, created_at"
                        + " FROM mcp_user_notification WHERE request_id = ? AND type = ? ORDER BY user_id, id",
                (rs, index) -> row(rs), requestId, type);
    }

    private static Row row(ResultSet rs) throws SQLException {
        return new Row(
                rs.getLong("id"), rs.getLong("user_id"), rs.getString("type"),
                rs.getString("title"), rs.getString("body"), rs.getString("target_type"),
                nullableLong(rs, "target_id"), rs.getString("target_name"),
                nullableLong(rs, "actor_user_id"), rs.getString("actor_name"),
                nullableLong(rs, "request_id"),
                timestamp(rs, "expire_at"), timestamp(rs, "created_at"));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant timestamp(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static List<Long> userIds(List<Row> rows) {
        List<Long> ids = new ArrayList<>();
        for (Row row : rows) {
            ids.add(row.userId());
        }
        return ids;
    }

    private void insertFixture(long id, long userId, String type, String title, Instant createdAt,
                               Instant expireAt, Instant readAt, Instant dismissedAt) {
        String readSql = readAt == null ? "NULL" : "?";
        String dismissedSql = dismissedAt == null ? "NULL" : "?";
        List<Object> args = new ArrayList<>();
        args.add(id);
        args.add(userId);
        args.add(type);
        args.add(title);
        args.add("body-" + id);
        args.add("SERVICE");
        args.add(1L);
        args.add("target-" + id);
        args.add(1L);
        args.add("root");
        args.add(1L);
        if (readAt != null) {
            args.add(Timestamp.from(readAt));
        }
        if (dismissedAt != null) {
            args.add(Timestamp.from(dismissedAt));
        }
        args.add(Timestamp.from(expireAt));
        args.add(Timestamp.from(createdAt));
        args.add(1L);
        args.add(Timestamp.from(createdAt));
        args.add(1L);
        jdbc().update("INSERT INTO mcp_user_notification (id, tenant_id, user_id, type, title, body,"
                        + " target_type, target_id, target_name, actor_user_id, actor_name, request_id,"
                        + " read_at, dismissed_at, expire_at, created_at, created_by, updated_at,"
                        + " updated_by, version) VALUES (?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, " + readSql
                        + ", " + dismissedSql + ", ?, ?, ?, ?, ?, 0)",
                args.toArray());
    }

    private static JsonNode item(JsonNode page, long id) {
        for (JsonNode node : page.get("list")) {
            if (String.valueOf(id).equals(node.get("id").asString())) {
                return node;
            }
        }
        throw new AssertionError("notification " + id + " not found");
    }

    private static JsonNode itemByType(JsonNode page, String type) {
        for (JsonNode node : page.get("list")) {
            if (type.equals(node.get("type").asString())) {
                return node;
            }
        }
        throw new AssertionError("notification type " + type + " not found");
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        for (JsonNode node : page.get("list")) {
            ids.add(node.get("id").asString());
        }
        return ids;
    }

    private static Map<String, Object> configItem(String key, Object value, String scope) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("value", value);
        item.put("scope", scope);
        return item;
    }

    private static Map<String, Object> createPayload(String targetType, Object draft) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetType", targetType);
        payload.put("action", "CREATE");
        payload.put("draft", draft);
        return payload;
    }

    private static Map<String, Object> draftService(
            String name, String shortName, String urlPrefix, String description, Boolean enabled) {
        LinkedHashMap<String, Object> draft = new LinkedHashMap<>();
        draft.put("name", name);
        draft.put("shortName", shortName);
        draft.put("urlPrefix", urlPrefix);
        draft.put("description", description);
        draft.put("enabled", enabled);
        draft.put("tagIds", List.of());
        draft.put("authParams", List.of());
        return draft;
    }

    private String createUser(String root, String username, String role, String password) throws Exception {
        MvcResult created = authPost(root, "/api/v1/users", Map.of(
                "username", username, "displayName", username, "role", role, "password", password));
        assertCode(created, 200, 20000);
        long id = Long.parseLong(body(created).get("data").get("id").asString());
        clearMustChange(id, 1L);
        return loginToken("default", username, password);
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

    private MvcResult authPatch(String token, String path, Object payload) throws Exception {
        return mockMvc.perform(patch(path)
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
