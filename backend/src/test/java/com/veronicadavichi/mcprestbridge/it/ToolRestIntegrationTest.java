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

class ToolRestIntegrationTest extends AbstractIntegrationTest {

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
    void createDerivesPathParamsMasksSensitiveValuesAndFeedsList() throws Exception {
        String serviceId = createService("Tool service");
        Map<String, Object> request = new LinkedHashMap<>();
        List<Map<String, Object>> headers = new ArrayList<>();
        headers.add(param("X-Token", "token", "string", null, true, "动态令牌"));
        request.put("headers", headers);
        request.put("queryParams", List.of(
                param("q", "query", "string", "fixed", false, null)));
        request.put("cookies", List.of(
                param("sid", "sid", "string", "", false, null)));
        request.put("requestBody", Map.of(
                "type", "json",
                "params", List.of(param("message", "message", "string", "hello", true, null))));
        Map<String, Object> body = toolBody("echoTool", serviceId, "/items/{id}/echo");
        body.put("request", request);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", Map.of("type", "json", "example", "{\"ok\":true}"));
        response.put("failure", null);
        body.put("response", response);

        JsonNode created = postJson("/api/v1/tools", body);
        assertThat(created.get("code").asInt()).isEqualTo(20000);
        JsonNode data = created.get("data");
        String toolId = data.get("id").asString();
        assertThat(data.get("serviceId").asString()).isEqualTo(serviceId);
        assertThat(data.get("serviceName").asString()).isEqualTo("Tool service");
        assertThat(data.get("enabled").asBoolean()).isTrue();
        assertThat(data.get("version").asInt()).isZero();
        assertThat(data.get("paramCount").asInt()).isEqualTo(5);
        assertThat(data.get("mcpPath").asString()).isEqualTo("/items/{id}/echo");
        JsonNode pathParam = data.get("request").get("pathParams").get(0);
        assertThat(pathParam.get("originName").asString()).isEqualTo("id");
        assertThat(pathParam.get("mcpName").asString()).isEqualTo("id");
        assertThat(pathParam.get("type").asString()).isEqualTo("string");
        assertThat(pathParam.get("required").asBoolean()).isTrue();
        assertThat(pathParam.get("nonEmpty").asBoolean()).isTrue();
        assertThat(pathParam.get("overridable").asBoolean()).isTrue();
        assertThat(pathParam.get("value").isNull()).isTrue();
        assertThat(data.get("request").get("headers").get(0).get("value").isNull()).isTrue();
        assertThat(data.get("request").get("queryParams").get(0).get("value").asString()).isEqualTo("fixed");
        assertThat(data.get("request").get("cookies").get(0).get("value").asString()).isEmpty();
        // Sensitive fixed values are never returned in detail (default sensitive=true).
        assertThat(data.get("request").get("requestBody").get("params").get(0).get("value").asString())
                .isEqualTo("***");
        assertThat(data.get("response").get("success").get("example").asString()).contains("\"ok\"");

        assertThat(jdbc().queryForObject(
                "SELECT param_count FROM mcp_tool WHERE id = ?", Integer.class, Long.parseLong(toolId)))
                .isEqualTo(5);
        String stored = jdbc().queryForObject(
                "SELECT request_json FROM mcp_tool WHERE id = ?", String.class, Long.parseLong(toolId));
        assertThat(stored).contains("pathParams", "hello").doesNotContain("\"***\"");
        String audit = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'TOOL_CREATE'", String.class);
        assertThat(audit).contains("echoTool").doesNotContain("hello", "fixed", "secret");

