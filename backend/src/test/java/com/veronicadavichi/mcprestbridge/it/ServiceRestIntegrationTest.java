package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ServiceRestIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String MISSING_ID = "999999999999999";

    @BeforeEach
    void cleanTables() {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_operation_log");
    }

    @Test
    void createsServiceWithMaskedAuthParamsAndAudits() throws Exception {
        String tagId = createTag("生产", "#1677FF");
        Map<String, Object> body = serviceBody("订单服务", "order", "http://example.test/api/", true);
        body.put("tagIds", List.of(tagId));
        body.put("description", "订单相关接口");
        List<Map<String, Object>> auth = new ArrayList<>();
        auth.add(authParam(null, "HEADER", "X-Api-Key", "apiKey", "s3cret", true, "AND", "加密钥"));
        auth.add(authParam(null, "QUERY", "tenant", "tenant", "", false, "AND", "空串固定值"));
        auth.add(authParam(null, "COOKIE", "sid", "sid", null, true, "AND", "动态会话"));
        body.put("authParams", auth);

        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andExpect(jsonPath("$.data.id").isString())
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.urlPrefix").value("http://example.test/api"))
                .andExpect(jsonPath("$.data.tags[0].id").value(tagId))
                .andExpect(jsonPath("$.data.authParams[0].value").value("***"))
                .andExpect(jsonPath("$.data.authParams[0].required").value(true))
                .andExpect(jsonPath("$.data.authParams[0].nonEmpty").value(false))
                .andExpect(jsonPath("$.data.authParams[0].overridable").value(false))
                .andExpect(jsonPath("$.data.authParams[1].value").value(""))
                .andExpect(jsonPath("$.data.authParams[2].value").isEmpty())
                .andExpect(jsonPath("$.data.authParams[2].overridable").value(true))
                .andReturn();
        JsonNode data = JSON.readTree(result.getResponse().getContentAsString()).get("data");
        String serviceId = data.get("id").asString();
        String firstParamId = data.get("authParams").get(0).get("id").asString();

        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE tenant_id = 1 AND action = 'SERVICE_CREATE' "
                        + "AND target_type = 'SERVICE' AND target_id = ?",
                Integer.class, Long.parseLong(serviceId))).isEqualTo(1);
        String detail = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'SERVICE_CREATE'", String.class);
        assertThat(detail).contains("订单服务").doesNotContain("s3cret", "order");
        assertThat(jdbc().queryForObject(
                "SELECT value FROM mcp_service_auth_param WHERE id = ?",
                String.class, Long.parseLong(firstParamId))).isEqualTo("s3cret");

        mockMvc.perform(get("/api/v1/services/{id}", serviceId).header("X-Trace-Id", "svc-detail-trace"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("订单服务"))
                .andExpect(jsonPath("$.data.authParams[0].value").value("***"))
                .andExpect(jsonPath("$.data.tags[0].name").value("生产"));

        mockMvc.perform(get("/api/v1/services/{id}", MISSING_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));
    }

    @Test
    void updatePreservesMaskedValueAndRejectsStaleVersion() throws Exception {
        String tagId = createTag("核心", "#52C41A");
        Map<String, Object> create = serviceBody("用户服务", "user", "http://example.test", true);
        create.put("tagIds", List.of(tagId));
        create.put("authParams", List.of(
                authParam(null, "HEADER", "X-Key", "apiKey", "keep-me", true, "AND", "密钥"),
                authParam(null, "QUERY", "extra", "extra", "old", false, "AND", "参数")));
        JsonNode created = performAndParse(post("/api/v1/services"), create, 200);
        String serviceId = created.get("data").get("id").asString();
        JsonNode auth = created.get("data").get("authParams");
        String firstId = auth.get(0).get("id").asString();
        String secondId = auth.get(1).get("id").asString();

        Map<String, Object> update = serviceBody("用户服务V2", "user", "http://example.test/v2", true);
        update.put("tagIds", List.of());
        update.put("version", 0);
        update.put("authParams", List.of(
                authParam(firstId, "HEADER", "X-Key", "apiKey", "***", true, "AND", "密钥"),
                authParam(null, "COOKIE", "sid", "sid", null, true, "AND", "动态会话"),
                authParam(secondId, "QUERY", "extra", "extra", "new", false, "AND", "参数")));
        JsonNode updated = performAndParse(put("/api/v1/services/{id}", serviceId), update, 200);
        assertThat(updated.get("data").get("version").asInt()).isEqualTo(1);
        assertThat(updated.get("data").get("name").asString()).isEqualTo("用户服务V2");
        assertThat(updated.get("data").get("tags")).isEmpty();
        assertThat(updated.get("data").get("authParams")).hasSize(3);
        assertThat(updated.get("data").get("authParams").get(0).get("value").asString()).isEqualTo("***");
        assertThat(jdbc().queryForObject(
                "SELECT value FROM mcp_service_auth_param WHERE id = ?",
                String.class, Long.parseLong(firstId))).isEqualTo("keep-me");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service_auth_param WHERE deleted_seq <> 0", Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service_tag WHERE service_id = ?",
                Integer.class, Long.parseLong(serviceId))).isZero();

        Map<String, Object> stale = serviceBody("用户服务V2", "user", "http://example.test/v2", true);
        stale.put("version", 0);
        mockMvc.perform(put("/api/v1/services/{id}", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(stale)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.data.current.version").value(1))
                .andExpect(jsonPath("$.data.current.id").value(serviceId));

        mockMvc.perform(delete("/api/v1/services/{id}", serviceId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.data.current.version").value(1));
        mockMvc.perform(delete("/api/v1/services/{id}", serviceId).param("version", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/v1/services/{id}", serviceId))
                .andExpect(status().isNotFound());
    }

    @Test
    void validationCollectsAllErrorsAndEnforcesNormalizedNameUniqueness() throws Exception {
        Map<String, Object> invalid = new LinkedHashMap<>();
        invalid.put("name", "   ");
        invalid.put("shortName", "123456789");
        invalid.put("urlPrefix", "http://example.test/?x=1");
        invalid.put("tagIds", List.of(MISSING_ID));
        invalid.put("authParams", List.of(
                authParam(null, "HEADER", "h", "dup", "v", true, "AND", null),
                authParam(null, "QUERY", "q", "dup", "v2", true, "AND", null),
                authParam(null, "COOKIE", "c", "dyn", null, true, "OR", "动态"),
                authParam(null, "HEADER", "x", "bad-name", "v", true, "AND", null),
                authParam(null, "HEADER", "y", "mask", "***", true, "AND", null)));
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andReturn();
        JsonNode errors = JSON.readTree(result.getResponse().getContentAsString()).get("data").get("errors");
        List<String> fields = new ArrayList<>();
        for (JsonNode error : errors) {
            fields.add(error.get("field").asString());
        }
        assertThat(fields).contains(
                "name", "shortName", "urlPrefix", "tagIds", "authParams[1].mcpName",
                "authParams[2].relation", "authParams[3].mcpName", "authParams[4].value");
        assertThat(fields).isSorted();

        Map<String, Object> valid = serviceBody("Alpha", "alpha", "http://example.test", true);
        performAndParse(post("/api/v1/services"), valid, 200);
        Map<String, Object> duplicate = serviceBody(" alpha ", "alpha", "http://example.test", true);
        MvcResult duplicateResult = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(duplicate)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002))
                .andExpect(jsonPath("$.message").value("服务名已存在"))
                .andReturn();
        assertThat(duplicateResult.getResponse().getContentAsString()).doesNotContain("alpha");

        Map<String, Object> invalidShort = serviceBody("中文简称", "一二三四五", "http://example.test", true);
        mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(invalidShort)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("shortName"));
    }

    @Test
    void listsWithKeywordTagAndEnabledFiltersAndOptionsExposeNoAuth() throws Exception {
        String alpha = createTag("Alpha", null);
        String beta = createTag("Beta", null);
        Map<String, Object> order = serviceBody("Order API", "order", "http://example.test/order", true);
        order.put("description", "Handles orders");
        order.put("tagIds", List.of(alpha));
        performAndParse(post("/api/v1/services"), order, 200);
        Map<String, Object> user = serviceBody("User API", "user", "http://example.test/user", false);
        user.put("description", "Handles people");
        user.put("tagIds", List.of(beta));
        performAndParse(post("/api/v1/services"), user, 200);
        Map<String, Object> tool = serviceBody("Beta Tool", "tool", "http://example.test/tool", true);
        tool.put("tagIds", List.of(alpha, beta));
        performAndParse(post("/api/v1/services"), tool, 200);

        mockMvc.perform(get("/api/v1/services").param("keyword", "ORDER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].name").value("Order API"));
        mockMvc.perform(get("/api/v1/services").param("keyword", "PEOPLE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].name").value("User API"));
        mockMvc.perform(get("/api/v1/services").param("tagIds", alpha))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        mockMvc.perform(get("/api/v1/services").param("tagIds", alpha + "," + beta))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));
        mockMvc.perform(get("/api/v1/services").param("enabled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].name").value("User API"));
        mockMvc.perform(get("/api/v1/services"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.list[0].name").value("Beta Tool"))
                .andExpect(jsonPath("$.data.list[0].authParams").doesNotExist());
        mockMvc.perform(get("/api/v1/services").param("page", "2").param("pageSize", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.list.length()").value(1))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.pageSize").value(2));
        mockMvc.perform(get("/api/v1/services").param("tagIds", MISSING_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        mockMvc.perform(get("/api/v1/services/options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].name").value("Beta Tool"))
                .andExpect(jsonPath("$.data[1].name").value("Order API"))
                .andExpect(jsonPath("$.data[2].name").value("User API"))
                .andExpect(jsonPath("$.data[0].urlPrefix").doesNotExist())
                .andExpect(jsonPath("$.data[0].authParams").doesNotExist());
    }

    @Test
    void deleteCascadesToolsAuthParamsAndTagsAndAllowsSameNameRebuild() throws Exception {
        String tagId = createTag("级联", null);
        Map<String, Object> body = serviceBody("Cascade", "cas", "http://example.test", true);
        body.put("tagIds", List.of(tagId));
        body.put("authParams", List.of(
                authParam(null, "HEADER", "X-Key", "apiKey", "secret", true, "AND", "密钥")));
        JsonNode created = performAndParse(post("/api/v1/services"), body, 200);
        String serviceId = created.get("data").get("id").asString();
        String authId = created.get("data").get("authParams").get(0).get("id").asString();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc().update("""
                INSERT INTO mcp_tool (
                    id, tenant_id, service_id, name, name_norm, http_method, origin_path,
                    mcp_path, enabled, param_count, created_at, updated_at, version, deleted_seq
                ) VALUES (?, 1, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, 0, 0)""",
                88001L, Long.parseLong(serviceId), "cascade-tool", "cascade-tool",
                "GET", "/echo", "/echo", true, now, now);

        mockMvc.perform(delete("/api/v1/services/{id}", serviceId).param("version", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andExpect(jsonPath("$.data").isEmpty());

        assertThat(jdbc().queryForObject(
                "SELECT CASE WHEN deleted_seq = id THEN 1 ELSE 0 END FROM mcp_service WHERE id = ?",
                Integer.class, Long.parseLong(serviceId))).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT CASE WHEN deleted_seq = id THEN 1 ELSE 0 END FROM mcp_service_auth_param WHERE id = ?",
                Integer.class, Long.parseLong(authId))).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT CASE WHEN deleted_seq = id THEN 1 ELSE 0 END FROM mcp_tool WHERE id = 88001",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service_tag WHERE service_id = ?",
                Integer.class, Long.parseLong(serviceId))).isZero();
        String detail = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'SERVICE_DELETE'", String.class);
        assertThat(detail).contains("\"toolCount\": 1", "Cascade").doesNotContain("secret", "http");

        JsonNode rebuilt = performAndParse(post("/api/v1/services"),
                serviceBody("Cascade", "cas", "http://example.test", true), 200);
        assertThat(rebuilt.get("data").get("id").asString()).isNotEqualTo(serviceId);
        mockMvc.perform(get("/api/v1/services/options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value("Cascade"));
    }

    @Test
    void updateCanClearNullableFieldsAndTurnAFixedAuthParamDynamic() throws Exception {
        Map<String, Object> create = serviceBody("Nullable test", "null", "http://example.test", true);
        create.put("description", "to be cleared");
        create.put("authParams", List.of(
                authParam(null, "HEADER", "X-Key", "apiKey", "fixed", true, "AND", "fixed")));
        JsonNode created = performAndParse(post("/api/v1/services"), create, 200);
        String serviceId = created.get("data").get("id").asString();
        String paramId = created.get("data").get("authParams").get(0).get("id").asString();
        assertThat(created.get("data").get("description").asString()).isEqualTo("to be cleared");

        Map<String, Object> update = serviceBody("Nullable test", "null", "http://example.test", true);
        update.put("description", null);
        update.put("version", 0);
        update.put("authParams", List.of(
                authParam(paramId, "HEADER", "X-Key", "apiKey", null, true, "AND", "now dynamic")));
        mockMvc.perform(put("/api/v1/services/{id}", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.description").isEmpty())
                .andExpect(jsonPath("$.data.authParams[0].id").value(paramId))
                .andExpect(jsonPath("$.data.authParams[0].value").isEmpty())
                .andExpect(jsonPath("$.data.authParams[0].overridable").value(true))
                .andExpect(jsonPath("$.data.authParams[0].description").value("now dynamic"));
        assertThat(jdbc().queryForObject(
                "SELECT value FROM mcp_service_auth_param WHERE id = ?",
                String.class, Long.parseLong(paramId))).isNull();
        assertThat(jdbc().queryForObject(
                "SELECT description FROM mcp_service WHERE id = ?",
                String.class, Long.parseLong(serviceId))).isNull();
    }

    @Test
    void dynamicAuthParamNamesMustNotCollideWithToolPathOrParamNames() throws Exception {
        JsonNode created = performAndParse(post("/api/v1/services"),
                serviceBody("Tool conflict", "conf", "http://example.test", true), 200);
        String serviceId = created.get("data").get("id").asString();
        Timestamp now = Timestamp.from(Instant.now());
        String jsonParam = "postgresql".equals(TEST_DIALECT) ? "CAST(? AS JSONB)" : "?";
        jdbc().update("""
                INSERT INTO mcp_tool (
                    id, tenant_id, service_id, name, name_norm, http_method, origin_path,
                    mcp_path, enabled, request_json, param_count, created_at, updated_at, version, deleted_seq
                ) VALUES (?, 1, ?, ?, ?, 'POST', ?, ?, TRUE, %s, 1, ?, ?, 0, 0)"""
                        .formatted(jsonParam),
                88_002L, Long.parseLong(serviceId), "conflict-tool", "conflict-tool",
                "/echo/{pathId}", "/echo/{pathId}",
                "{\"headers\":[{\"mcpName\":\"apiKey\",\"value\":null}]}", now, now);

        Map<String, Object> collision = serviceBody("Tool conflict", "conf", "http://example.test", true);
        collision.put("version", 0);
        collision.put("authParams", List.of(
                authParam(null, "HEADER", "X-Key", "apiKey", null, true, "AND", "冲突")));
        mockMvc.perform(put("/api/v1/services/{id}", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(collision)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("authParams[0].mcpName"));

        Map<String, Object> pathCollision = serviceBody("Tool conflict", "conf", "http://example.test", true);
        pathCollision.put("version", 0);
        pathCollision.put("authParams", List.of(
                authParam(null, "QUERY", "pathId", "pathId", null, true, "AND", "路径冲突")));
        mockMvc.perform(put("/api/v1/services/{id}", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(pathCollision)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("authParams[0].mcpName"));

        Map<String, Object> fixed = serviceBody("Tool conflict", "conf", "http://example.test", true);
        fixed.put("version", 0);
        fixed.put("authParams", List.of(
                authParam(null, "HEADER", "X-Key", "apiKey", "fixed", true, "AND", "固定不冲突")));
        mockMvc.perform(put("/api/v1/services/{id}", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(fixed)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authParams[0].value").value("***"));
    }

    @Test
    void patchStatusIsIdempotentAndAuditsOnlyRealChanges() throws Exception {
        JsonNode created = performAndParse(post("/api/v1/services"),
                serviceBody("Status test", "stat", "http://example.test", true), 200);
        String serviceId = created.get("data").get("id").asString();

        mockMvc.perform(patch("/api/v1/services/{id}/status", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(serviceId))
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.version").value(1));
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'SERVICE_STATUS'", Integer.class))
                .isEqualTo(1);

        mockMvc.perform(patch("/api/v1/services/{id}/status", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.version").value(1));
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'SERVICE_STATUS'", Integer.class))
                .isEqualTo(1);

        mockMvc.perform(patch("/api/v1/services/{id}/status", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("enabled"));
        mockMvc.perform(patch("/api/v1/services/{id}/status", MISSING_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));
        assertThat(jdbc().queryForObject(
                "SELECT version FROM mcp_service WHERE id = ?", Integer.class, Long.parseLong(serviceId)))
                .isEqualTo(1);
    }

    private String createTag(String name, String color) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("color", color);
        JsonNode created = performAndParse(post("/api/v1/tags"), body, 200);
        return created.get("data").get("id").asString();
    }

    private static Map<String, Object> serviceBody(
            String name, String shortName, String urlPrefix, boolean enabled) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", shortName);
        body.put("urlPrefix", urlPrefix);
        body.put("enabled", enabled);
        return body;
    }

    private static Map<String, Object> authParam(
            String id,
            String location,
            String originName,
            String mcpName,
            String value,
            boolean sensitive,
            String relation,
            String description) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (id != null) {
            row.put("id", id);
        }
        row.put("location", location);
        row.put("originName", originName);
        row.put("mcpName", mcpName);
        row.put("description", description);
        row.put("value", value);
        row.put("sensitive", sensitive);
        row.put("relation", relation);
        return row;
    }

    private JsonNode performAndParse(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            Object body,
            int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(request
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }
}
