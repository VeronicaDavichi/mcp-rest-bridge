package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ImportRoundTripIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    @BeforeEach
    void cleanTables() {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_import_session");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_operation_log");
    }

    @Test
    void exportedOpenApiCanBeUploadedAndCommittedIntoAnotherService() throws Exception {
        String source = createService("Round source");
        createTool(roundGetBody(source));
        createTool(roundPostBody(source));
        createTool(roundFixedBody(source));

        MvcResult export = mockMvc.perform(post("/api/v1/tools/batch/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn();
        byte[] exported = export.getResponse().getContentAsByteArray();
        String exportText = new String(exported, StandardCharsets.UTF_8);
        assertThat(exportText).doesNotContain("secret-roundtrip");
        assertThat(exportText).contains("\"x-mcp-kind\"", "\"x-mcp-tool\"");

        Map<String, String> beforeIds = toolIds(source);
        Map<String, JsonNode> beforeDetails = new LinkedHashMap<>();
        for (String name : List.of("roundGet", "roundPost", "roundFixed")) {
            beforeDetails.put(name, toolDetail(beforeIds.get(name)));
        }
        MockMultipartFile file = new MockMultipartFile(
                "file", "mcp-tools.json", "application/json", exported);
        MvcResult uploaded = mockMvc.perform(multipart("/api/v1/services/{id}/imports", source).file(file))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode upload = JSON.readTree(uploaded.getResponse().getContentAsString()).get("data");
        assertThat(upload.get("itemTotal").asInt()).isEqualTo(3);
        assertThat(upload.get("warningCount").asInt()).isZero();
        JsonNode candidates = upload.get("candidates");
        for (JsonNode candidate : candidates) {
            assertThat(candidate.get("conflict").isNull()).isFalse();
            assertThat(candidate.get("duplicatePathMethod").asBoolean()).isTrue();
            assertThat(candidate.get("mcpType").asString()).isEqualTo("TOOL");
            String name = candidate.get("name").asString();
            if ("roundPost".equals(name)) {
                assertThat(candidate.get("hasRequestBody").asBoolean()).isTrue();
            }
            if ("roundGet".equals(name)) {
                assertThat(candidate.get("originPath").asString()).isEqualTo("/rt/{id}");
                assertThat(candidate.get("mcpPath").asString()).isEqualTo("/rt/{id}");
            }
        }
        MvcResult committed = mockMvc.perform(post("/api/v1/services/{sid}/imports/{iid}/commit", source,
                        upload.get("importId").asString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode result = JSON.readTree(committed.getResponse().getContentAsString()).get("data");
        assertThat(result.get("total").asInt()).isEqualTo(3);
        assertThat(result.get("imported").asInt()).isEqualTo(3);
        assertThat(result.get("overwritten").asInt()).isEqualTo(3);
        assertThat(result.get("failed").asInt()).isZero();

        Map<String, String> afterIds = toolIds(source);
        for (String name : List.of("roundGet", "roundPost")) {
            JsonNode before = beforeDetails.get(name);
            JsonNode after = toolDetail(afterIds.get(name));
            assertThat(after.get("name").asString()).isEqualTo(name);
            assertThat(after.get("httpMethod").asString()).isEqualTo(before.get("httpMethod").asString());
            assertThat(after.get("originPath").asString()).isEqualTo(before.get("originPath").asString());
            assertThat(after.get("mcpPath").asString()).isEqualTo(before.get("mcpPath").asString());
            assertThat(after.get("paramCount").asInt()).isEqualTo(before.get("paramCount").asInt());
            assertThat(after.get("request")).isEqualTo(before.get("request"));
            assertThat(after.get("response")).isEqualTo(before.get("response"));
        }
        JsonNode fixed = toolDetail(afterIds.get("roundFixed"));
        JsonNode fixedHeader = fixed.get("request").get("headers").get(0);
        assertThat(fixedHeader.get("mcpName").asString()).isEqualTo("apiKey");
        assertThat(fixedHeader.get("value").isNull()).isTrue();
        assertThat(fixedHeader.get("sensitive").asBoolean()).isTrue();
        assertThat(fixedHeader.get("description").asString()).isEqualTo("导入时已脱敏的固定值参数");
        assertThat(afterIds).containsEntry("roundGet", beforeIds.get("roundGet"))
                .containsEntry("roundPost", beforeIds.get("roundPost"))
                .containsEntry("roundFixed", beforeIds.get("roundFixed"));
    }

    private Map<String, String> toolIds(String serviceId) throws Exception {
        JsonNode list = JSON.readTree(mockMvc.perform(get("/api/v1/tools").param("serviceId", serviceId))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString())
                .get("data").get("list");
        Map<String, String> ids = new LinkedHashMap<>();
        for (JsonNode tool : list) {
            ids.put(tool.get("name").asString(), tool.get("id").asString());
        }
        return ids;
    }

    private JsonNode toolDetail(String id) throws Exception {
        return JSON.readTree(mockMvc.perform(get("/api/v1/tools/{id}", id))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString())
                .get("data");
    }

    private Map<String, Object> roundGetBody(String serviceId) {
        Map<String, Object> body = toolBody("roundGet", serviceId, "GET", "/rt/{id}");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of(param("X-Dyn", "dynHeader", "string", null, true, "header")));
        request.put("cookies", List.of(param("sid", "sid", "string", null, true, "cookie")));
        request.put("queryParams", List.of(param("q", "q", "string", null, true, "query")));
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        body.put("request", request);
        body.put("response", Map.of("success", Map.of("type", "json", "example", "{\"ok\":true}")));
        return body;
    }

    private Map<String, Object> roundPostBody(String serviceId) {
        Map<String, Object> body = toolBody("roundPost", serviceId, "POST", "/rt/post");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of(
                "type", "json",
                "params", List.of(
                        param("message", "message", "string", null, true, "message"),
                        param("count", "count", "number", null, true, "count"),
                        param("flag", "flag", "boolean", null, true, "flag")),
                "example", "{\"message\":\"hi\"}"));
        body.put("request", request);
        body.put("response", Map.of("success", Map.of("type", "json", "example", "{\"id\":1}")));
        return body;
    }

    private Map<String, Object> roundFixedBody(String serviceId) {
        Map<String, Object> body = toolBody("roundFixed", serviceId, "POST", "/fixed");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of(
                param("X-Key", "apiKey", "string", "secret-roundtrip", true, null)));
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        body.put("request", request);
        body.put("response", Map.of("success", Map.of("type", "json")));
        return body;
    }

    private static Map<String, Object> toolBody(
            String name, String serviceId, String method, String path) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("httpMethod", method);
        body.put("serviceId", serviceId);
        body.put("originPath", path);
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
        param.put("description", description);
        return param;
    }

    private String createTool(Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private String createService(String name) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "rt");
        body.put("urlPrefix", "http://example.test");
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }
}