        mockMvc.perform(get("/api/v1/tools/{id}", toolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("echoTool"))
                .andExpect(jsonPath("$.data.paramCount").value(5));
        mockMvc.perform(get("/api/v1/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].name").value("echoTool"))
                .andExpect(jsonPath("$.data.list[0].serviceName").value("Tool service"))
                .andExpect(jsonPath("$.data.list[0].originPath").value("/items/{id}/echo"))
                .andExpect(jsonPath("$.data.list[0].paramCount").value(5));
        mockMvc.perform(get("/api/v1/tools").param("name", "ECHO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/v1/tools").param("serviceId", serviceId).param("path", "items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/v1/tools").param("httpMethod", "GET"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/v1/tools").param("enabled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/v1/tools").param("httpMethod", "TRACE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("httpMethod"));
    }

    @Test
    void updatePreservesMaskedValuesClearsToNullAndRejectsStaleVersion() throws Exception {
        String serviceId = createService("Update service");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of(param("X-Key", "apiKey", "string", "secret", true, null)));
        request.put("queryParams", List.of(param("q", "query", "string", "old", false, null)));
        request.put("requestBody", Map.of(
                "type", "json",
                "params", List.of(param("message", "message", "string", "old", false, null))));
        Map<String, Object> body = toolBody("updateTool", serviceId, "/echo");
        body.put("description", "before");
        body.put("request", request);
        JsonNode created = postJson("/api/v1/tools", body);
        String toolId = created.get("data").get("id").asString();

        Map<String, Object> newRequest = new LinkedHashMap<>();
        newRequest.put("headers", List.of(param("X-Key", "apiKey", "string", "***", true, null)));
        newRequest.put("queryParams", List.of(param("q", "query", "string", "new", false, null)));
        newRequest.put("requestBody", Map.of(
                "type", "json",
                "params", List.of(param("message", "message", "string", null, true, "动态消息"))));
        Map<String, Object> update = toolBody("updateTool", serviceId, "/echo");
        update.put("description", "after");
        update.put("version", 0);
        update.put("request", newRequest);
        JsonNode updated = putJson("/api/v1/tools/{id}", toolId, update, 200);
        assertThat(updated.get("data").get("version").asInt()).isEqualTo(1);
        assertThat(updated.get("data").get("description").asString()).isEqualTo("after");
        assertThat(updated.get("data").get("request").get("headers").get(0).get("value").asString())
                .isEqualTo("***");
        assertThat(updated.get("data").get("request").get("queryParams").get(0).get("value").asString())
                .isEqualTo("new");
        assertThat(updated.get("data").get("request").get("requestBody").get("params").get(0)
                .get("value").isNull()).isTrue();
        String stored = jdbc().queryForObject(
                "SELECT request_json FROM mcp_tool WHERE id = ?", String.class, Long.parseLong(toolId));
        assertThat(stored).contains("secret").doesNotContain("***");
        assertThat(stored).contains("\"value\": null");

        Map<String, Object> stale = toolBody("updateTool", serviceId, "/echo");
        stale.put("version", 0);
        mockMvc.perform(put("/api/v1/tools/{id}", toolId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(stale)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.data.current.version").value(1))
                .andExpect(jsonPath("$.data.current.id").value(toolId));

        Map<String, Object> unresolved = toolBody("updateTool", serviceId, "/echo");
        unresolved.put("version", 1);
        unresolved.put("request", Map.of(
                "headers", List.of(param("X-Key", "noSuchParam", "string", "***", true, null)),
                "requestBody", Map.of("type", "none", "params", List.of())));
        mockMvc.perform(put("/api/v1/tools/{id}", toolId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(unresolved)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("request.headers[0].value"));

        mockMvc.perform(delete("/api/v1/tools/{id}", toolId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.data.current.version").value(1));
        mockMvc.perform(delete("/api/v1/tools/{id}", toolId).param("version", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(get("/api/v1/tools/{id}", toolId))
                .andExpect(status().isNotFound());
        JsonNode rebuilt = postJson("/api/v1/tools", toolBody("updateTool", serviceId, "/echo"));
        assertThat(rebuilt.get("data").get("id").asString()).isNotEqualTo(toolId);
    }

    @Test
    void validationCoversParamRulesAndServiceAuthCollision() throws Exception {
        String serviceId = createServiceWithDynamicAuth("Collision service", "token");
        Map<String, Object> invalidRequest = new LinkedHashMap<>();
        invalidRequest.put("headers", List.of(
                param("X-One", "token", "string", null, true, "服务鉴权动态同名"),
                param("X-Two", "duplicate", "string", "v", true, null),
                param("X-Three", "duplicate", "string", "v", true, null),
                param("X-Four", "fixedRequired", "string", "v", true, null)));
        invalidRequest.put("queryParams", List.of(
                param("q", "q", "number", "1", false, null)));
        invalidRequest.put("requestBody", Map.of(
                "type", "json",
                "params", List.of(
                        param("blob", "blob", "BLOB_BASE64", null, true, "blob"),
                        param("dyn", "dyn", "string", null, true, null))));
        invalidRequest.get("headers");
        List<Map<String, Object>> headers = new ArrayList<>();
        headers.add(param("X-One", "token", "string", null, true, "服务鉴权动态同名"));
        headers.add(param("X-Two", "duplicate", "string", "v", true, null));
        headers.add(param("X-Three", "duplicate", "string", "v", true, null));
        headers.add(param("X-Four", "fixedRequired", "string", "v", true, null));
        headers.get(3).put("required", true);
        headers.add(param("X-Five", "nonempty", "number", null, true, "数字"));
        headers.get(4).put("nonEmpty", true);
        invalidRequest.put("headers", headers);

        Map<String, Object> body = toolBody("bad-tool", serviceId, "/echo");
        body.put("name", "bad name");
        body.put("httpMethod", "TRACE");
        body.put("mcpPath", "/other/{otherId}");
        body.put("request", invalidRequest);
        body.put("version", 3);
        MvcResult result = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andReturn();
        JsonNode errors = JSON.readTree(result.getResponse().getContentAsString()).get("data").get("errors");
        List<String> fields = new ArrayList<>();
        for (JsonNode error : errors) {
            fields.add(error.get("field").asString());
        }
        assertThat(fields).contains(
                "name", "httpMethod", "version", "mcpPath", "request.headers[0].mcpName",
                "request.headers[2].mcpName",
                "request.headers[3].required", "request.headers[4].nonEmpty",
                "request.requestBody.params[0].type",
                "request.requestBody.params[1].description");

        Map<String, Object> noDesc = toolBody("no-desc", serviceId, "/echo");
        noDesc.put("request", Map.of(
                "headers", List.of(param("X-Token", "token", "string", null, true, null)),
                "requestBody", Map.of("type", "none", "params", List.of())));
        mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(noDesc)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("request.headers[0].description"));

        JsonNode valid = postJson("/api/v1/tools", toolBody("valid-tool", serviceId, "/echo"));
        assertThat(valid.get("data").get("name").asString()).isEqualTo("valid-tool");
        mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(toolBody("valid-tool", serviceId, "/echo"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002))
                .andExpect(jsonPath("$.message").value("工具名已存在"));
    }

    @Test
    void patchStatusIsIdempotentAndBatchDeleteIsPartial() throws Exception {
        String serviceId = createService("Status service");
        JsonNode first = postJson("/api/v1/tools", toolBody("status-tool", serviceId, "/status"));
        JsonNode second = postJson("/api/v1/tools", toolBody("batch-tool", serviceId, "/batch"));
        String firstId = first.get("data").get("id").asString();
        String secondId = second.get("data").get("id").asString();

        mockMvc.perform(patch("/api/v1/tools/{id}/status", firstId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.version").value(1));
        mockMvc.perform(patch("/api/v1/tools/{id}/status", firstId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1));
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOL_STATUS'", Integer.class))
                .isEqualTo(1);

        Map<String, Object> deleteBody = new LinkedHashMap<>();
        deleteBody.put("items", List.of(
                Map.of("id", secondId, "version", 0),
                Map.of("id", firstId, "version", 9),
                Map.of("id", MISSING_ID, "version", 0)));
        JsonNode batch = postJson("/api/v1/tools/batch/delete", deleteBody);
        assertThat(batch.get("code").asInt()).isEqualTo(20001);
        assertThat(batch.get("data").get("successIds").get(0).asString()).isEqualTo(secondId);
        assertThat(batch.get("data").get("failed")).hasSize(2);
        JsonNode stale = null;
        JsonNode missing = null;
        for (JsonNode failure : batch.get("data").get("failed")) {
            if (failure.get("id").asString().equals(firstId)) {
                stale = failure;
            }
            if (failure.get("id").asString().equals(MISSING_ID)) {
                missing = failure;
            }
        }
        assertThat(stale.get("code").asInt()).isEqualTo(40901);
        assertThat(stale.get("currentVersion").asInt()).isEqualTo(1);
        assertThat(missing.get("code").asInt()).isEqualTo(40401);
        assertThat(missing.has("currentVersion")).isFalse();
        assertThat(jdbc().queryForObject(
                "SELECT CASE WHEN deleted_seq = id THEN 1 ELSE 0 END FROM mcp_tool WHERE id = ?",
                Integer.class, Long.parseLong(secondId))).isEqualTo(1);
        String detail = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'TOOL_BATCH_DELETE'",
                String.class);
        assertThat(detail).contains("\"requested\": 3", "\"successCount\": 1", "\"failedCount\": 2");
        mockMvc.perform(post("/api/v1/tools/batch/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        assertThat(jdbc().queryForObject(
                "SELECT version FROM mcp_tool WHERE id = ?", Integer.class, Long.parseLong(firstId)))
                .isEqualTo(1);
    }

    @Test
    void formDataBlobDefaultsAndDynamicNameCollisionsAreValidated() throws Exception {
        String serviceId = createService("Blob service");
        Map<String, Object> body = toolBody("uploadTool", serviceId, "/upload/{id}");
        Map<String, Object> blob = param("file", "file", "BLOB_BASE64", null, true, "文件");
        Map<String, Object> note = param("note", "note", "string", "x", false, null);
        body.put("request", Map.of(
                "requestBody", Map.of("type", "formData", "params", List.of(blob, note))));
        JsonNode created = postJson("/api/v1/tools", body);
        JsonNode blobView = created.get("data").get("request").get("requestBody").get("params").get(0);
        assertThat(blobView.get("type").asString()).isEqualTo("BLOB_BASE64");
        assertThat(blobView.get("blobConfig").get("submitAs").asString()).isEqualTo("multipart");
        assertThat(blobView.get("blobConfig").get("fieldName").asString()).isEqualTo("file");
        assertThat(blobView.get("blobConfig").get("fileName").asString()).isEqualTo("upload.bin");
        assertThat(blobView.get("blobConfig").get("contentType").asString())
                .isEqualTo("application/octet-stream");
        assertThat(created.get("data").get("paramCount").asInt()).isEqualTo(3);

        Map<String, Object> first = param("file1", "file1", "BLOB_BASE64", null, true, "文件1");
        first.put("blobConfig", Map.of("submitAs", "octet-stream"));
        Map<String, Object> second = param("file2", "file2", "BLOB_BASE64", null, true, "文件2");
        second.put("blobConfig", Map.of("submitAs", "octet-stream"));
        Map<String, Object> octet = toolBody("octetTool", serviceId, "/upload");
        octet.put("request", Map.of(
                "requestBody", Map.of("type", "formData", "params", List.of(first, second))));
        mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(octet)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field")
                        .value("request.requestBody.params[0].blobConfig.submitAs"));

        Map<String, Object> pathCollision = toolBody("pathCollisionTool", serviceId, "/x/{id}");
        pathCollision.put("request", Map.of(
                "queryParams", List.of(param("id", "id", "string", null, true, "路径同名")),
                "requestBody", Map.of("type", "none", "params", List.of())));
        mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(pathCollision)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("request.queryParams[0].mcpName"));

        Map<String, Object> badBody = toolBody("badBodyTool", serviceId, "/x");
        badBody.put("request", Map.of("requestBody", Map.of("type", "xml", "params", List.of())));
        mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(badBody)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("request.requestBody.type"));

        Map<String, Object> objectInQuery = toolBody("objectQueryTool", serviceId, "/x");
        objectInQuery.put("request", Map.of(
                "queryParams", List.of(param("obj", "obj", "object", null, true, "对象")),
                "requestBody", Map.of("type", "none", "params", List.of())));
        mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(objectInQuery)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("request.queryParams[0].type"));
    }

    private static Map<String, Object> toolBody(String name, String serviceId, String originPath) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("httpMethod", "POST");
        body.put("serviceId", serviceId);
        body.put("originPath", originPath);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        body.put("request", request);
        body.put("response", Map.of("success", Map.of("type", "json")));
        return body;
    }

    private static Map<String, Object> param(
            String originName, String mcpName, String type, String value,
            boolean sensitive, String description) {
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("originName", originName);
        param.put("mcpName", mcpName);
        param.put("type", type);
        param.put("value", value);
        param.put("sensitive", sensitive);
        if (description != null) {
            param.put("description", description);
        }
        return param;
    }

    private String createService(String name) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "tool");
        body.put("urlPrefix", "http://example.test");
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private String createServiceWithDynamicAuth(String name, String mcpName) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "coll");
        body.put("urlPrefix", "http://example.test");
        Map<String, Object> auth = new LinkedHashMap<>();
        auth.put("location", "HEADER");
        auth.put("originName", "X-Service-Auth");
        auth.put("mcpName", mcpName);
        auth.put("description", "服务动态鉴权");
        auth.put("value", null);
        auth.put("sensitive", true);
        auth.put("relation", "AND");
        body.put("authParams", List.of(auth));
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private JsonNode postJson(String path, Object body) throws Exception {
        MvcResult result = mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode putJson(String path, String id, Object body, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(put(path, id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }
}
