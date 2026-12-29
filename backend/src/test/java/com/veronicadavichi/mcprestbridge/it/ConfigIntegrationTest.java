package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.veronicadavichi.mcprestbridge.config.ConfigCache;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.artifacts.service.ArtifactCleanupScheduler;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupBatchExecutor;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupService;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ConfigIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final List<String> KEYS = List.of(
            "access.change_mode", "auth.console_jwt_ttl_minutes", "mcp.file_interface_enabled",
            "mcp.upstream_timeout_ms", "log.retention_days", "notify.retention_days",
            "import.max_file_mb", "artifact.size_warn_mb", "artifact.ttl_hours",
            "artifact.url_ttl_minutes", "artifact.cleanup_cron");

    @Autowired
    private ConfigService configService;
    @Autowired
    private CleanupService cleanupService;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private Clock clock;
    @Autowired
    private ArtifactCleanupScheduler cleanupScheduler;

    @BeforeEach
    void clean() {
        jdbc().update("DELETE FROM mcp_config");
        jdbc().update("DELETE FROM mcp_operation_log");
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        configService.invalidate(1L);
    }

    @AfterEach
    void restoreSharedContext() {
        clean();
    }

    @Test
    void listDefaultsValidationUpsertChainAuditAndBroadcast() throws Exception {
        JsonNode listed = body(call(get("/api/v1/configs"), null));
        assertThat(listed.get("code").asInt()).isEqualTo(20000);
        JsonNode items = listed.get("data").get("items");
        assertThat(items.size()).isEqualTo(11);
        for (String key : KEYS) {
            assertThat(findItem(items, key)).as(key).isNotNull();
        }
        JsonNode ttl = findItem(items, "auth.console_jwt_ttl_minutes");
        assertThat(ttl.get("valueType").asString()).isEqualTo("INT");
        assertThat(ttl.get("defaultValue").asInt()).isEqualTo(10080);
        assertThat(ttl.get("globalValue").isNull()).isTrue();
        assertThat(ttl.get("tenantValue").isNull()).isTrue();
        assertThat(ttl.get("effectiveValue").asInt()).isEqualTo(10080);
        JsonNode file = findItem(items, "mcp.file_interface_enabled");
        assertThat(file.get("valueType").asString()).isEqualTo("BOOL");
        assertThat(file.get("defaultValue").asBoolean()).isTrue();
        assertThat(file.get("effectiveValue").asBoolean()).isTrue();
        assertThat(findItem(items, "access.change_mode").get("defaultValue").asString()).isEqualTo("SIMPLE");
        assertThat(findItem(items, "artifact.cleanup_cron").get("defaultValue").asString())
                .isEqualTo("0 30 3 * * ?");
        assertThat(findItem(items, "log.retention_days").get("defaultValue").asInt()).isEqualTo(180);
        assertThat(findItem(items, "notify.retention_days").get("defaultValue").asInt()).isEqualTo(30);
        assertThat(findItem(items, "import.max_file_mb").get("defaultValue").asInt()).isEqualTo(10);
        assertThat(findItem(items, "artifact.size_warn_mb").get("defaultValue").asInt()).isEqualTo(20);
        assertThat(findItem(items, "artifact.ttl_hours").get("defaultValue").asInt()).isEqualTo(168);
        assertThat(findItem(items, "artifact.url_ttl_minutes").get("defaultValue").asInt()).isEqualTo(15);
        assertThat(findItem(items, "mcp.upstream_timeout_ms").get("defaultValue").asInt()).isEqualTo(15000);
        assertThat(ttl.get("editable").asBoolean()).isTrue();

        // Structure / whitelist / type / range / enum / cron / duplicate / scope errors.
        assertInvalid(Map.of("items", List.of()), "items");
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            many.add(configItem("log.retention_days", 180, "TENANT"));
        }
        assertInvalid(Map.of("items", many), "items");
        assertInvalid(Map.of("items", List.of(configItem("unknown.key", 1, "TENANT"))), "items[0].key");
        assertInvalid(Map.of("items", List.of(configItem("plain-int", "5", "TENANT"))), "items[0].key");
        assertInvalid(Map.of("items", List.of(configItem("auth.console_jwt_ttl_minutes", "60", "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("mcp.file_interface_enabled", "true", "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("auth.console_jwt_ttl_minutes", 4, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("auth.console_jwt_ttl_minutes", 43201, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("mcp.upstream_timeout_ms", 499, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("mcp.upstream_timeout_ms", 19001, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("log.retention_days", 0, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("log.retention_days", 3651, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("notify.retention_days", 0, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("notify.retention_days", 366, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("import.max_file_mb", 0, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("import.max_file_mb", 101, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("artifact.size_warn_mb", 1025, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("artifact.ttl_hours", 0, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("artifact.ttl_hours", 721, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("artifact.url_ttl_minutes", 0, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("artifact.url_ttl_minutes", 1441, "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("access.change_mode", "approval", "TENANT"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("artifact.cleanup_cron", "", "GLOBAL"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("artifact.cleanup_cron", "0 0 3 * *", "GLOBAL"))),
                "items[0].value");
        assertInvalid(Map.of("items", List.of(configItem("log.retention_days", 180, "ORG"))),
                "items[0].scope");
        assertInvalid(Map.of("items", List.of(
                configItem("log.retention_days", 180, "TENANT"),
                configItem("log.retention_days", 181, "TENANT"))), "items[1].key");
        assertInvalid(Map.of("items", List.of(configItem("artifact.cleanup_cron", "0 15 4 * * ?", "TENANT"))),
                "items[0].scope");
        // A batch with one valid and one invalid item must leave the table untouched.
        assertInvalid(Map.of("items", List.of(
                configItem("log.retention_days", 100, "TENANT"),
                configItem("artifact.ttl_hours", 9999, "TENANT"))), "items[1].value");
        assertThat(count("SELECT COUNT(*) FROM mcp_config")).isZero();

        // GLOBAL batch.
        JsonNode globalSaved = body(call(put("/api/v1/configs"), Map.of("items", List.of(
                configItem("mcp.file_interface_enabled", false, "GLOBAL"),
                configItem("auth.console_jwt_ttl_minutes", 60, "GLOBAL"),
                configItem("artifact.cleanup_cron", "0 15 4 * * ?", "GLOBAL")))));
        assertThat(globalSaved.get("code").asInt()).isEqualTo(20000);
        JsonNode globalItems = globalSaved.get("data").get("items");
        assertThat(findItem(globalItems, "mcp.file_interface_enabled").get("effectiveValue").asBoolean()).isFalse();
        assertThat(findItem(globalItems, "auth.console_jwt_ttl_minutes").get("globalValue").asInt()).isEqualTo(60);
        assertThat(findItem(globalItems, "artifact.cleanup_cron").get("globalValue").asString())
                .isEqualTo("0 15 4 * * ?");
        assertThat(cleanupScheduler.cronExpression()).contains("15 4");
        assertThat(count("SELECT COUNT(*) FROM mcp_config WHERE scope = 'GLOBAL' AND tenant_id = 0")).isEqualTo(3);
        assertThat(jdbc().queryForObject(
                "SELECT value_type FROM mcp_config WHERE config_key = 'mcp.file_interface_enabled'", String.class))
                .isEqualTo("BOOL");
        assertThat(jdbc().queryForObject(
                "SELECT value_type FROM mcp_config WHERE config_key = 'artifact.cleanup_cron'", String.class))
                .isEqualTo("STRING");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE source = 'CONSOLE' AND action = 'CONFIG_UPDATE'"
                        + " AND user_id = 0 AND user_name = 'dev' AND " + detailText() + " LIKE '%keys%'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'CONFIG_UPDATE' AND "
                        + detailText() + " LIKE '%APPROVAL%'", Integer.class)).isZero();

        // TENANT batch overrides GLOBAL for the current tenant only.
        JsonNode tenantSaved = body(call(put("/api/v1/configs"), Map.of("items", List.of(
                configItem("auth.console_jwt_ttl_minutes", 120, "TENANT"),
                configItem("access.change_mode", "APPROVAL", "TENANT"),
                configItem("artifact.ttl_hours", 24, "TENANT"),
                configItem("import.max_file_mb", 20, "TENANT")))));
        assertThat(tenantSaved.get("code").asInt()).isEqualTo(20000);
        JsonNode tenantItems = tenantSaved.get("data").get("items");
        assertThat(findItem(tenantItems, "auth.console_jwt_ttl_minutes").get("globalValue").asInt()).isEqualTo(60);
        assertThat(findItem(tenantItems, "auth.console_jwt_ttl_minutes").get("tenantValue").asInt()).isEqualTo(120);
        assertThat(findItem(tenantItems, "auth.console_jwt_ttl_minutes").get("effectiveValue").asInt()).isEqualTo(120);
        assertThat(findItem(tenantItems, "mcp.file_interface_enabled").get("effectiveValue").asBoolean()).isFalse();
        assertThat(findItem(tenantItems, "access.change_mode").get("effectiveValue").asString()).isEqualTo("APPROVAL");
        assertThat(count("SELECT COUNT(*) FROM mcp_config WHERE scope = 'TENANT' AND tenant_id = 1")).isEqualTo(4);
        assertThat(configService.consoleJwtTtlMinutes(1L)).isEqualTo(120);
        assertThat(configService.fileInterfaceEnabled(1L)).isFalse();
        assertThat(configService.changeMode(1L)).isEqualTo("APPROVAL");
        assertThat(configService.artifactTtlHours(1L)).isEqualTo(24);
        assertThat(configService.importMaxFileMb(1L)).isEqualTo(20);
        assertThat(configService.artifactCleanupCron()).isEqualTo("0 15 4 * * ?");
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'CONFIG_UPDATE'")).isEqualTo(2);

        // Updating an existing key upserts the same row and bumps version.
        String rowId = jdbc().queryForObject(
                "SELECT id FROM mcp_config WHERE scope = 'GLOBAL' AND config_key = 'auth.console_jwt_ttl_minutes'",
                String.class);
        int beforeVersion = jdbc().queryForObject(
                "SELECT version FROM mcp_config WHERE id = ?", Integer.class, Long.parseLong(rowId));
        JsonNode updated = body(call(put("/api/v1/configs"), Map.of("items", List.of(
                configItem("auth.console_jwt_ttl_minutes", 90, "GLOBAL")))));
        assertThat(findItem(updated.get("data").get("items"), "auth.console_jwt_ttl_minutes")
                .get("globalValue").asInt()).isEqualTo(90);
        assertThat(count("SELECT COUNT(*) FROM mcp_config WHERE config_key = 'auth.console_jwt_ttl_minutes'"))
                .isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT version FROM mcp_config WHERE id = ?", Integer.class, Long.parseLong(rowId)))
                .isEqualTo(beforeVersion + 1);
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'CONFIG_UPDATE'")).isEqualTo(3);

        // Redis invalidation broadcast reaches a second ConfigCache instance (60s local cache).
        ConfigCache second = new ConfigCache(clock, redis);
        second.afterPropertiesSet();
        try {
            Map<String, String> seeded = second.getOrLoad(1L,
                    id -> Map.of("auth.console_jwt_ttl_minutes", "111"));
            assertThat(seeded.get("auth.console_jwt_ttl_minutes")).isEqualTo("111");
            JsonNode postChange = body(call(put("/api/v1/configs"), Map.of("items", List.of(
                    configItem("auth.console_jwt_ttl_minutes", 130, "TENANT")))));
            assertThat(postChange.get("code").asInt()).isEqualTo(20000);
            String seen = null;
            long deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline) {
                seen = second.getOrLoad(1L,
                        id -> Map.of("auth.console_jwt_ttl_minutes", "130")).get("auth.console_jwt_ttl_minutes");
                if ("130".equals(seen)) {
                    break;
                }
                Thread.sleep(50L);
            }
            assertThat(seen).isEqualTo("130");
        } finally {
            second.destroy();
        }
    }

    @Test
    void logRetentionUsesTenantOverrideAndImportUsesTenantLimit() throws Exception {
        Instant now = clock.instant();
        insertOperationLog(910001L, 1L, now.minus(Duration.ofDays(40)));
        insertOperationLog(910002L, 1L, now.minus(Duration.ofDays(10)));
        insertOperationLog(910003L, 2L, now.minus(Duration.ofDays(40)));
        call(put("/api/v1/configs"), Map.of("items", List.of(
                configItem("log.retention_days", 30, "TENANT"))));
        CleanupBatchExecutor.Result result =
                cleanupService.cleanupExpiredOperationLogs(now, configService::logRetentionDays);
        assertThat(result.deleted()).isEqualTo(1);
        assertThat(jdbc().queryForList(
                "SELECT id FROM mcp_operation_log WHERE action = 'WIRING_TEST' ORDER BY id", Long.class))
                .containsExactly(910002L, 910003L);

        // import.max_file_mb is enforced per tenant on upload (not only at config read time).
        call(put("/api/v1/configs"), Map.of("items", List.of(
                configItem("import.max_file_mb", 1, "TENANT"))));
        assertThat(configService.importMaxFileMb(1L)).isEqualTo(1);
        MvcResult serviceCreated = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "name", "Import Limit Svc", "shortName", "implim",
                                "urlPrefix", "http://127.0.0.1:9/api", "enabled", true))))
                .andReturn();
        assertThat(serviceCreated.getResponse().getStatus())
                .as(serviceCreated.getResponse().getContentAsString()).isEqualTo(200);
        String serviceId = body(serviceCreated).get("data").get("id").asString();
        byte[] tooBig = new byte[1024 * 1024 + 1];
        java.util.Arrays.fill(tooBig, (byte) ' ');
        MockMultipartFile huge = new MockMultipartFile("file", "huge.json", "application/json", tooBig);
        MvcResult upload = mockMvc.perform(multipart("/api/v1/services/{id}/imports", serviceId).file(huge))
                .andReturn();
        assertThat(upload.getResponse().getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(upload.getResponse().getContentAsString()).get("code").asInt())
                .isEqualTo(40001);
        assertThat(upload.getResponse().getContentAsString()).contains("文件超过 1MB");
    }

    private MvcResult call(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder,
                           Object payload) throws Exception {
        if (payload != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(payload));
        }
        return mockMvc.perform(builder).andReturn();
    }

    private void assertInvalid(Object payload, String expectedField) throws Exception {
        MvcResult result = call(put("/api/v1/configs"), payload);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(400);
        JsonNode body = JSON.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("code").asInt()).isEqualTo(40001);
        assertThat(body.get("data").get("errors").get(0).get("field").asString()).isEqualTo(expectedField);
    }

    private static Map<String, Object> configItem(String key, Object value, String scope) {
        LinkedHashMap<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("value", value);
        item.put("scope", scope);
        return item;
    }

    private static JsonNode findItem(JsonNode items, String key) {
        for (JsonNode item : items) {
            if (key.equals(item.get("key").asString())) {
                return item;
            }
        }
        return null;
    }

    private void insertOperationLog(long id, long tenantId, Instant createdAt) {
        jdbc().update("INSERT INTO mcp_operation_log (id, tenant_id, source, action, result, created_at)"
                        + " VALUES (?, ?, 'CONSOLE', 'WIRING_TEST', 'SUCCESS', ?)",
                id, tenantId, Timestamp.from(createdAt));
    }

    private int count(String sql) {
        Integer value = jdbc().queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static String detailText() {
        return "postgresql".equals(TEST_DIALECT) ? "CAST(detail_json AS TEXT)" : "CAST(detail_json AS CHAR)";
    }

    private static JsonNode body(MvcResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (Exception ex) {
            throw new AssertionError("not JSON: " + ex.getMessage(), ex);
        }
    }
}
