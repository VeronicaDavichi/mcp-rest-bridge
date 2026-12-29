package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSession;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSessionRegistry;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 006 T-M10: three transport forms crossed with the five protocol revisions
 * (2024-11-05, 2025-03-26, 2025-06-18, 2025-11-25, 2026-07-28), plus the
 * remaining form-1 method-matrix cells (T-M8). Cells that the design marks as
 * unsupported must fail, not silently downgrade.
 */
class McpVersionMatrixIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";
    private static final List<String> FIVE_VERSIONS = List.of(
            "2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25", "2026-07-28");
    private static final List<String> FORM2_VERSIONS = List.of("2025-03-26", "2025-06-18", "2025-11-25");
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Autowired
    private SseSessionRegistry sseSessionRegistry;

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
    void form2NegotiatesFiveVersionsAndRejectsUnsupportedHeaders() throws Exception {
        for (String requested : FIVE_VERSIONS) {
            MvcResult init = legacy(legacyInitializeBody(requested));
            assertThat(init.getResponse().getStatus()).as("form2 initialize %s", requested).isEqualTo(200);
            String expected = FORM2_VERSIONS.contains(requested) ? requested : "2025-03-26";
            JsonNode result = body(init).get("result");
            assertThat(result.get("protocolVersion").asString()).as("negotiated for %s", requested)
                    .isEqualTo(expected);
            assertThat(init.getResponse().getHeader("X-MCP-Effective-Version"))
                    .as("effective for %s", requested)
                    .isEqualTo("2025-11-25".equals(expected) || "2025-06-18".equals(expected)
                            ? "2025-06-18" : "2025-03-26");
        }

        // Subsequent request header: the three supported form-2 revisions are
        // accepted and reflected in effective. 2024-11-05 is rejected as an
        // unsupported form-2 header; 2026-07-28 is a modern marker, so the
        // router sends it to form 3, where the missing _meta fails with -32602.
        for (String version : FIVE_VERSIONS) {
            MvcResult ping = legacy("{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"ping\"}",
                    "MCP-Protocol-Version", version);
            if (FORM2_VERSIONS.contains(version)) {
                assertThat(ping.getResponse().getStatus()).as("form2 header %s", version).isEqualTo(200);
                assertThat(body(ping).get("result").isEmpty()).isTrue();
                assertThat(ping.getResponse().getHeader("X-MCP-Effective-Version"))
                        .as("form2 header effective %s", version)
                        .isEqualTo("2025-03-26".equals(version) ? "2025-03-26" : "2025-06-18");
            } else {
                assertThat(ping.getResponse().getStatus()).as("form2 header %s", version).isEqualTo(400);
                assertThat(body(ping).get("error").get("code").asInt()).as("form2 header %s", version)
                        .isEqualTo(-32602);
                assertThat(body(ping).get("error").get("message").asString())
                        .as("form2 header %s rejection reason", version)
                        .contains("2026-07-28".equals(version)
                                ? "_meta is required" : "Unsupported MCP-Protocol-Version");
            }
        }
    }

    @Test
    void form3AcceptsOnly20260728AmongFiveVersions() throws Exception {
        for (String version : FIVE_VERSIONS) {
            MvcResult result = modernDiscover(version);
            if ("2026-07-28".equals(version)) {
                assertThat(result.getResponse().getStatus()).as("form3 discover %s", version).isEqualTo(200);
                JsonNode body = body(result).get("result");
                assertThat(body.get("supportedVersions").size()).isEqualTo(1);
                assertThat(body.get("supportedVersions").get(0).asString()).isEqualTo("2026-07-28");
                assertThat(body.get("resultType").asString()).isEqualTo("complete");
                assertThat(result.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");
            } else {
                assertThat(result.getResponse().getStatus()).as("form3 discover %s", version).isEqualTo(400);
                JsonNode error = body(result).get("error");
                assertThat(error.get("code").asInt()).as("form3 error code %s", version).isEqualTo(-32022);
                assertThat(error.get("data").get("supported").size()).isEqualTo(1);
                assertThat(error.get("data").get("supported").get(0).asString()).isEqualTo("2026-07-28");
            }
        }
    }

    @Test
    void form1Answers20241105ForEveryRequestedVersionAndCompletesMethodMatrix() throws Exception {
        try (SseClient sse = new SseClient(base() + "/sse")) {
            assertThat(sse.status).isEqualTo(200);
            SseClient.Event endpoint = sse.await(3000);
            assertThat(endpoint).isNotNull();
            assertThat(endpoint.name()).isEqualTo("endpoint");
            String sessionId = endpoint.data().substring("/messages?sessionId=".length());
            assertThat(sessionId).matches("[A-Za-z0-9_-]{32}");

            int id = 100;
            for (String requested : FIVE_VERSIONS) {
                assertThat(postMessage(sessionId, legacyInitializeBody(requested).replace("\"id\":1", "\"id\":" + id))
                        .statusCode()).isEqualTo(202);
                SseClient.Event event = sse.await(3000);
                assertThat(event).as("form1 initialize event for %s", requested).isNotNull();
                JsonNode init = JSON.readTree(event.data());
                assertThat(init.get("id").asInt()).isEqualTo(id);
                assertThat(init.get("result").get("protocolVersion").asString())
                        .as("form1 always 2024-11-05 (requested %s)", requested).isEqualTo("2024-11-05");
                assertThat(init.get("result").has("resultType")).isFalse();
                assertThat(init.get("result").has("ttlMs")).isFalse();
                id++;
            }

            assertThat(postMessage(sessionId, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"method\":\"ping\"}").statusCode()).isEqualTo(202);
            SseClient.Event ping = sse.await(3000);
            assertThat(ping).isNotNull();
            assertThat(JSON.readTree(ping.data()).get("result").isEmpty()).isTrue();
            id++;

            assertThat(postMessage(sessionId, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"method\":\"logging/setLevel\",\"params\":{\"level\":\"debug\"}}")
                    .statusCode()).isEqualTo(202);
            SseClient.Event logging = sse.await(3000);
            assertThat(logging).isNotNull();
            assertThat(JSON.readTree(logging.data()).get("result").isEmpty()).isTrue();
            id++;

            // Unknown request: HTTP 404 + -32601 (same as forms 2/3), stream stays usable.
            HttpResponse<String> unknown = postMessage(sessionId, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"method\":\"resources/list\"}");
            assertThat(unknown.statusCode()).isEqualTo(404);
            assertThat(JSON.readTree(unknown.body()).get("error").get("code").asInt()).isEqualTo(-32601);
            assertThat(sse.await(300)).isNull();
            id++;

            // Notifications: accepted 202, no SSE event. Includes cancellation (no in-flight id).
            for (String notification : List.of(
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/whatever\"}",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\","
                            + "\"params\":{\"requestId\":" + (id - 1) + ",\"reason\":\"matrix-noop\"}}")) {
                HttpResponse<String> notificationResponse = postMessage(sessionId, notification);
                assertThat(notificationResponse.statusCode()).isEqualTo(202);
                assertThat(notificationResponse.body()).isEmpty();
                assertThat(sse.await(300)).isNull();
            }

            assertThat(postMessage(sessionId, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"method\":\"tools/list\"}").statusCode()).isEqualTo(202);
            SseClient.Event tools = sse.await(3000);
            assertThat(tools).isNotNull();
            assertThat(JSON.readTree(tools.data()).get("result").get("tools").size()).isZero();
            id++;

            // server/discover is form-3 only; form 1 answers -32601 like any unknown method.
            HttpResponse<String> discover = postMessage(sessionId, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"method\":\"server/discover\"}");
            assertThat(discover.statusCode()).isEqualTo(404);
            assertThat(JSON.readTree(discover.body()).get("error").get("code").asInt()).isEqualTo(-32601);

            SseSession session = sseSessionRegistry.get(sessionId);
            assertThat(session).isNotNull();
            sseSessionRegistry.terminate(session, "test-complete");
        }
    }

    // ---- helpers -----------------------------------------------------------

    private String base() {
        return "http://localhost:" + port;
    }

    private static String legacyInitializeBody(String requestedVersion) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"" + requestedVersion + "\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"matrix-test\",\"version\":\"1\"}}}";
    }

    private MvcResult legacy(String body, String... headers) throws Exception {
        var builder = post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT_BOTH).content(body);
        for (int i = 0; i + 1 < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult modernDiscover(String version) throws Exception {
        String meta = "{\"io.modelcontextprotocol/protocolVersion\":\"" + version + "\","
                + "\"io.modelcontextprotocol/clientCapabilities\":{}}";
        String body = "{\"jsonrpc\":\"2.0\",\"id\":20,\"method\":\"server/discover\",\"params\":{\"_meta\":"
                + meta + "}}";
        return mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON)
                        .header("Accept", ACCEPT_BOTH)
                        .header("MCP-Protocol-Version", version)
                        .header("Mcp-Method", "server/discover")
                        .content(body))
                .andReturn();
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

    private static JsonNode body(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    /** Minimal SSE client for form-1 method cells; dev mode needs no Authorization. */
    private static final class SseClient implements AutoCloseable {

        record Event(String name, String data) {
        }

        final HttpResponse<InputStream> response;
        final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        final CountDownLatch closed = new CountDownLatch(1);
        final int status;
        private final Thread reader;

        SseClient(String url) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("Accept", "text/event-stream")
                    .GET().build();
            this.response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
            this.status = response.statusCode();
            this.reader = new Thread(this::readLoop, "matrix-sse-reader");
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
            } finally {
                closed.countDown();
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
