package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSession;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSessionRegistry;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 007 T-RT8 / T-RT10 remaining cells: tools/call over form 1 (SSE) and form 3
 * (modern), including 2024-11-05 audio downgrade and uri-mode mapping on both
 * forms (text URL at 2024-11-05; resource_link at effective 2025-06-18).
 */
class McpForm1AndModernToolCallIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";
    private static final byte[] AUDIO = new byte[]{1, 2, 3, 4, 5};
    private static final byte[] IMAGE = new byte[]{9, 8, 7, 6};
    private static final AtomicInteger CALLS = new AtomicInteger();

    private static HttpServer upstream;
    private static int upstreamPort;
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Autowired
    private AuditBatchWriter auditBatchWriter;

    @Autowired
    private SseSessionRegistry sseSessionRegistry;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeAll
    static void startUpstream() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/audio", exchange -> respond(exchange, "audio/mpeg", AUDIO));
        upstream.createContext("/api/text", exchange -> respond(exchange, "text/plain",
                "hello-form1".getBytes(StandardCharsets.UTF_8)));
        upstream.createContext("/api/image", exchange -> respond(exchange, "image/png", IMAGE));
        upstream.createContext("/api/xml", exchange -> respond(exchange, "application/xml",
                "<ok>true</ok>".getBytes(StandardCharsets.UTF_8)));
        upstream.createContext("/api/html", exchange -> respond(exchange, "text/html",
                "<b>hello-html</b>".getBytes(StandardCharsets.UTF_8)));
        upstream.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "form1-modern-upstream");
            thread.setDaemon(true);
            return thread;
        }));
        upstream.start();
        upstreamPort = upstream.getAddress().getPort();
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String contentType, byte[] body)
            throws IOException {
        exchange.getRequestBody().readAllBytes();
        CALLS.incrementAndGet();
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    @BeforeEach
    void clean() throws Exception {
        auditBatchWriter.flushNow();
        CALLS.set(0);
        jdbc().update("DELETE FROM mcp_artifact");
        jdbc().update("DELETE FROM mcp_session");
        jdbc().update("DELETE FROM mcp_operation_log");
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_config");
        jdbc().update("DELETE FROM mcp_negotiated_version");
        createServiceAndTools();
    }

    @AfterEach
    void terminateSseSessions() {
        if (redis.keys("mcp:session:*") != null) {
            for (String key : redis.keys("mcp:session:*")) {
                String id = key.substring("mcp:session:".length());
                SseSession session = sseSessionRegistry.get(id);
                if (session != null) {
                    sseSessionRegistry.terminate(session, "test-cleanup");
                }
            }
        }
    }

    @Test
    void form1ToolsCallAudioDowngradeUriTextAndTextResult() throws Exception {
        try (SseClient sse = new SseClient(base() + "/sse")) {
            SseClient.Event endpoint = sse.await(3000);
            assertThat(endpoint).isNotNull();
            String sessionId = endpoint.data().substring("/messages?sessionId=".length());

            assertThat(postMessage(sessionId, initialize(1)).statusCode()).isEqualTo(202);
            SseClient.Event init = sse.await(3000);
            assertThat(init).isNotNull();
            assertThat(JSON.readTree(init.data()).get("result").get("protocolVersion").asString())
                    .isEqualTo("2024-11-05");

            assertThat(postMessage(sessionId, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
                    .statusCode()).isEqualTo(202);
            SseClient.Event list = sse.await(3000);
            assertThat(list).isNotNull();
            assertThat(JSON.readTree(list.data()).get("result").get("tools"))
                    .extracting(node -> node.get("name").asString())
                    .contains("sseAudio", "sseText", "sseUri");

            // Form 1 is always effective 2024-11-05: audio -> embedded resource, not audio block.
            assertThat(postMessage(sessionId, toolsCall(3, "sseAudio")).statusCode()).isEqualTo(202);
            SseClient.Event audioEvent = sse.await(3000);
            assertThat(audioEvent).isNotNull();
            JsonNode audio = JSON.readTree(audioEvent.data()).get("result");
            assertThat(audio.has("resultType")).isFalse();
            assertThat(audio.get("isError").asBoolean()).isFalse();
            JsonNode audioBlock = audio.get("content").get(0);
            assertThat(audioBlock.get("type").asString()).isEqualTo("resource");
            assertThat(audioBlock.get("resource").get("mimeType").asString()).isEqualTo("audio/mpeg");
            assertThat(audioBlock.get("resource").get("blob").asString())
                    .isEqualTo(Base64.getEncoder().encodeToString(AUDIO));

            // uri mode at 2024-11-05 -> text URL, not resource_link.
            assertThat(postMessage(sessionId, toolsCall(4, "sseUri")).statusCode()).isEqualTo(202);
            SseClient.Event uriEvent = sse.await(3000);
            assertThat(uriEvent).isNotNull();
            JsonNode uri = JSON.readTree(uriEvent.data()).get("result");
            assertThat(uri.get("content").get(0).get("type").asString()).isEqualTo("text");
            assertThat(uri.get("content").get(0).get("text").asString()).contains("/artifacts/");
            assertThat(uri.toString()).doesNotContain("resource_link");

            assertThat(postMessage(sessionId, toolsCall(5, "sseText")).statusCode()).isEqualTo(202);
            SseClient.Event textEvent = sse.await(3000);
            assertThat(textEvent).isNotNull();
            JsonNode text = JSON.readTree(textEvent.data()).get("result");
            assertThat(text.get("isError").asBoolean()).isFalse();
            assertThat(text.get("content").get(0).get("text").asString()).isEqualTo("hello-form1");

            assertThat(CALLS.get()).isEqualTo(3);
            SseSession session = sseSessionRegistry.get(sessionId);
            assertThat(session).isNotNull();
            sseSessionRegistry.terminate(session, "test-complete");
            // Give Tomcat's async dispatch a moment to finish the closed SSE
            // request before the context shuts down at the end of this class.
            assertThat(sse.await(400)).isNull();
        }
        auditBatchWriter.flushNow();
        assertThat(artifactCount()).isEqualTo(1);
    }

    @Test
    void form3ToolsCallReturnsCompleteAndMapsAudioAndResourceLinkAtEffective20250618() throws Exception {
        JsonNode text = modernCall("sseText", 11);
        assertThat(text.get("isError").asBoolean()).isFalse();
        assertThat(text.get("resultType").asString()).isEqualTo("complete");
        assertThat(text.has("structuredContent")).isFalse();
        assertThat(text.get("content").get(0).get("text").asString()).isEqualTo("hello-form1");

        JsonNode xml = modernCall("sseXml", 14);
        assertThat(xml.get("resultType").asString()).isEqualTo("complete");
        assertThat(xml.get("content").get(0).get("type").asString()).isEqualTo("text");
        assertThat(xml.get("content").get(0).get("text").asString()).isEqualTo("<ok>true</ok>");

        JsonNode html = modernCall("sseHtml", 15);
        assertThat(html.get("resultType").asString()).isEqualTo("complete");
        assertThat(html.get("content").get(0).get("type").asString()).isEqualTo("text");
        assertThat(html.get("content").get(0).get("text").asString()).isEqualTo("<b>hello-html</b>");

        JsonNode audio = modernCall("sseAudio", 12);
        assertThat(audio.get("isError").asBoolean()).isFalse();
        assertThat(audio.get("resultType").asString()).isEqualTo("complete");
        assertThat(audio.has("structuredContent")).isFalse();
        JsonNode audioBlock = audio.get("content").get(0);
        assertThat(audioBlock.get("type").asString()).isEqualTo("audio");
        assertThat(audioBlock.get("data").asString())
                .isEqualTo(Base64.getEncoder().encodeToString(AUDIO));

        JsonNode uri = modernCall("sseUri", 13);
        assertThat(uri.get("isError").asBoolean()).isFalse();
        assertThat(uri.get("resultType").asString()).isEqualTo("complete");
        assertThat(uri.has("structuredContent")).isFalse();
        JsonNode link = uri.get("content").get(0);
        assertThat(link.get("type").asString()).isEqualTo("resource_link");
        assertThat(link.get("uri").asString()).contains("/artifacts/");
        assertThat(link.get("mimeType").asString()).isEqualTo("image/png");
        assertThat(link.has("blob")).isFalse();

        assertThat(CALLS.get()).isEqualTo(5);
        assertThat(artifactCount()).isEqualTo(1);
        auditBatchWriter.flushNow();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOLS_CALL'"
                        + " AND result = 'SUCCESS'", Integer.class)).isEqualTo(5);
    }

    // ---- helpers -----------------------------------------------------------

    private String base() {
        return "http://localhost:" + port;
    }

    private int artifactCount() {
        Integer count = jdbc().queryForObject("SELECT COUNT(*) FROM mcp_artifact", Integer.class);
        return count == null ? 0 : count;
    }

    private static String initialize(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"form1-call-test\",\"version\":\"1\"}}}";
    }

    private static String toolsCall(int id, String name) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + name + "\",\"arguments\":{}}}";
    }

    private HttpResponse<String> postMessage(String sessionId, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(base() + "/messages?sessionId=" + sessionId))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Accept", ACCEPT_BOTH)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode modernCall(String name, int id) throws Exception {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("io.modelcontextprotocol/protocolVersion", "2026-07-28");
        meta.put("io.modelcontextprotocol/clientCapabilities", Map.of());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", name);
        params.put("arguments", Map.of());
        params.put("_meta", meta);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("method", "tools/call");
        body.put("params", params);
        MvcResult result = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Accept", ACCEPT_BOTH)
                        .header("MCP-Protocol-Version", "2026-07-28")
                        .header("Mcp-Method", "tools/call")
                        .header("Mcp-Name", name)
                        .content(JSON.writeValueAsString(body)))
                .andReturn();
        assertThat(result.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode root = JSON.readTree(result.getResponse().getContentAsString());
        assertThat(root.has("result")).as(root.toString()).isTrue();
        return root.get("result");
    }

    private void createServiceAndTools() throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", "Form1 Modern Svc");
        service.put("shortName", "f1mod");
        service.put("urlPrefix", "http://127.0.0.1:" + upstreamPort + "/api");
        service.put("enabled", true);
        MvcResult created = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(service)))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString()).isEqualTo(200);
        String serviceId = JSON.readTree(created.getResponse().getContentAsString())
                .get("data").get("id").asString();

        createTool("sseAudio", serviceId, "/audio", Map.of("success", Map.of("type", "blob", "mode", "base64")));
        createTool("sseText", serviceId, "/text", Map.of("success", Map.of("type", "plainText")));
        createTool("sseUri", serviceId, "/image", Map.of("success", Map.of("type", "blob", "mode", "uri")));
        createTool("sseXml", serviceId, "/xml", Map.of("success", Map.of("type", "xml")));
        createTool("sseHtml", serviceId, "/html", Map.of("success", Map.of("type", "html")));
    }

    private void createTool(String name, String serviceId, String originPath, Map<String, Object> response)
            throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("httpMethod", "POST");
        tool.put("serviceId", serviceId);
        tool.put("originPath", originPath);
        tool.put("request", request);
        tool.put("response", response);
        MvcResult result = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(tool)))
                .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
    }

    /** Minimal SSE client; dev mode needs no Authorization header. */
    private static final class SseClient implements AutoCloseable {

        record Event(String name, String data) {
        }

        final HttpResponse<InputStream> response;
        final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        final int status;
        private final Thread reader;

        SseClient(String url) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("Accept", "text/event-stream")
                    .GET().build();
            this.response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
            this.status = response.statusCode();
            this.reader = new Thread(this::readLoop, "form1-call-sse-reader");
            this.reader.setDaemon(true);
            this.reader.start();
        }

        private void readLoop() {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                String eventName = "message";
                StringBuilder data = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (data.length() > 0) {
                            events.add(new Event(eventName, data.toString()));
                        }
                        eventName = "message";
                        data.setLength(0);
                    } else if (line.startsWith("event:")) {
                        eventName = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        String value = line.substring(5);
                        if (value.startsWith(" ")) {
                            value = value.substring(1);
                        }
                        if (data.length() > 0) {
                            data.append('\n');
                        }
                        data.append(value);
                    }
                }
            } catch (IOException ignored) {
                // connection closed
            }
        }

        Event await(long millis) throws InterruptedException {
            return events.poll(millis, TimeUnit.MILLISECONDS);
        }

        @Override
        public void close() {
            try {
                response.body().close();
            } catch (IOException ignored) {
                // best effort
            }
            reader.interrupt();
        }
    }
}
