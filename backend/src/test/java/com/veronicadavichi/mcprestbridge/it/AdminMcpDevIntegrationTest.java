package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 011 T-AD5: admin-MCP protocol skeleton in dev mode (fixed ROOT principal):
 * discover/tools list/schema.describe, 405 for other verbs, modern envelope
 * validation, JSON-RPC vs isError split and per-call agent audit.
 */
class AdminMcpDevIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT = "application/json, text/event-stream";
    private static final String VERSION = "2026-07-28";
    private static final List<String> TOOL_NAMES = List.of(
            "service.list", "service.get", "service.upsert", "service.delete",
            "tool.list", "tool.upsert", "tool.batchUpsert", "tool.delete",
            "tool.test", "schema.describe");

    @BeforeEach
    void cleanAudit() {
        jdbc().update("DELETE FROM mcp_agent_audit");
    }

    @Test
    void devPrincipalServesDiscoverToolsListSchemaDescribeAnd405() throws Exception {
        MvcResult discover = call(rpcRequest("server/discover", null, VERSION, null),
                "server/discover", null, ACCEPT, VERSION);
        assertThat(discover.getResponse().getStatus()).isEqualTo(200);
        JsonNode result = body(discover).get("result");
        assertThat(result.get("supportedVersions").size()).isEqualTo(1);
        assertThat(result.get("supportedVersions").get(0).asString()).isEqualTo(VERSION);
        assertThat(result.get("capabilities").size()).isEqualTo(1);
        assertThat(result.get("capabilities").has("tools")).isTrue();
        assertThat(result.get("capabilities").get("tools").isEmpty()).isTrue();
        assertThat(result.get("capabilities").has("logging")).isFalse();
        assertThat(result.get("instructions").asString()).contains("Admin MCP");
        assertThat(result.get("ttlMs").asLong()).isEqualTo(60000);
        assertThat(result.get("cacheScope").asString()).isEqualTo("private");
        assertThat(result.get("resultType").asString()).isEqualTo("complete");
        assertThat(result.has("serverInfo")).isFalse();
        assertThat(result.has("protocolVersions")).isFalse();

        MvcResult list = call(rpcRequest("tools/list", null, VERSION, null), "tools/list", null, ACCEPT, VERSION);
        assertThat(list.getResponse().getStatus()).isEqualTo(200);
        JsonNode listResult = body(list).get("result");
        assertThat(listResult.get("ttlMs").asLong()).isEqualTo(60000);
        assertThat(listResult.get("cacheScope").asString()).isEqualTo("private");
        assertThat(listResult.get("resultType").asString()).isEqualTo("complete");
        JsonNode tools = listResult.get("tools");
        assertThat(tools.size()).isEqualTo(10);
        for (int i = 0; i < tools.size(); i++) {
            assertThat(tools.get(i).get("name").asString()).isEqualTo(TOOL_NAMES.get(i));
            assertThat(tools.get(i).get("description").asString()).isNotBlank();
            assertThat(tools.get(i).get("inputSchema").get("type").asString()).isEqualTo("object");
        }

        MvcResult schema = call(rpcRequest("tools/call",
                        Map.of("name", "schema.describe", "arguments", Map.of()), VERSION, null),
                "tools/call", "schema.describe", ACCEPT, VERSION);
        assertThat(schema.getResponse().getStatus()).isEqualTo(200);
        JsonNode schemaResult = body(schema).get("result");
        assertThat(schemaResult.get("isError").asBoolean()).isFalse();
        assertThat(schemaResult.get("resultType").asString()).isEqualTo("complete");
        JsonNode data = JSON.readTree(schemaResult.get("content").get(0).get("text").asString());
        assertThat(data.get("tools").size()).isEqualTo(10);
        assertThat(data.get("tools").get(0).get("name").asString()).isEqualTo("service.list");
        assertThat(data.get("notes").get("drafts").asString()).contains("enabled");
        assertThat(data.get("notes").get("credentials").asString()).contains("40003");

        // Every authenticated call (discover/tools list/schema.describe) is audited.
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_agent_audit", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE token_id = 0 AND result = 'OK'"
                        + " AND action = 'READ' AND LENGTH(request_digest) = 64", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc().queryForList("SELECT tool_name FROM mcp_agent_audit ORDER BY created_at, id",
                String.class)).containsExactly("server/discover", "tools/list", "schema.describe");

        // Admin MCP is POST-only.
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.DELETE, HttpMethod.OPTIONS)) {
            MvcResult other = mockMvc.perform(request(method, "/admin/mcp")).andReturn();
            assertThat(other.getResponse().getStatus()).as(method.name()).isEqualTo(405);
            assertThat(other.getResponse().getHeader("Allow")).contains("POST");
        }
    }

    @Test
    void envelopeErrorsUnknownMethodsUnknownToolAndAuditMatrix() throws Exception {
        // Missing _meta / missing clientCapabilities -> -32602.
        MvcResult noMeta = call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}",
                "tools/list", null, ACCEPT, VERSION);
        assertRpcError(noMeta, 400, -32602);
        MvcResult noCaps = call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":"
                        + "{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\"}}}",
                "tools/list", null, ACCEPT, VERSION);
        assertRpcError(noCaps, 400, -32602);

        // Header mismatches -> -32020.
        MvcResult noVersion = call(rpcRequest("tools/list", null, VERSION, null),
                "tools/list", null, ACCEPT, null);
        assertRpcError(noVersion, 400, -32020);
        MvcResult versionMismatch = call(rpcRequest("tools/list", null, VERSION, null),
                "tools/list", null, ACCEPT, "2025-11-25");
        assertRpcError(versionMismatch, 400, -32020);
        MvcResult methodMismatch = call(rpcRequest("tools/list", null, VERSION, null),
                "tools/call", null, ACCEPT, VERSION);
        assertRpcError(methodMismatch, 400, -32020);
        MvcResult noName = call(rpcRequest("tools/call", Map.of("name", "header.check", "arguments", Map.of()), VERSION, null),
                "tools/call", null, ACCEPT, VERSION);
        assertRpcError(noName, 400, -32020);

        // Unsupported version -> -32022 with data.supported.
        MvcResult unsupported = call(rpcRequest("tools/list", null, "2025-11-25", null),
                "tools/list", null, ACCEPT, "2025-11-25");
        assertRpcError(unsupported, 400, -32022);
        assertThat(body(unsupported).get("error").get("data").get("supported").get(0).asString())
                .isEqualTo(VERSION);

        // Only the 2026-07-28 method set exists: initialize/ping/resources are method errors.
        for (String method : List.of("initialize", "ping", "resources/list", "prompts/list")) {
            MvcResult missing = call(rpcRequest(method, null, VERSION, null), method, null, ACCEPT, VERSION);
            assertThat(missing.getResponse().getStatus()).as(method).isEqualTo(404);
            assertRpcError(missing, 404, -32601);
        }

        // Unknown tool and non-object arguments are protocol errors (-32602).
        MvcResult unknownTool = call(rpcRequest("tools/call",
                        Map.of("name", "no.such", "arguments", Map.of("secret", "super-secret-value")), VERSION, null),
                "tools/call", "no.such", ACCEPT, VERSION);
        assertRpcError(unknownTool, 400, -32602);
        assertThat(body(unknownTool).get("error").get("message").asString()).contains("Unknown tool");
        MvcResult nonObjectArgs = call(rpcRequest("tools/call",
                        Map.of("name", "schema.describe", "arguments", "not-an-object"), VERSION, null),
                "tools/call", "schema.describe", ACCEPT, VERSION);
        assertRpcError(nonObjectArgs, 400, -32602);

        // Wrong Accept, batch, invalid JSON.
        MvcResult wrongAccept = call(rpcRequest("tools/list", null, VERSION, null),
                "tools/list", null, "application/json", VERSION);
        assertRpcError(wrongAccept, 400, -32600);
        MvcResult batch = call("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}]",
                "tools/list", null, ACCEPT, VERSION);
        assertRpcError(batch, 400, -32600);
        MvcResult invalidJson = call("{not json", "tools/list", null, ACCEPT, VERSION);
        assertRpcError(invalidJson, 400, -32700);

        // A successful call carries clientInfo into the audit row.
        MvcResult valid = call(rpcRequest("tools/call",
                        Map.of("name", "schema.describe", "arguments", Map.of()), VERSION,
                        Map.of("name", "dev-agent", "version", "0.2")),
                "tools/call", "schema.describe", ACCEPT, VERSION);
        assertThat(valid.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(valid).get("result").get("isError").asBoolean()).isFalse();
        assertThat(jdbc().queryForObject(
                "SELECT client_info FROM mcp_agent_audit WHERE tool_name = 'schema.describe'"
                        + " AND result = 'OK'", String.class)).isEqualTo("dev-agent/0.2");

        // Failed calls are audited too; unknown tool audits under the requested name
        // without storing argument plaintext (digest only).
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'no.such' AND result = 'REJECTED'"
                        + " AND error_code IS NULL AND LENGTH(request_digest) = 64", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'initialize' AND result = 'REJECTED'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE request_digest LIKE '%super-secret%'"
                        + " OR client_info LIKE '%super-secret%' OR tool_name LIKE '%super-secret%'",
                Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE result = 'REJECTED'", Integer.class))
                .isGreaterThanOrEqualTo(13);
    }

    private static void assertRpcError(MvcResult result, int status, int code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as("HTTP status, body=%s", result.getResponse().getContentAsString())
                .isEqualTo(status);
        assertThat(body(result).get("error").get("code").asInt())
                .as("JSON-RPC code, body=%s", result.getResponse().getContentAsString())
                .isEqualTo(code);
    }

    private static String rpcRequest(String method, Map<String, Object> params, String metaVersion, Map<String, Object> clientInfo) {
        LinkedHashMap<String, Object> p = new LinkedHashMap<>();
        if (params != null) {
            p.putAll(params);
        }
        LinkedHashMap<String, Object> meta = new LinkedHashMap<>();
        meta.put("io.modelcontextprotocol/protocolVersion", metaVersion);
        meta.put("io.modelcontextprotocol/clientCapabilities", Map.of());
        if (clientInfo != null) {
            meta.put("io.modelcontextprotocol/clientInfo", clientInfo);
        }
        p.put("_meta", meta);
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", method);
        body.put("params", p);
        return JSON.writeValueAsString(body);
    }

    private MvcResult call(
            String body, String methodHeader, String nameHeader, String accept, String versionHeader)
            throws Exception {
        var builder = request(HttpMethod.POST, "/admin/mcp")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Accept", accept)
                .header("Mcp-Method", methodHeader)
                .content(body);
        if (versionHeader != null) {
            builder.header("MCP-Protocol-Version", versionHeader);
        }
        if (nameHeader != null) {
            builder.header("Mcp-Name", nameHeader);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private static JsonNode body(MvcResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (Exception ex) {
            throw new AssertionError("not JSON: " + ex.getMessage(), ex);
        }
    }
}
