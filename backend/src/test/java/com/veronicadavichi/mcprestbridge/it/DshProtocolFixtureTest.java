package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 014 T-DSH1: raw-HTTP fixtures reproducing the DSH 0.4.0-rc.1 modern client
 * shape (namespaced _meta, modern headers, base64 Mcp-Name, Accept both).
 * These are protocol-level fixtures; real DSH evidence lives under
 * specs/014-dsh-mcp-compat/evidence/.
 */
class DshProtocolFixtureTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT = "application/json, text/event-stream";
    private static final String VERSION = "2026-07-28";
    private static final String META = "{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
            + "\"io.modelcontextprotocol/clientInfo\":{\"name\":\"deepseek-harness\",\"version\":\"0.4.0-rc.1\"},"
            + "\"io.modelcontextprotocol/clientCapabilities\":{}}";
    private static final AtomicInteger UPSTREAM_HITS = new AtomicInteger();
    private static final HttpServer UPSTREAM = startUpstream();

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_negotiated_version");
        jdbc().update("DELETE FROM mcp_config");
        jdbc().update("DELETE FROM mcp_operation_log");
        UPSTREAM_HITS.set(0);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    @Test
    void dshModernFixtureDiscoversListsAndCallsEchoTool() throws Exception {
        Fixture fixture = createFixture();
        assertThat(fixture.disabledToolId).isNotBlank();

        // 1. server/discover is the first call, with DSH's namespaced _meta shape.
        MvcResult discover = modern("server/discover", null, "server/discover", null, VERSION);
        assertThat(discover.getResponse().getStatus()).isEqualTo(200);
        JsonNode discoverResult = body(discover).get("result");
        assertThat(discoverResult.get("supportedVersions").size()).isEqualTo(1);
        assertThat(discoverResult.get("supportedVersions").get(0).asString()).isEqualTo(VERSION);
        assertThat(discoverResult.get("ttlMs").asLong()).isEqualTo(60_000L);
        assertThat(discoverResult.get("cacheScope").asString()).isEqualTo("private");
        assertThat(discoverResult.get("resultType").asString()).isEqualTo("complete");
        assertThat(discoverResult.get("capabilities").has("tools")).isTrue();
        assertThat(discoverResult.get("capabilities").has("logging")).isFalse();
        assertThat(discoverResult.has("serverInfo")).isFalse();
        assertThat(discoverResult.has("protocolVersions")).isFalse();

        // 2. tools/list: only the enabled dsh_echo is visible.
        MvcResult list = modern("tools/list", null, "tools/list", null, VERSION);
        assertThat(list.getResponse().getStatus()).isEqualTo(200);
        JsonNode listResult = body(list).get("result");
        assertThat(listResult.get("ttlMs").asLong()).isEqualTo(60_000L);
        assertThat(listResult.get("cacheScope").asString()).isEqualTo("private");
        assertThat(listResult.get("resultType").asString()).isEqualTo("complete");
        assertThat(listResult.get("tools").size()).isEqualTo(1);
        assertThat(listResult.get("tools").get(0).get("name").asString()).isEqualTo("dsh_echo");
        assertThat(listResult.get("tools").get(0).get("inputSchema").get("required").get(0).asString())
                .isEqualTo("message");

        // 3. tools/call with base64-encoded Mcp-Name (DSH encodes unsafe header values).
        String encodedName = "=?base64?" + Base64.getEncoder()
                .encodeToString("dsh_echo".getBytes(StandardCharsets.UTF_8)) + "?=";
        MvcResult call = modern("tools/call",
                Map.of("name", "dsh_echo", "arguments", Map.of("message", "dsh-smoke")),
                "tools/call", encodedName, VERSION);
        assertThat(call.getResponse().getStatus()).isEqualTo(200);
        JsonNode callResult = body(call).get("result");
        assertThat(callResult.get("isError").asBoolean()).isFalse();
        assertThat(callResult.get("resultType").asString()).isEqualTo("complete");
        assertThat(callResult.has("structuredContent")).isFalse();
        assertThat(JSON.readTree(callResult.get("content").get(0).get("text").asString()).get("args").asString())
                .isEqualTo("message=dsh-smoke");
        assertThat(UPSTREAM_HITS).hasValue(1);

        // 4. Missing required argument -> isError result, upstream not called.
        MvcResult missing = modern("tools/call",
                Map.of("name", "dsh_echo", "arguments", Map.of()),
                "tools/call", "dsh_echo", VERSION);
        assertThat(missing.getResponse().getStatus()).isEqualTo(200);
        JsonNode missingResult = body(missing).get("result");
        assertThat(missingResult.get("isError").asBoolean()).isTrue();
        assertThat(missingResult.get("content").get(0).get("text").asString()).contains("缺少必填参数: message");
        assertThat(UPSTREAM_HITS).hasValue(1);

        // 5. Disabled tool is not callable even by raw name.
        MvcResult disabled = modern("tools/call",
                Map.of("name", "dsh_disabled", "arguments", Map.of("message", "x")),
                "tools/call", "dsh_disabled", VERSION);
        assertThat(disabled.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(disabled).get("error").get("code").asInt()).isEqualTo(-32602);
    }

    @Test
    void dshModernNegativeFixturesAndLegacyFallbackStillWorks() throws Exception {
        createFixture();
        // Missing _meta -> -32602.
        MvcResult noMeta = mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT).header("MCP-Protocol-Version", VERSION)
                .header("Mcp-Method", "tools/list")
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}")).andReturn();
        assertThat(noMeta.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(noMeta).get("error").get("code").asInt()).isEqualTo(-32602);

        // Wrong Mcp-Method -> -32020.
        MvcResult wrongMethod = modern("tools/list", null, "tools/call", null, VERSION);
        assertThat(wrongMethod.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(wrongMethod).get("error").get("code").asInt()).isEqualTo(-32020);

        // Accept missing event-stream -> -32600.
        MvcResult wrongAccept = mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", "application/json").header("MCP-Protocol-Version", VERSION)
                .header("Mcp-Method", "tools/list")
                .content(modernBody("tools/list", null, VERSION))).andReturn();
        assertThat(wrongAccept.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(wrongAccept).get("error").get("code").asInt()).isEqualTo(-32600);

        // Unsupported protocol version -> -32022 with supported list.
        MvcResult unsupported = modern("tools/list", null, "tools/list", null, "2025-11-25");
        assertThat(unsupported.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(unsupported).get("error").get("code").asInt()).isEqualTo(-32022);
        assertThat(body(unsupported).get("error").get("data").get("supported").get(0).asString())
                .isEqualTo(VERSION);

        // Legacy initialize still answers (form 2), but is not the DSH modern primary path.
        MvcResult legacy = mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT).header("MCP-Protocol-Version", "2025-06-18")
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                        + "\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                        + "\"clientInfo\":{\"name\":\"legacy-probe\",\"version\":\"1\"}}}")).andReturn();
        assertThat(legacy.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(legacy).get("result").get("protocolVersion").asString()).isEqualTo("2025-06-18");
        assertThat(body(legacy).get("result").has("serverInfo")).isTrue();
    }

    // ---- fixture helpers ------------------------------------------------------

    private record Fixture(String serviceId, String echoToolId, String disabledToolId) {
    }

    private Fixture createFixture() throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", "DSH Fixture Svc");
        service.put("shortName", "dshtest");
        service.put("urlPrefix", "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
        service.put("description", "014 DSH protocol fixture");
        service.put("enabled", true);
        MvcResult svc = mockMvc.perform(post("/api/v1/services").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(service))).andReturn();
        assertThat(svc.getResponse().getStatus()).isEqualTo(200);
        String serviceId = body(svc).get("data").get("id").asString();

        String echo = createTool("dsh_echo", serviceId);
        String disabled = createTool("dsh_disabled", serviceId);
        MvcResult patched = mockMvc.perform(patch("/api/v1/tools/" + disabled + "/status")
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")).andReturn();
        assertThat(patched.getResponse().getStatus()).isEqualTo(200);
        return new Fixture(serviceId, echo, disabled);
    }

    private String createTool(String name, String serviceId) throws Exception {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("originName", "message");
        message.put("mcpName", "message");
        message.put("type", "string");
        message.put("required", true);
        message.put("description", "message to echo");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of(message));
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", name + " fixture tool");
        tool.put("httpMethod", "GET");
        tool.put("serviceId", serviceId);
        tool.put("originPath", "/echo");
        tool.put("request", request);
        tool.put("response", Map.of("success", Map.of("type", "json")));
        MvcResult result = mockMvc.perform(post("/api/v1/tools").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(tool))).andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).get("data").get("id").asString();
    }

    private static String modernBody(String method, Map<String, Object> params, String metaVersion) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        if (params != null) {
            envelope.putAll(params);
        }
        envelope.put("_meta", Map.of(
                "io.modelcontextprotocol/protocolVersion", metaVersion,
                "io.modelcontextprotocol/clientCapabilities", Map.of(),
                "io.modelcontextprotocol/clientInfo", Map.of("name", "deepseek-harness", "version", "0.4.0-rc.1")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", method);
        body.put("params", envelope);
        return JSON.writeValueAsString(body);
    }

    private MvcResult modern(
            String method, Map<String, Object> params, String methodHeader, String nameHeader, String metaVersion)
            throws Exception {
        var builder = post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT)
                .header("MCP-Protocol-Version", metaVersion)
                .header("Mcp-Method", methodHeader)
                .content(modernBody(method, params, metaVersion));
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

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "dsh-fixture-http");
                thread.setDaemon(true);
                return thread;
            }));
            server.createContext("/echo", exchange -> {
                UPSTREAM_HITS.incrementAndGet();
                String query = exchange.getRequestURI().getRawQuery();
                String message = "";
                if (query != null) {
                    for (String pair : query.split("&")) {
                        String[] kv = pair.split("=", 2);
                        if (kv.length == 2 && "message".equals(kv[0])) {
                            message = URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
                        }
                    }
                }
                byte[] bytes = ("{\"ok\":true,\"args\":\"message=" + message + "\"}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }
}
