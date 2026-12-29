package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 006 protocol tests on the dev-mode context: form-2 legacy Streamable HTTP,
 * form-3 modern 2026-07-28, version negotiation, capabilities and tools/list.
 */
class McpProtocolIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";
    private static final String MODERN_META =
            "{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
                    + "\"io.modelcontextprotocol/clientCapabilities\":{}}";

    @BeforeEach
    void clean() {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_negotiated_version");
        jdbc().update("DELETE FROM mcp_config");
        jdbc().update("DELETE FROM mcp_operation_log");
    }

    @Test
    void form2InitializeNegotiationAndMethodsMatrix() throws Exception {
        // initialize echoes supported client versions, otherwise falls back to 2025-03-26.
        for (String requested : List.of("2025-03-26", "2025-06-18", "2025-11-25")) {
            MvcResult result = legacyInitialize(requested);
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            JsonNode body = body(result);
            assertThat(body.get("result").get("protocolVersion").asString()).isEqualTo(requested);
            assertThat(body.get("result").get("capabilities").has("tools")).isFalse();
            assertThat(body.get("result").get("capabilities").has("logging")).isTrue();
            assertThat(body.get("result").get("serverInfo").get("name").asString())
                    .isEqualTo("mcp-rest-bridge");
            assertThat(body.get("result").get("serverInfo").get("version").asString()).isEqualTo("0.1.0");
            assertThat(body.get("result").get("instructions").asString()).contains("MCP REST Bridge");
            assertThat(body.get("result").has("resultType")).isFalse();
            assertThat(body.get("result").has("ttlMs")).isFalse();
            assertThat(result.getResponse().getHeader("Mcp-Session-Id")).isNull();
            assertThat(result.getResponse().getHeader("MCP-Session-Id")).isNull();
            String effective = "2025-03-26".equals(requested) ? "2025-03-26" : "2025-06-18";
            assertThat(result.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo(effective);
        }
        assertThat(legacyInitialize("2024-11-05").getResponse().getContentAsString())
                .contains("\"protocolVersion\":\"2025-03-26\"");
        assertThat(legacyInitialize("2099-01-01").getResponse().getContentAsString())
                .contains("\"protocolVersion\":\"2025-03-26\"");

        // ping: no protocol header -> 2025-03-26; unknown version header -> 400.
        MvcResult ping = legacy("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}");
        assertThat(ping.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(ping).get("result").isEmpty()).isTrue();
        assertThat(ping.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-03-26");

        MvcResult tools = legacy("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}",
                "MCP-Protocol-Version", "2025-11-25");
        assertThat(tools.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(tools).get("result").get("tools").size()).isZero();
        assertThat(body(tools).get("result").has("resultType")).isFalse();
        assertThat(tools.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");

        MvcResult logging = legacy("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"logging/setLevel\","
                + "\"params\":{\"level\":\"debug\"}}");
        assertThat(logging.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(logging).get("result").isEmpty()).isTrue();

        // Methods removed from the modern era are still unknown in the old era; unknown -> 404.
        MvcResult unknown = legacy("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"resources/list\"}");
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(unknown).get("error").get("code").asInt()).isEqualTo(-32601);
        MvcResult discover = legacy("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"server/discover\"}");
        assertThat(discover.getResponse().getStatus()).isEqualTo(404);

        // notifications are accepted with 202 and no body.
        MvcResult initialized = legacy("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertThat(initialized.getResponse().getStatus()).isEqualTo(202);
        assertThat(initialized.getResponse().getContentAsString()).isEmpty();
        MvcResult unknownNotification = legacy("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/whatever\"}");
        assertThat(unknownNotification.getResponse().getStatus()).isEqualTo(202);

        // Invalid version header -> 400; invalid Accept / JSON / batch / client response -> 400.
        MvcResult badVersion = legacy("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\"}",
                "MCP-Protocol-Version", "2024-11-05");
        assertThat(badVersion.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(badVersion).get("error").get("code").asInt()).isEqualTo(-32602);

        MvcResult badAccept = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Accept", "application/json")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                .andReturn();
        assertThat(badAccept.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(badAccept).get("error").get("code").asInt()).isEqualTo(-32600);

        MvcResult badJson = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .content("{not json"))
                .andReturn();
        assertThat(badJson.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(badJson).get("error").get("code").asInt()).isEqualTo(-32700);

        MvcResult batch = legacy("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]");
        assertThat(batch.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(batch).get("error").get("code").asInt()).isEqualTo(-32600);

        MvcResult clientResponse = legacy("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
        assertThat(clientResponse.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(clientResponse).get("error").get("code").asInt()).isEqualTo(-32600);

        // Unknown tool is a params error, not a method error (old-era HTTP semantics: 200).
        MvcResult unknownTool = legacy("{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"nope\",\"arguments\":{}}}");
        assertThat(unknownTool.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(unknownTool).get("error").get("code").asInt()).isEqualTo(-32602);

        // HTTP verbs on /mcp.
        MvcResult getMcp = mockMvc.perform(get("/mcp")).andReturn();
        assertThat(getMcp.getResponse().getStatus()).isEqualTo(405);
        assertThat(getMcp.getResponse().getHeader("Allow")).contains("POST");
        MvcResult deleteLegacy = mockMvc.perform(request(HttpMethod.DELETE, "/mcp")).andReturn();
        assertThat(deleteLegacy.getResponse().getStatus()).isEqualTo(204);
        MvcResult deleteModern = mockMvc.perform(request(HttpMethod.DELETE, "/mcp")
                        .header("MCP-Protocol-Version", "2026-07-28"))
                .andReturn();
        assertThat(deleteModern.getResponse().getStatus()).isEqualTo(405);
        MvcResult options = mockMvc.perform(request(HttpMethod.OPTIONS, "/mcp")).andReturn();
        assertThat(options.getResponse().getStatus()).isEqualTo(405);
    }

    @Test
    void form3ModernEnvelopeHeadersDiscoveryAndErrorMatrix() throws Exception {
        String discover = modernRequest("server/discover", null, null);
        MvcResult ok = modern(discover, 1, "server/discover", null);
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        JsonNode result = body(ok).get("result");
        assertThat(result.get("supportedVersions").size()).isEqualTo(1);
        assertThat(result.get("supportedVersions").get(0).asString()).isEqualTo("2026-07-28");
        assertThat(result.get("capabilities").isEmpty()).isTrue();
        assertThat(result.get("capabilities").has("logging")).isFalse();
        assertThat(result.get("ttlMs").asLong()).isEqualTo(60000);
        assertThat(result.get("cacheScope").asString()).isEqualTo("private");
        assertThat(result.get("resultType").asString()).isEqualTo("complete");
        assertThat(result.get("instructions").asString()).contains("MCP REST Bridge");
        assertThat(result.has("protocolVersions")).isFalse();
        assertThat(result.has("serverInfo")).isFalse();
        assertThat(ok.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");

        // initialize/ping/logging were removed from the modern era.
        MvcResult init = modern(modernRequest("initialize", Map.of(), null), 2, "initialize", null);
        assertThat(init.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(init).get("error").get("code").asInt()).isEqualTo(-32601);
        MvcResult ping = modern(modernRequest("ping", null, null), 3, "ping", null);
        assertThat(ping.getResponse().getStatus()).isEqualTo(404);

        // _meta envelope errors -> -32602 (HTTP 400).
        MvcResult missingMeta = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .header("MCP-Protocol-Version", "2026-07-28")
                        .header("Mcp-Method", "tools/list")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andReturn();
        assertThat(missingMeta.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(missingMeta).get("error").get("code").asInt()).isEqualTo(-32602);
        MvcResult noCapabilities = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .header("MCP-Protocol-Version", "2026-07-28").header("Mcp-Method", "tools/list")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":"
                                + "{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\"}}}"))
                .andReturn();
        assertThat(noCapabilities.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(noCapabilities).get("error").get("code").asInt()).isEqualTo(-32602);

        // Header mismatch / missing required headers -> -32020.
        MvcResult noVersionHeader = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .header("Mcp-Method", "tools/list")
                        .content(modernRequest("tools/list", null, null)))
                .andReturn();
        assertThat(noVersionHeader.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(noVersionHeader).get("error").get("code").asInt()).isEqualTo(-32020);
        MvcResult versionMismatch = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .header("MCP-Protocol-Version", "2025-11-25")
                        .header("Mcp-Method", "tools/list")
                        .content(modernRequest("tools/list", null, null)))
                .andReturn();
        assertThat(versionMismatch.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(versionMismatch).get("error").get("code").asInt()).isEqualTo(-32020);
        MvcResult methodMismatch = modern(modernRequest("tools/list", null, null), 1, "tools/call", null);
        assertThat(methodMismatch.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(methodMismatch).get("error").get("code").asInt()).isEqualTo(-32020);
        MvcResult noName = modern(modernRequest("tools/call", Map.of("name", "x", "arguments", Map.of()), null),
                1, "tools/call", null);
        assertThat(noName.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(noName).get("error").get("code").asInt()).isEqualTo(-32020);

        // Unsupported version: -32022 with data.supported.
        String oldMeta = "{\"io.modelcontextprotocol/protocolVersion\":\"2025-11-25\","
                + "\"io.modelcontextprotocol/clientCapabilities\":{}}";
        MvcResult unsupported = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .header("MCP-Protocol-Version", "2025-11-25").header("Mcp-Method", "tools/list")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":"
                                + oldMeta + "}}"))
                .andReturn();
        assertThat(unsupported.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(unsupported).get("error").get("code").asInt()).isEqualTo(-32022);
        assertThat(body(unsupported).get("error").get("data").get("supported").get(0).asString())
                .isEqualTo("2026-07-28");

        // Base64-encoded header values compare after decoding.
        String encodedMethod = "=?base64?" + Base64.getEncoder().encodeToString(
                "server/discover".getBytes(StandardCharsets.UTF_8)) + "?=";
        MvcResult encoded = modern(discover, 1, encodedMethod, null);
        assertThat(encoded.getResponse().getStatus()).isEqualTo(200);

        // Batch, invalid JSON and wrong Accept are 400.
        MvcResult batch = modern("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}]",
                1, "tools/list", null);
        assertThat(batch.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(batch).get("error").get("code").asInt()).isEqualTo(-32600);

        // Notifications are accepted with 202 (unknown ones are ignored).
        MvcResult notification = modern("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/whatever\","
                + "\"params\":{\"_meta\":" + MODERN_META + "}}", null, "notifications/whatever", null);
        assertThat(notification.getResponse().getStatus()).isEqualTo(202);
        assertThat(notification.getResponse().getContentAsString()).isEmpty();
        MvcResult delete = mockMvc.perform(request(HttpMethod.DELETE, "/mcp")
                        .header("MCP-Protocol-Version", "2026-07-28"))
                .andReturn();
        assertThat(delete.getResponse().getStatus()).isEqualTo(405);
    }

    @Test
    void capabilitiesToolsListAndSchemaReflectTenantEnabledTools() throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", "Schema Svc");
        service.put("shortName", "schema");
        service.put("urlPrefix", "http://example.test/api");
        service.put("enabled", true);
        List<Map<String, Object>> auth = new ArrayList<>();
        auth.add(authParam("HEADER", "X-Auth-A", "authA", null, "AND", "AND dynamic"));
        auth.add(authParam("HEADER", "X-Fixed", "fixedSvc", "svc-secret", "AND", "fixed service credential"));
        service.put("authParams", auth);
        String serviceId = createService(service);
        Map<String, Object> orService = new LinkedHashMap<>();
        orService.put("name", "Or Svc");
        orService.put("shortName", "orsvc");
        orService.put("urlPrefix", "http://example.test/api");
        orService.put("enabled", true);
        List<Map<String, Object>> authOr = new ArrayList<>();
        authOr.add(authParam("QUERY", "auth-b", "authB", null, "OR", "OR dynamic one"));
        authOr.add(authParam("QUERY", "auth-c", "authC", null, "OR", "OR dynamic two"));
        orService.put("authParams", authOr);
        String orServiceId = createService(orService);

        Map<String, Object> schemaTool = toolBody("schemaTool", serviceId, "/items/{id}/echo");
        List<Map<String, Object>> headers = new ArrayList<>();
        headers.add(param("X-Dyn", "dyn", "string", null, true, "dyn header"));
        headers.get(0).put("nonEmpty", true);
        headers.add(param("X-Key", "fixedTool", "string", "tool-secret", false, null));
        List<Map<String, Object>> query = new ArrayList<>();
        query.add(param("tags", "tags", "string[]", null, false, "tags"));
        query.get(0).put("nonEmpty", true);
        query.add(param("flag", "flag", "boolean", null, false, "flag"));
        query.add(param("count", "count", "number", null, false, "count"));
        List<Map<String, Object>> bodyParams = new ArrayList<>();
        bodyParams.add(param("body", "body", "string", null, true, "body text"));
        bodyParams.get(0).put("nonEmpty", true);
        bodyParams.add(param("meta", "meta", "object", null, false, "meta object"));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", headers);
        request.put("cookies", List.of());
        request.put("queryParams", query);
        request.put("requestBody", Map.of("type", "json", "params", bodyParams));
        schemaTool.put("request", request);
        createTool(schemaTool);
        createTool(toolBody("alphaTool", serviceId, "/alpha"));
        createTool(toolBody("zetaTool", serviceId, "/zeta"));
        createTool(toolBody("orTool", orServiceId, "/or"));

        // Legacy initialize: capabilities carry tools(listChanged=false) + logging.
        MvcResult init = legacyInitialize("2025-11-25");
        JsonNode caps = body(init).get("result").get("capabilities");
        assertThat(caps.get("tools").get("listChanged").asBoolean()).isFalse();
        assertThat(caps.has("logging")).isTrue();

        MvcResult list = legacy("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}",
                "MCP-Protocol-Version", "2025-11-25");
        JsonNode tools = body(list).get("result").get("tools");
        assertThat(tools.size()).isEqualTo(4);
        assertThat(tools.get(0).get("name").asString()).isEqualTo("alphaTool");
        assertThat(tools.get(1).get("name").asString()).isEqualTo("orTool");
        assertThat(tools.get(2).get("name").asString()).isEqualTo("schemaTool");
        assertThat(tools.get(3).get("name").asString()).isEqualTo("zetaTool");
        assertThat(tools.get(0).has("inputSchema")).isTrue();
        assertThat(tools.get(0).has("outputSchema")).isFalse();
        // alphaTool's service has one dynamic AND credential, so it is required even with no tool params.
        Set<String> alphaProperties = new LinkedHashSet<>();
        tools.get(0).get("inputSchema").get("properties").propertyNames().forEach(alphaProperties::add);
        assertThat(alphaProperties).containsExactly("authA");
        assertThat(tools.get(0).get("inputSchema").get("required").size()).isEqualTo(1);
        assertThat(tools.get(0).get("inputSchema").get("required").get(0).asString()).isEqualTo("authA");
        assertThat(tools.get(0).get("inputSchema").get("additionalProperties").asBoolean()).isFalse();
        // OR-group dynamic service credentials appear as properties but are not required.
        JsonNode orSchema = tools.get(1).get("inputSchema");
        Set<String> orProperties = new LinkedHashSet<>();
        orSchema.get("properties").propertyNames().forEach(orProperties::add);
        assertThat(orProperties).containsExactlyInAnyOrder("authB", "authC");
        assertThat(orSchema.get("required").size()).isZero();
        assertThat(orSchema.get("properties").get("authB").get("description").asString())
                .isEqualTo("OR dynamic one");

        JsonNode schemaNode = tools.get(2);
        assertThat(schemaNode.get("description").asString()).isEqualTo("schema tool");
        JsonNode schema = schemaNode.get("inputSchema");
        assertThat(schema.get("type").asString()).isEqualTo("object");
        assertThat(schema.get("additionalProperties").asBoolean()).isFalse();
        Set<String> properties = new LinkedHashSet<>();
        schema.get("properties").propertyNames().forEach(properties::add);
        assertThat(properties).containsExactlyInAnyOrder(
                "id", "dyn", "tags", "flag", "count", "body", "meta", "authA");
        assertThat(properties).doesNotContain("fixedTool", "fixedSvc");
        Set<String> required = new LinkedHashSet<>();
        schema.get("required").forEach(node -> required.add(node.asString()));
        assertThat(required).containsExactlyInAnyOrder("id", "dyn", "body", "authA");
        assertThat(schema.get("properties").get("id").get("type").asString()).isEqualTo("string");
        assertThat(schema.get("properties").get("dyn").get("minLength").asInt()).isEqualTo(1);
        assertThat(schema.get("properties").get("dyn").get("description").asString()).isEqualTo("dyn header");
        assertThat(schema.get("properties").get("tags").get("type").asString()).isEqualTo("array");
        assertThat(schema.get("properties").get("tags").get("items").get("type").asString()).isEqualTo("string");
        assertThat(schema.get("properties").get("tags").get("minItems").asInt()).isEqualTo(1);
        assertThat(schema.get("properties").get("flag").get("type").asString()).isEqualTo("boolean");
        assertThat(schema.get("properties").get("count").get("type").asString()).isEqualTo("number");
        assertThat(schema.get("properties").get("meta").get("type").asString()).isEqualTo("object");
        assertThat(schema.get("properties").get("body").get("minLength").asInt()).isEqualTo(1);
        assertThat(schema.get("properties").get("authA").get("description").asString())
                .isEqualTo("AND dynamic");
        assertThat(schema.get("properties").has("fixedSvc")).isFalse();

        // Modern tools/list adds ttlMs/cacheScope/resultType and discover sees tools.
        MvcResult discover = modern(modernRequest("server/discover", null, null), 2, "server/discover", null);
        assertThat(body(discover).get("result").get("capabilities").get("tools").get("listChanged").asBoolean())
                .isFalse();
        MvcResult modernList = modern(modernRequest("tools/list", null, null), 3, "tools/list", null);
        JsonNode modernResult = body(modernList).get("result");
        assertThat(modernResult.get("tools").size()).isEqualTo(4);
        assertThat(modernResult.get("ttlMs").asLong()).isEqualTo(60000);
        assertThat(modernResult.get("cacheScope").asString()).isEqualTo("private");
        assertThat(modernResult.get("resultType").asString()).isEqualTo("complete");

        // tools/call: unknown tool is an error; a known visible tool returns a well-formed result.
        MvcResult unknownTool = modern(modernRequest("tools/call",
                        Map.of("name", "nope", "arguments", Map.of()), null), 4, "tools/call", "nope");
        assertThat(unknownTool.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(unknownTool).get("error").get("code").asInt()).isEqualTo(-32602);
        MvcResult call = modern(modernRequest("tools/call",
                        Map.of("name", "alphaTool", "arguments", Map.of()), null), 5, "tools/call", "alphaTool");
        assertThat(call.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(call).get("result").get("resultType").asString()).isEqualTo("complete");
        assertThat(body(call).get("result").get("content").isArray()).isTrue();

        // Disabling the tool removes it from tools/list; disabling the service empties capabilities.
        String alphaId = jdbc().queryForObject(
                "SELECT id FROM mcp_tool WHERE name = 'alphaTool'", Long.class).toString();
        mockMvc.perform(patch("/api/v1/tools/" + alphaId + "/status")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andReturn();
        MvcResult afterToolDisabled = legacy("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/list\"}");
        assertThat(body(afterToolDisabled).get("result").get("tools").size()).isEqualTo(3);

        mockMvc.perform(patch("/api/v1/services/" + serviceId + "/status")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andReturn();
        MvcResult afterServiceDisabled = legacy("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/list\"}");
        assertThat(body(afterServiceDisabled).get("result").get("tools").size()).isEqualTo(1);
        assertThat(body(afterServiceDisabled).get("result").get("tools").get(0).get("name").asString())
                .isEqualTo("orTool");
        MvcResult stillHasTools = legacyInitialize("2025-11-25");
        assertThat(body(stillHasTools).get("result").get("capabilities").has("tools")).isTrue();

        mockMvc.perform(patch("/api/v1/services/" + orServiceId + "/status")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andReturn();
        MvcResult afterAllDisabled = legacy("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/list\"}");
        assertThat(body(afterAllDisabled).get("result").get("tools").size()).isZero();
        MvcResult emptyInit = legacyInitialize("2025-11-25");
        assertThat(body(emptyInit).get("result").get("capabilities").has("tools")).isFalse();
        MvcResult emptyDiscover = modern(modernRequest("server/discover", null, null), 8, "server/discover", null);
        assertThat(body(emptyDiscover).get("result").get("capabilities").isEmpty()).isTrue();
    }

    // ---- helpers -----------------------------------------------------------

    private MvcResult legacy(String body, String... headers) throws Exception {
        var builder = post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT_BOTH).content(body);
        for (int i = 0; i + 1 < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult legacyInitialize(String requestedVersion) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"" + requestedVersion + "\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}";
        return legacy(body);
    }

    /** Builds a modern request with params._meta envelope; params may be null. */
    private static String modernRequest(String method, Map<String, Object> params, Object ignored) {
        LinkedHashMap<String, Object> envelope = new LinkedHashMap<>();
        if (params != null) {
            envelope.putAll(params);
        }
        envelope.put("_meta", Map.of(
                "io.modelcontextprotocol/protocolVersion", "2026-07-28",
                "io.modelcontextprotocol/clientCapabilities", Map.of()));
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", method);
        body.put("params", envelope);
        return JSON.writeValueAsString(body);
    }

    private MvcResult modern(String body, Integer id, String methodHeader, String nameHeader,
                             String... extraHeaders) throws Exception {
        var builder = post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT_BOTH)
                .header("MCP-Protocol-Version", "2026-07-28")
                .header("Mcp-Method", methodHeader)
                .content(body);
        if (nameHeader != null) {
            builder.header("Mcp-Name", nameHeader);
        }
        for (int i = 0; i + 1 < extraHeaders.length; i += 2) {
            builder.header(extraHeaders[i], extraHeaders[i + 1]);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult modern(String body, Integer id, String methodHeader, String nameHeader) throws Exception {
        return modern(body, id, methodHeader, nameHeader, new String[0]);
    }

    private String createService(Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)))
                .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).get("data").get("id").asString();
    }

    private void createTool(Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)))
                .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
    }

    private static Map<String, Object> authParam(
            String location, String originName, String mcpName, String value,
            String relation, String description) {
        LinkedHashMap<String, Object> param = new LinkedHashMap<>();
        param.put("location", location);
        param.put("originName", originName);
        param.put("mcpName", mcpName);
        param.put("value", value);
        param.put("sensitive", true);
        param.put("relation", relation);
        if (description != null) {
            param.put("description", description);
        }
        return param;
    }

    private static Map<String, Object> toolBody(String name, String serviceId, String originPath) {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("description", name.equals("schemaTool") ? "schema tool" : name + " desc");
        body.put("httpMethod", "POST");
        body.put("serviceId", serviceId);
        body.put("originPath", originPath);
        LinkedHashMap<String, Object> request = new LinkedHashMap<>();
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
            boolean required, String description) {
        LinkedHashMap<String, Object> param = new LinkedHashMap<>();
        param.put("originName", originName);
        param.put("mcpName", mcpName);
        param.put("type", type);
        param.put("value", value);
        param.put("required", required);
        param.put("sensitive", false);
        if (description != null) {
            param.put("description", description);
        }
        return param;
    }

    private static JsonNode body(MvcResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (Exception ex) {
            throw new AssertionError("not JSON: " + ex.getMessage(), ex);
        }
    }
}
