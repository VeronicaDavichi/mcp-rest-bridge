package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * 007 RT1/RT2: two real tenants (jwt mode) get separate bundles and caches;
 * tools never leak across tenants and a write in tenant 2 refreshes only the
 * tenant-2 cache entry.
 */
class McpTenantIsolationIntegrationTest extends AbstractJwtIntegrationTest {

    private static final String ACCEPT_BOTH = "application/json, text/event-stream";

    @Test
    void bundlesAreIsolatedPerTenantAndInvalidationIsScoped() throws Exception {
        String root = loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
        String service1 = createService(root, "Tenant One Svc", "t1svc");
        createTool(root, "tenantOneTool", service1, "/one");
        String key1 = createKey(root, "t1-key").get("token").asString();

        MvcResult createdTenant = authPost(root, "/api/v1/tenants", Map.of(
                "code", "othertenant", "name", "Other Tenant",
                "adminUsername", "otherboss", "adminPassword", "OtherPass123"));
        assertThat(createdTenant.getResponse().getStatus())
                .as(createdTenant.getResponse().getContentAsString()).isEqualTo(200);
        long tenant2Id = Long.parseLong(body(createdTenant).get("data").get("id").asString());
        clearMustChange(userId("otherboss"), tenant2Id);
        String boss = loginToken("othertenant", "otherboss", "OtherPass123");

        String service2 = createService(boss, "Tenant Two Svc", "t2svc");
        createTool(boss, "tenantTwoTool", service2, "/two");
        String key2 = createKey(boss, "t2-key").get("token").asString();

        // Each key only sees its own tenant's tools, on both legacy and modern forms.
        assertThat(toolNames(legacy(key1, toolsList(1)))).containsExactly("tenantOneTool");
        assertThat(toolNames(legacy(key2, toolsList(1)))).containsExactly("tenantTwoTool");
        assertThat(toolNames(modernToolsList(key1))).containsExactly("tenantOneTool");
        assertThat(toolNames(modernToolsList(key2))).containsExactly("tenantTwoTool");

        // Direct cross-tenant call is an unknown tool (-32602), not a leaked upstream call.
        JsonNode crossFromOne = body(legacy(key1, toolsCall(5, "tenantTwoTool")));
        assertThat(crossFromOne.get("error").get("code").asInt()).isEqualTo(-32602);
        JsonNode crossFromTwo = body(legacy(key2, toolsCall(6, "tenantOneTool")));
        assertThat(crossFromTwo.get("error").get("code").asInt()).isEqualTo(-32602);

        // A write in tenant 2 invalidates only tenant 2: its next listing refreshes,
        // tenant 1's cached listing stays unchanged.
        createTool(boss, "tenantTwoAlpha", service2, "/two-alpha");
        assertThat(toolNames(legacy(key2, toolsList(2)))).containsExactly("tenantTwoAlpha", "tenantTwoTool");
        assertThat(toolNames(legacy(key1, toolsList(2)))).containsExactly("tenantOneTool");
        assertThat(toolNames(modernToolsList(key1))).containsExactly("tenantOneTool");
        assertThat(toolNames(modernToolsList(key2))).containsExactly("tenantTwoAlpha", "tenantTwoTool");
    }

    // ---- helpers -----------------------------------------------------------

    private static String toolsList(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/list\"}";
    }

    private static String toolsCall(int id, String name) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + name + "\",\"arguments\":{}}}";
    }

    private MvcResult legacy(String apiKey, String body) throws Exception {
        return mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Accept", ACCEPT_BOTH)
                        .header("Authorization", "Bearer " + apiKey)
                        .content(body))
                .andReturn();
    }

    private MvcResult modernToolsList(String apiKey) throws Exception {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("io.modelcontextprotocol/protocolVersion", "2026-07-28");
        meta.put("io.modelcontextprotocol/clientCapabilities", Map.of());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("_meta", meta);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", "tools/list");
        body.put("params", params);
        return mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Accept", ACCEPT_BOTH)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("MCP-Protocol-Version", "2026-07-28")
                        .header("Mcp-Method", "tools/list")
                        .content(JSON.writeValueAsString(body)))
                .andReturn();
    }

    private static List<String> toolNames(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("\"error\"");
        JsonNode tools = body(result).get("result").get("tools");
        List<String> names = new ArrayList<>();
        tools.forEach(tool -> names.add(tool.get("name").asString()));
        return names;
    }

    private JsonNode createKey(String token, String name) throws Exception {
        MvcResult result = authPost(token, "/api/v1/access/api-keys", Map.of("name", name));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).get("data");
    }

    private MvcResult authPost(String token, String path, Object payload) throws Exception {
        return mockMvc.perform(post(path)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(payload)))
                .andReturn();
    }

    private String createService(String token, String name, String shortName) throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", name);
        service.put("shortName", shortName);
        service.put("urlPrefix", "http://127.0.0.1:9/api");
        service.put("enabled", true);
        MvcResult result = authPost(token, "/api/v1/services", service);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).get("data").get("id").asString();
    }

    private void createTool(String token, String name, String serviceId, String path) throws Exception {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", name);
        tool.put("httpMethod", "POST");
        tool.put("serviceId", serviceId);
        tool.put("originPath", path);
        tool.put("request", Map.of(
                "headers", List.of(), "cookies", List.of(), "queryParams", List.of(),
                "requestBody", Map.of("type", "none", "params", List.of())));
        tool.put("response", Map.of("success", Map.of("type", "json")));
        MvcResult result = authPost(token, "/api/v1/tools", tool);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
    }
}
