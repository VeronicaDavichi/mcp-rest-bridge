package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSessionRegistry;
import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Form-1 HTTP+SSE session, endpoint event, 202 semantics and A1 principal binding. */
class McpSseIntegrationTest extends AbstractJwtIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private SseSessionRegistry registry;

    @Test
    void sseEndpointA1BindingTenMismatchTerminationAndTtl() throws Exception {
        String root = loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
        String keyA = createKey(root, "sse-a");
        String keyB = createKey(root, "sse-b");

        try (SseClient sse = new SseClient(base() + "/sse", keyA)) {
            assertThat(sse.status).isEqualTo(200);
            assertThat(sse.response.headers().firstValue("Content-Type").orElse(""))
                    .contains("text/event-stream");
            assertThat(sse.response.headers().firstValue("X-Accel-Buffering")).contains("no");
            assertThat(sse.response.headers().firstValue("Cache-Control").orElse("")).contains("no-cache");

            SseClient.Event endpoint = sse.await(3000);
            assertThat(endpoint).isNotNull();
            assertThat(endpoint.name()).isEqualTo("endpoint");
            assertThat(endpoint.data()).startsWith("/messages?sessionId=");
            String sessionId = endpoint.data().substring("/messages?sessionId=".length());
            assertThat(sessionId).matches("[A-Za-z0-9_-]{32}");
            String redisKey = "mcp:session:" + sessionId;
            assertThat(redis.hasKey(redisKey)).isTrue();
            assertThat(redis.getExpire(redisKey)).isBetween(1700L, 1800L);

            // A1: another valid api-key cannot inject into this stream (404, no SSE event).
            HttpResponse<String> mismatch = postMessage(sessionId, keyB, ping(101));
            assertThat(mismatch.statusCode()).isEqualTo(404);
            assertThat(JSON.readTree(mismatch.body()).get("error").get("code").asInt()).isEqualTo(-32004);
            assertThat(sse.await(400)).isNull();

            // initialize: form 1 always negotiates 2024-11-05 and answers over SSE.
            assertThat(postMessage(sessionId, keyA, initialize(1)).statusCode()).isEqualTo(202);
            SseClient.Event initEvent = sse.await(3000);
            assertThat(initEvent).isNotNull();
            assertThat(initEvent.name()).isEqualTo("message");
            JsonNode init = JSON.readTree(initEvent.data());
            assertThat(init.get("id").asInt()).isEqualTo(1);
            assertThat(init.get("result").get("protocolVersion").asString()).isEqualTo("2024-11-05");
            assertThat(init.get("result").get("capabilities").has("tools")).isFalse();
            assertThat(init.get("result").get("capabilities").has("logging")).isTrue();
            assertThat(init.get("result").get("serverInfo").get("name").asString())
                    .isEqualTo("mcp-rest-bridge");
            assertThat(init.get("result").has("resultType")).isFalse();

            // notifications are accepted with 202 and produce no SSE message.
            HttpResponse<String> initialized = postMessage(sessionId, keyA,
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            assertThat(initialized.statusCode()).isEqualTo(202);
            assertThat(initialized.body()).isEmpty();
            assertThat(sse.await(300)).isNull();

            assertThat(postMessage(sessionId, keyA, toolsList(2)).statusCode()).isEqualTo(202);
            SseClient.Event listEvent = sse.await(3000);
            assertThat(JSON.readTree(listEvent.data()).get("result").get("tools").size()).isZero();
            assertThat(postMessage(sessionId, keyA, ping(3)).statusCode()).isEqualTo(202);
            SseClient.Event pingEvent = sse.await(3000);
            assertThat(JSON.readTree(pingEvent.data()).get("result").isEmpty()).isTrue();
            assertThat(redis.getExpire(redisKey)).isBetween(1700L, 1800L);

            // Three mismatches do not terminate the session; a matching request resets the streak.
            for (int i = 0; i < 3; i++) {
                assertThat(postMessage(sessionId, keyB, ping(200 + i)).statusCode()).isEqualTo(404);
            }
            assertThat(sse.await(300)).isNull();
            assertThat(postMessage(sessionId, keyA, ping(4)).statusCode()).isEqualTo(202);
            assertThat(sse.await(3000)).isNotNull();

            // Nine mismatches in a row still do not terminate; success resets again.
            for (int i = 0; i < 9; i++) {
                assertThat(postMessage(sessionId, keyB, ping(300 + i)).statusCode()).isEqualTo(404);
            }
            assertThat(sse.closed.getCount()).isEqualTo(1);
            assertThat(postMessage(sessionId, keyA, ping(5)).statusCode()).isEqualTo(202);
            assertThat(sse.await(3000)).isNotNull();

            // The 10th consecutive mismatch terminates the session and closes the stream.
            for (int i = 0; i < 10; i++) {
                HttpResponse<String> rejected = postMessage(sessionId, keyB, ping(400 + i));
                assertThat(rejected.statusCode()).isEqualTo(404);
                assertThat(JSON.readTree(rejected.body()).get("error").get("code").asInt())
                        .isEqualTo(-32004);
            }
            assertThat(sse.closed.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(postMessage(sessionId, keyA, ping(6)).statusCode()).isEqualTo(404);
            assertThat(registry.size()).isZero();
            assertThat(redis.hasKey(redisKey)).isFalse();
            assertThat(sse.events).isEmpty();
        }
    }

    private String base() {
        return "http://localhost:" + port;
    }

    private HttpResponse<String> postMessage(String sessionId, String apiKey, String body)
            throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(base() + "/messages?sessionId=" + sessionId))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String ping(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}";
    }

    private static String toolsList(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/list\"}";
    }

    private static String initialize(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"sse-test\",\"version\":\"1\"}}}";
    }

    private String createKey(String rootToken, String name) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        MvcResult result = mockMvc.perform(post("/api/v1/access/api-keys")
                        .header("Authorization", "Bearer " + rootToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(payload)))
                .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).get("data").get("token").asString();
    }

    /** Minimal SSE client: parses event/data lines on a background reader thread. */
    private static final class SseClient implements AutoCloseable {

        record Event(String name, String data) {
        }

        final HttpResponse<InputStream> response;
        final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        final CountDownLatch closed = new CountDownLatch(1);
        final int status;
        private final Thread reader;

        SseClient(String url, String apiKey) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Accept", "text/event-stream")
                    .GET().build();
            this.response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
            this.status = response.statusCode();
            this.reader = new Thread(this::readLoop, "sse-test-reader");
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
