package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

class CurlPreviewIntegrationTest extends AbstractIntegrationTest {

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
    void buildsCurlWithPathPlaceholdersMasksAndServiceAuthInjection() throws Exception {
        String serviceId = createService("Curl service");
        int auditsBefore = jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log", Integer.class);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of(
                param("X-Trace", "trace", "string", "draft-secret", true, null),
                param("X-Dyn", "dynHeader", "string", null, true, "动态头"),
                param("X-Quote", "quote", "string", "a'b", false, null)));
        request.put("queryParams", List.of(
                param("q", "q", "string", "hello", false, null),
                param("qd", "queryDyn", "string", null, true, "动态查询")));
        request.put("cookies", List.of(
                param("sid", "sid", "string", "cookie-secret", true, null)));
        request.put("requestBody", Map.of(
                "type", "json",
                "params", List.of(
                        param("message", "message", "string", null, true, "动态消息"),
                        param("fixed", "fixed", "string", "value", false, null))));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("seq", 7);
        body.put("httpMethod", "POST");
        body.put("serviceId", serviceId);
        body.put("path", "/items/{id}/echo");
        body.put("request", request);

        JsonNode data = postJson(body);
        assertThat(data.get("seq").asInt()).isEqualTo(7);
        String curl = data.get("curl").asString();
        assertThat(curl).startsWith("curl -X POST 'http://example.test/api/items/<id>/echo?q=hello&qd=<queryDyn>'");
        assertThat(curl).contains(
                "-H 'X-Trace: ***'",
                "-H 'X-Dyn: <dynHeader>'",
                "-H 'X-Quote: a'\\''b'",
                "-H 'X-Api-Key: ***'",
                "-H 'X-Tenant: <tenantKey>'",
                "-b 'sid=***'",
                "--data-raw '{\"message\":\"<message>\",\"fixed\":\"value\"}'");
        List<String> codes = warningCodes(data);
        assertThat(codes).containsExactly("SENSITIVE_MASKED");
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_operation_log", Integer.class))
                .isEqualTo(auditsBefore);
    }

    @Test
    void warnsForMissingOrUnknownServiceAndSupportsEveryMethod() throws Exception {
        for (String method : List.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS")) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("seq", 11);
            body.put("httpMethod", method);
            body.put("path", "/ping");
            JsonNode data = postJson(body);
            assertThat(data.get("seq").asInt()).isEqualTo(11);
            assertThat(data.get("curl").asString()).isEqualTo("curl -X " + method + " '/ping'");
            assertThat(warningCodes(data)).containsExactly("SERVICE_NOT_SELECTED");
        }

        Map<String, Object> missingService = new LinkedHashMap<>();
        missingService.put("seq", 12);
        missingService.put("httpMethod", "GET");
        missingService.put("serviceId", "999999999999999");
        missingService.put("path", "/ping");
        JsonNode data = postJson(missingService);
        assertThat(data.get("curl").asString()).isEqualTo("curl -X GET '/ping'");
        assertThat(warningCodes(data)).containsExactly("SERVICE_NOT_FOUND");

        mockMvc.perform(post("/api/v1/tools/curl-preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"seq\":1,\"httpMethod\":\"GET\",\"path\":\"ping\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("path"));
        mockMvc.perform(post("/api/v1/tools/curl-preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"httpMethod\":\"GET\",\"path\":\"/ping\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("seq"));
        mockMvc.perform(post("/api/v1/tools/curl-preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"seq\":1,\"httpMethod\":\"TRACE\",\"path\":\"/ping\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("httpMethod"));
    }

    private JsonNode postJson(Object body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/tools/curl-preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data");
    }

    private static List<String> warningCodes(JsonNode data) {
        List<String> codes = new ArrayList<>();
        for (JsonNode warning : data.get("warnings")) {
            codes.add(warning.get("code").asString());
        }
        return codes;
    }

    private String createService(String name) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "curl");
        body.put("urlPrefix", "http://example.test/api");
        List<Map<String, Object>> auth = new ArrayList<>();
        auth.add(authParam("X-Api-Key", "apiKey", "service-secret", true));
        auth.add(authParam("X-Tenant", "tenantKey", null, true));
        body.put("authParams", auth);
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private static Map<String, Object> authParam(
            String originName, String mcpName, String value, boolean sensitive) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("location", "HEADER");
        row.put("originName", originName);
        row.put("mcpName", mcpName);
        row.put("description", "鉴权");
        row.put("value", value);
        row.put("sensitive", sensitive);
        row.put("relation", "AND");
        return row;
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
