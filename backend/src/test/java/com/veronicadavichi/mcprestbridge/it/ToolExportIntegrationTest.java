package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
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

class ToolExportIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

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
    void exportsOpenApiWithSyntheticConflictPathAndNoSecretValues() throws Exception {
        String serviceId = createService("Export service");
        String toolA = createTool(exportBody(
                "tool-a", serviceId, "GET", "/echo",
                Map.of("headers", List.of(param("X-Key", "apiKey", "string", "secret-a", true, null))),
                Map.of("success", Map.of("type", "json", "example", "{\"ok\":true}"))));
        String toolB = createTool(exportBody(
                "tool-b", serviceId, "GET", "/echo", Map.of(), Map.of("success", Map.of("type", "json"))));
        String toolC = createTool(exportBody(
                "tool-c", serviceId, "POST", "/other/{id}",
                Map.of("requestBody", Map.of(
                        "type", "json",
                        "params", List.of(param("message", "message", "string", null, true, "消息")))),
                Map.of("success", Map.of("type", "json"))));

        MvcResult result = mockMvc.perform(post("/api/v1/tools/batch/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn();
        String contentType = result.getResponse().getContentType();
        String disposition = result.getResponse().getHeader("Content-Disposition");
        assertThat(contentType).startsWith("application/json");
        assertThat(disposition).matches("attachment; filename=\"mcp-tools-\\d{14}\\.json\"");
        String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain("secret-a");
        JsonNode document = JSON.readTree(raw);
        assertThat(document.get("openapi").asString()).isEqualTo("3.1.0");
        assertThat(document.get("info").get("title").asString())
                .isEqualTo("mcp-rest-bridge exported tools");
        assertThat(document.get("info").get("version").asString()).isEqualTo("1.0.0");
        JsonNode paths = document.get("paths");
        assertThat(paths.size()).isEqualTo(3);
        assertThat(paths.has("/echo")).isTrue();
        assertThat(paths.has("/echo/__mcp_tool__/tool-b")).isTrue();
        assertThat(paths.has("/other/{id}")).isTrue();

        JsonNode first = paths.get("/echo").get("get");
        assertThat(first.get("operationId").asString()).isEqualTo("tool-a");
        assertThat(first.get("x-mcp-kind").asString()).isEqualTo("tool");
        assertThat(first.get("x-mcp-tool").get("name").asString()).isEqualTo("tool-a");
        assertThat(first.get("x-mcp-tool").get("serviceId").asString()).isEqualTo(serviceId);
        assertThat(first.get("x-mcp-tool").get("serviceName").asString()).isEqualTo("Export service");
        assertThat(first.get("x-mcp-tool").get("mcpPath").asString()).isEqualTo("/echo");
        assertThat(first.get("x-mcp-tool").get("request").get("headers").get(0).get("value").asString())
                .isEqualTo("***");
        assertThat(first.get("parameters").get(0).get("name").asString()).isEqualTo("X-Key");
        assertThat(first.get("responses").has("200")).isTrue();

        JsonNode second = paths.get("/echo/__mcp_tool__/tool-b").get("get");
        assertThat(second.get("operationId").asString()).isEqualTo("tool-b");
        assertThat(second.get("x-mcp-tool").get("mcpPath").asString()).isEqualTo("/echo");

        JsonNode third = paths.get("/other/{id}").get("post");
        assertThat(third.get("parameters").get(0).get("in").asString()).isEqualTo("path");
        assertThat(third.get("parameters").get(0).get("name").asString()).isEqualTo("id");
        assertThat(third.get("parameters").get(0).get("required").asBoolean()).isTrue();
        assertThat(third.get("requestBody").get("content").has("application/json")).isTrue();
        assertThat(third.get("requestBody").get("content").get("application/json")
                .get("schema").get("properties").has("message")).isTrue();
        assertThat(third.get("x-mcp-tool").get("request").get("pathParams").get(0)
                .get("mcpName").asString()).isEqualTo("id");

        // ids selects in request order and ignores irrelevant filters.
        MvcResult byIds = mockMvc.perform(post("/api/v1/tools/batch/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "ids", List.of(toolC, toolA),
                                "filters", Map.of("httpMethod", "DELETE")))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode idsPaths = JSON.readTree(byIds.getResponse().getContentAsString()).get("paths");
        assertThat(idsPaths.size()).isEqualTo(2);
        assertThat(idsPaths.has("/other/{id}")).isTrue();
        assertThat(idsPaths.has("/echo")).isTrue();
        assertThat(idsPaths.has("/echo/__mcp_tool__/tool-b")).isFalse();
        assertThat(toolB).isNotBlank();

        MvcResult filtered = mockMvc.perform(post("/api/v1/tools/batch/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filters\":{\"httpMethod\":\"GET\"}}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(filtered.getResponse().getContentAsString()).get("paths").size())
                .isEqualTo(2);

        mockMvc.perform(post("/api/v1/tools/batch/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filters\":{\"httpMethod\":\"DELETE\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(post("/api/v1/tools/batch/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"format\":\"yaml\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(post("/api/v1/tools/batch/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[\"999999999999999\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(post("/api/v1/tools/batch/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[\"not-an-id\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("ids"));

        assertThat(jdbc().queryForObject(
                "SELECT name FROM mcp_tool WHERE id = ?", String.class, Long.parseLong(toolA)))
                .isEqualTo("tool-a");
    }

    private Map<String, Object> exportBody(
            String name, String serviceId, String method, String path,
            Map<String, Object> requestExtra, Map<String, Object> response) {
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
        request.putAll(requestExtra);
        body.put("request", request);
        body.put("response", response);
        return body;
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
        body.put("shortName", "expo");
        body.put("urlPrefix", "http://example.test");
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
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
}
