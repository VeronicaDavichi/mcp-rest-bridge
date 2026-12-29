package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpCancellationRegistry;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 006 T-M8 / 007 T-RT7: notifications/cancelled for in-flight form-1 and
 * form-2 tools/call, plus the contract that initialize is never cancellable
 * and that a pre-cancelled call never reaches the upstream.
 */
class McpCancellationIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";

    private static HttpServer upstream;
    private static int upstreamPort;
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static volatile CountDownLatch entered = new CountDownLatch(1);
    private static volatile CountDownLatch release = new CountDownLatch(1);

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Autowired
    private AuditBatchWriter auditBatchWriter;

    @Autowired
    private McpCancellationRegistry cancellationRegistry;

    @Autowired
    private SseSessionRegistry sseSessionRegistry;

    @BeforeAll
    static void startUpstream() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/slow", exchange -> {
            exchange.getRequestBody().readAllBytes();
            CALLS.incrementAndGet();
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            try {
                byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            } catch (IOException ignored) {
                // Client may have aborted the request after cancellation.
            } finally {
                exchange.close();
            }
        });
        upstream.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "mcp-cancel-upstream");
            thread.setDaemon(true);
            return thread;
        }));
        upstream.start();
        upstreamPort = upstream.getAddress().getPort();
    }

    @AfterAll
    static void stopUpstream() {
        release.countDown();
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    @BeforeEach
    void clean() {
        auditBatchWriter.flushNow();
        CALLS.set(0);
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_session");
        jdbc().update("DELETE FROM mcp_operation_log");
    }

    @AfterEach
    void clearCancellationMarks() {
        auditBatchWriter.flushNow();
        release.countDown();
        for (long id : new long[]{7100, 7101, 7200, 7201, 7300, 7400, 7500, 7600, 7700, 7800}) {
            cancellationRegistry.clear(null, JSON.valueToTree(id));
            cancellationRegistry.clear(0L, JSON.valueToTree(id));
        }
    }

    @Test
    void form2InFlightToolCallIsCancelledWithoutResponseOrUpstreamResult() throws Exception {
        createSlowTool("cancelForm2");
        long startedMs = System.currentTimeMillis();
        CompletableFuture<HttpResponse<String>> inFlight = HTTP.sendAsync(
                mcpPost(toolsCall(7400, "cancelForm2")), HttpResponse.BodyHandlers.ofString());

        assertThat(entered.await(5, TimeUnit.SECONDS)).as("upstream must have been reached").isTrue();
        assertThat(CALLS.get()).isEqualTo(1);

        HttpResponse<String> cancel = send(mcpPost(cancelNotification(7400)));
        assertThat(cancel.statusCode()).isEqualTo(202);
        assertThat(cancel.body()).isEmpty();

        HttpResponse<String> callResponse = inFlight.get(5, TimeUnit.SECONDS);
        long elapsedMs = System.currentTimeMillis() - startedMs;
        assertThat(callResponse.statusCode()).as("cancelled form-2 call gets 202, not a result")
                .isEqualTo(202);
        assertThat(callResponse.body()).isEmpty();
        assertThat(elapsedMs).as("must finish before the 10s upstream latch could release")
                .isLessThan(4000L);
        assertThat(cancellationRegistry.isInFlight(null, JSON.valueToTree(7400))).isFalse();
        assertThat(cancellationRegistry.isInFlight(0L, JSON.valueToTree(7400))).isFalse();

        auditBatchWriter.flushNow();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOLS_CALL'"
                        + " AND target_name = 'cancelForm2' AND result = 'FAIL'", Integer.class))
                .as("cancelled call is audited as FAIL").isEqualTo(1);
    }

    @Test
    void form1InFlightToolCallIsCancelledAndLeavesStreamWithoutMessage() throws Exception {
        createSlowTool("cancelForm1");
        try (SseClient sse = new SseClient(base() + "/sse")) {
            SseClient.Event endpoint = sse.await(3000);
            assertThat(endpoint).isNotNull();
            String sessionId = endpoint.data().substring("/messages?sessionId=".length());

            // A cancellation notification for the initialize request id must not
            // affect initialize: it is not cancellable on any form.
            assertThat(postMessage(sessionId, cancelNotification(7500)).statusCode()).isEqualTo(202);
            assertThat(postMessage(sessionId, initialize(7500)).statusCode()).isEqualTo(202);
            SseClient.Event init = sse.await(3000);
            assertThat(init).as("initialize still answers after a cancellation mark").isNotNull();
            JsonNode initBody = JSON.readTree(init.data());
            assertThat(initBody.get("id").asInt()).isEqualTo(7500);
            assertThat(initBody.get("result").get("protocolVersion").asString()).isEqualTo("2024-11-05");

            long startedMs = System.currentTimeMillis();
            CompletableFuture<HttpResponse<String>> inFlight = HTTP.sendAsync(
                    messagePost(sessionId, toolsCall(7501, "cancelForm1")),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(entered.await(5, TimeUnit.SECONDS)).as("upstream must have been reached").isTrue();

            HttpResponse<String> cancel = postMessage(sessionId, cancelNotification(7501));
            assertThat(cancel.statusCode()).isEqualTo(202);
            assertThat(cancel.body()).isEmpty();

            HttpResponse<String> callResponse = inFlight.get(5, TimeUnit.SECONDS);
            long elapsedMs = System.currentTimeMillis() - startedMs;
            assertThat(callResponse.statusCode()).isEqualTo(202);
            assertThat(callResponse.body()).isEmpty();
            assertThat(elapsedMs).isLessThan(4000L);
            assertThat(sse.await(500)).as("cancelled call must not write an SSE message").isNull();

            // The stream is still alive and serves later requests normally.
            assertThat(postMessage(sessionId, ping(7502)).statusCode()).isEqualTo(202);
            SseClient.Event ping = sse.await(3000);
            assertThat(ping).isNotNull();
            assertThat(JSON.readTree(ping.data()).get("id").asInt()).isEqualTo(7502);
            assertThat(JSON.readTree(ping.data()).get("result").isEmpty()).isTrue();

            SseSession session = sseSessionRegistry.get(sessionId);
            assertThat(session).isNotNull();
            sseSessionRegistry.terminate(session, "test-complete");
        }
    }

    @Test
    void initializeIsNotCancellableAndPreCancelledCallNeverReachesUpstream() throws Exception {
        createSlowTool("cancelForm2");
        release.countDown();

        // Form 2: mark the initialize request id cancelled first; initialize
        // still returns its normal result (initialize is never registered/cancelled).
        assertThat(send(mcpPost(cancelNotification(7600))).statusCode()).isEqualTo(202);
        HttpResponse<String> init = send(mcpPost(initialize(7600)));
        assertThat(init.statusCode()).isEqualTo(200);
        JsonNode initBody = JSON.readTree(init.body());
        assertThat(initBody.get("id").asInt()).isEqualTo(7600);
        assertThat(initBody.get("result").get("protocolVersion").asString()).isEqualTo("2025-03-26");

        // A pre-cancelled tools/call is rejected before any upstream request.
        assertThat(send(mcpPost(cancelNotification(7700))).statusCode()).isEqualTo(202);
        HttpResponse<String> preCancelled = send(mcpPost(toolsCall(7700, "cancelForm2")));
        assertThat(preCancelled.statusCode()).isEqualTo(202);
        assertThat(preCancelled.body()).isEmpty();
        assertThat(CALLS.get()).as("pre-cancelled call must not reach upstream").isZero();
        assertThat(entered.getCount()).isEqualTo(1);

        // A later, uncancelled call with a fresh id still works.
        HttpResponse<String> ok = send(mcpPost(toolsCall(7701, "cancelForm2")));
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(JSON.readTree(ok.body()).get("result").get("isError").asBoolean()).isFalse();

        // Cancellation for an unknown/completed id is a 202 no-op.
        HttpResponse<String> noop = send(mcpPost(cancelNotification(7800)));
        assertThat(noop.statusCode()).isEqualTo(202);
        assertThat(noop.body()).isEmpty();
    }

    // ---- helpers -----------------------------------------------------------

    private String base() {
        return "http://localhost:" + port;
    }

    private void createSlowTool(String name) throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", "Cancel Svc " + name);
        service.put("shortName", "c" + Math.abs(name.hashCode() % 100000));
        service.put("urlPrefix", "http://127.0.0.1:" + upstreamPort + "/api");
        service.put("enabled", true);
        MvcResult created = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(service)))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString()).isEqualTo(200);
        String serviceId = JSON.readTree(created.getResponse().getContentAsString())
                .get("data").get("id").asString();

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("httpMethod", "POST");
        tool.put("serviceId", serviceId);
        tool.put("originPath", "/slow");
        tool.put("request", request);
        tool.put("response", Map.of("success", Map.of("type", "json")));
        MvcResult toolCreated = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(tool)))
                .andReturn();
        assertThat(toolCreated.getResponse().getStatus())
                .as(toolCreated.getResponse().getContentAsString()).isEqualTo(200);
    }

    private static String initialize(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"cancel-test\",\"version\":\"1\"}}}";
    }

    private static String toolsCall(int id, String name) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + name + "\",\"arguments\":{}}}";
    }

    private static String ping(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}";
    }

    private static String cancelNotification(int requestId) {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\","
                + "\"params\":{\"requestId\":" + requestId + ",\"reason\":\"test-cancel\"}}";
    }

    private HttpRequest mcpPost(String body) {
        return HttpRequest.newBuilder(URI.create(base() + "/mcp"))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("Accept", ACCEPT_BOTH)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private HttpRequest messagePost(String sessionId, String body) {
        return HttpRequest.newBuilder(URI.create(base() + "/messages?sessionId=" + sessionId))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("Accept", ACCEPT_BOTH)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postMessage(String sessionId, String body) throws Exception {
        return send(messagePost(sessionId, body));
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
            this.reader = new Thread(this::readLoop, "cancel-sse-reader");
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
