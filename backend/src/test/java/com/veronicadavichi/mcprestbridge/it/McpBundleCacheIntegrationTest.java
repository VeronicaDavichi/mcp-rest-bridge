package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpBundleManager;
import com.veronicadavichi.mcprestbridge.mcp.runtime.TenantMcpBundle;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 007 RT2: cached bundles are refreshed after committed service/tool/config
 * writes, while a form-1 session keeps the snapshot it took at GET /sse.
 */
class McpBundleCacheIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Autowired
    private McpBundleManager bundleManager;

    @Autowired
    private SseSessionRegistry sseSessionRegistry;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void clean() {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_config");
        jdbc().update("DELETE FROM mcp_negotiated_version");
        jdbc().update("DELETE FROM mcp_session");
        jdbc().update("DELETE FROM mcp_operation_log");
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
    void serviceAndToolWritesRefreshTheCachedBundle() throws Exception {
        List<Map<String, Object>> auth = new ArrayList<>();
        auth.add(authParam(null, "HEADER", "X-Svc", "svcKey", null, "dynamic svc key"));
        String serviceId = createService("Cache Svc", "cache", auth);
        String alphaId = createTool("alpha", serviceId, "alpha tool");
        String betaId = createTool("beta", serviceId, "beta tool");

        // First listing populates the cache; the schema contains the dynamic service auth param.
        JsonNode listed = toolsList();
        assertThat(toolNames(listed)).containsExactly("alpha", "beta");
        JsonNode alphaSchema = schemaOf(listed, "alpha");
        assertThat(alphaSchema.get("properties").has("svcKey")).isTrue();
        assertThat(textValues(alphaSchema.get("required"))).contains("svcKey");

        // Tool update: description change must be visible to the next request.
        int betaVersion = toolVersion(betaId);
        Map<String, Object> betaUpdate = new LinkedHashMap<>();
        betaUpdate.put("name", "beta");
        betaUpdate.put("description", "beta v2");
        betaUpdate.put("httpMethod", "POST");
        betaUpdate.put("serviceId", serviceId);
        betaUpdate.put("originPath", "/beta");
        betaUpdate.put("request", emptyRequest());
        betaUpdate.put("response", Map.of("success", Map.of("type", "json")));
        betaUpdate.put("version", betaVersion);
        MvcResult updated = mockMvc.perform(put("/api/v1/tools/{id}", betaId)
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(betaUpdate)))
                .andReturn();
        assertThat(updated.getResponse().getStatus())
                .as(updated.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode afterUpdate = toolsList();
        assertThat(toolNames(afterUpdate)).containsExactly("alpha", "beta");
        JsonNode betaDefinition = findTool(afterUpdate, "beta");
        assertThat(betaDefinition.get("description").asString()).isEqualTo("beta v2");

        // Tool status toggle: disabling hides the tool, re-enabling brings it back.
        assertThat(patchStatus("/api/v1/tools/" + betaId + "/status", "{\"enabled\":false}").getResponse().getStatus())
                .isEqualTo(200);
        assertThat(toolNames(toolsList())).containsExactly("alpha");
        assertThat(patchStatus("/api/v1/tools/" + betaId + "/status", "{\"enabled\":true}").getResponse().getStatus())
                .isEqualTo(200);
        assertThat(toolNames(toolsList())).containsExactly("alpha", "beta");

        // Service update: replace the dynamic auth param with a fixed one -> schema changes.
        Map<String, Object> serviceUpdate = new LinkedHashMap<>();
        serviceUpdate.put("name", "Cache Svc");
        serviceUpdate.put("shortName", "cache");
        serviceUpdate.put("urlPrefix", "http://127.0.0.1:9/api");
        serviceUpdate.put("enabled", true);
        serviceUpdate.put("tagIds", List.of());
        serviceUpdate.put("version", 0);
        List<Map<String, Object>> fixedAuth = new ArrayList<>();
        fixedAuth.add(fixedAuthParam(null, "HEADER", "X-Svc-Fixed", "svcFixed", "fixed-value"));
        serviceUpdate.put("authParams", fixedAuth);
        MvcResult serviceUpdated = mockMvc.perform(put("/api/v1/services/{id}", serviceId)
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(serviceUpdate)))
                .andReturn();
        assertThat(serviceUpdated.getResponse().getStatus())
                .as(serviceUpdated.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode afterServiceUpdate = toolsList();
        JsonNode newAlphaSchema = schemaOf(afterServiceUpdate, "alpha");
        assertThat(newAlphaSchema.get("properties").has("svcKey")).isFalse();
        assertThat(newAlphaSchema.get("properties").has("svcFixed")).isFalse();
        assertThat(textValues(newAlphaSchema.get("required"))).doesNotContain("svcKey");

        // Service status: disable hides all its tools, re-enable shows them again.
        assertThat(patchStatus("/api/v1/services/" + serviceId + "/status", "{\"enabled\":false}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(toolNames(toolsList())).isEmpty();
        assertThat(patchStatus("/api/v1/services/" + serviceId + "/status", "{\"enabled\":true}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(toolNames(toolsList())).containsExactly("alpha", "beta");

        // Tool delete and service delete also invalidate.
        int alphaVersion = toolVersion(alphaId);
        assertThat(mockMvc.perform(delete("/api/v1/tools/{id}", alphaId).param("version", String.valueOf(alphaVersion)))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(toolNames(toolsList())).containsExactly("beta");
        int serviceVersion = serviceVersion(serviceId);
        assertThat(mockMvc.perform(delete("/api/v1/services/{id}", serviceId)
                        .param("version", String.valueOf(serviceVersion)))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(toolNames(toolsList())).isEmpty();
    }

    @Test
    void form1SessionKeepsItsSnapshotWhileNewRequestsUseTheRefreshedBundle() throws Exception {
        String serviceId = createService("Snapshot Svc", "snap", List.of());
        createTool("alpha", serviceId, "alpha tool");

        try (SseClient first = new SseClient(base() + "/sse")) {
            SseClient.Event endpoint = first.await(3000);
            assertThat(endpoint).isNotNull();
            String firstSession = endpoint.data().substring("/messages?sessionId=".length());

            assertThat(postMessage(firstSession, initialize(1)).statusCode()).isEqualTo(202);
            assertThat(first.await(3000)).isNotNull();
            assertThat(postMessage(firstSession, toolsListBody(2)).statusCode()).isEqualTo(202);
            SseClient.Event firstList = first.await(3000);
            assertThat(firstList).isNotNull();
            assertThat(toolNames(JSON.readTree(firstList.data()).get("result"))).containsExactly("alpha");

            // A committed tool write invalidates the cache for new requests.
            createTool("beta", serviceId, "beta tool");
            assertThat(toolNames(toolsList())).containsExactly("alpha", "beta");

            // The existing form-1 session is pinned to the snapshot from GET /sse.
            assertThat(postMessage(firstSession, toolsListBody(3)).statusCode()).isEqualTo(202);
            SseClient.Event pinned = first.await(3000);
            assertThat(pinned).isNotNull();
            assertThat(toolNames(JSON.readTree(pinned.data()).get("result")))
                    .as("old form-1 session keeps its snapshot").containsExactly("alpha");

            // A new form-1 session takes the refreshed bundle.
            try (SseClient second = new SseClient(base() + "/sse")) {
                SseClient.Event secondEndpoint = second.await(3000);
                assertThat(secondEndpoint).isNotNull();
                String secondSession = secondEndpoint.data().substring("/messages?sessionId=".length());
                assertThat(postMessage(secondSession, toolsListBody(4)).statusCode()).isEqualTo(202);
                SseClient.Event secondList = second.await(3000);
                assertThat(secondList).isNotNull();
                assertThat(toolNames(JSON.readTree(secondList.data()).get("result")))
                        .containsExactly("alpha", "beta");
                SseSession session = sseSessionRegistry.get(secondSession);
                assertThat(session).isNotNull();
                sseSessionRegistry.terminate(session, "test-complete");
                assertThat(second.await(300)).isNull();
            }
            SseSession session = sseSessionRegistry.get(firstSession);
            assertThat(session).isNotNull();
            sseSessionRegistry.terminate(session, "test-complete");
            assertThat(first.await(300)).isNull();
        }
    }

    @Test
    void fileInterfaceConfigWriteInvalidatesEveryTenantBundle() throws Exception {
        String serviceId = createService("Config Svc", "cfg", List.of());
        createTool("alpha", serviceId, "alpha tool");
        assertThat(toolNames(toolsList())).containsExactly("alpha");

        TenantMcpBundle before = bundleManager.get(1L);
        assertThat(bundleManager.get(1L)).isSameAs(before);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", "mcp.file_interface_enabled");
        item.put("value", false);
        item.put("scope", "GLOBAL");
        MvcResult response = mockMvc.perform(put("/api/v1/configs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("items", List.of(item)))))
                .andReturn();
        assertThat(response.getResponse().getStatus())
                .as(response.getResponse().getContentAsString()).isEqualTo(200);

        TenantMcpBundle after = bundleManager.get(1L);
        assertThat(after).as("GLOBAL file-interface write clears all cached bundles")
                .isNotSameAs(before);
        assertThat(toolNames(toolsList())).containsExactly("alpha");
        // Restore the default so the shared dev context is left clean.
        item.put("value", true);
        mockMvc.perform(put("/api/v1/configs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("items", List.of(item)))));
    }

    // ---- helpers -----------------------------------------------------------

    private String base() {
        return "http://localhost:" + port;
    }

    private String createService(String name, String shortName, List<Map<String, Object>> authParams)
            throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", name);
        service.put("shortName", shortName);
        service.put("urlPrefix", "http://127.0.0.1:9/api");
        service.put("enabled", true);
        if (!authParams.isEmpty()) {
            service.put("authParams", authParams);
        }
        MvcResult created = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(service)))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString()).isEqualTo(200);
        return JSON.readTree(created.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private String createTool(String name, String serviceId, String description) throws Exception {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("httpMethod", "POST");
        tool.put("serviceId", serviceId);
        tool.put("originPath", "/" + name);
        tool.put("request", emptyRequest());
        tool.put("response", Map.of("success", Map.of("type", "json")));
        MvcResult created = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(tool)))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString()).isEqualTo(200);
        return JSON.readTree(created.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private static Map<String, Object> emptyRequest() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        return request;
    }

    private static Map<String, Object> authParam(
            String id, String location, String originName, String mcpName, String value, String description) {
        Map<String, Object> param = new LinkedHashMap<>();
        if (id != null) {
            param.put("id", id);
        }
        param.put("location", location);
        param.put("originName", originName);
        param.put("mcpName", mcpName);
        param.put("value", value);
        param.put("sensitive", true);
        param.put("relation", "AND");
        param.put("description", description);
        return param;
    }

    private static Map<String, Object> fixedAuthParam(
            String id, String location, String originName, String mcpName, String value) {
        return authParam(id, location, originName, mcpName, value, "fixed auth");
    }

    private JsonNode toolsList() throws Exception {
        MvcResult result = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return JSON.readTree(result.getResponse().getContentAsString()).get("result");
    }

    private MvcResult patchStatus(String path, String body) throws Exception {
        return mockMvc.perform(patch(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    private int toolVersion(String toolId) {
        return jdbc().queryForObject("SELECT version FROM mcp_tool WHERE id = ?", Integer.class, Long.parseLong(toolId));
    }

    private int serviceVersion(String serviceId) {
        return jdbc().queryForObject(
                "SELECT version FROM mcp_service WHERE id = ?", Integer.class, Long.parseLong(serviceId));
    }

    private static List<String> toolNames(JsonNode result) {
        List<String> names = new ArrayList<>();
        for (JsonNode tool : result.get("tools")) {
            names.add(tool.get("name").asString());
        }
        return names;
    }

    private static JsonNode findTool(JsonNode result, String name) {
        for (JsonNode tool : result.get("tools")) {
            if (name.equals(tool.get("name").asString())) {
                return tool;
            }
        }
        throw new AssertionError("tool not found: " + name);
    }

    private static JsonNode schemaOf(JsonNode result, String name) {
        return findTool(result, name).get("inputSchema");
    }

    private static List<String> textValues(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : array) {
            values.add(node.asString());
        }
        return values;
    }

    private static String initialize(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"bundle-cache-test\",\"version\":\"1\"}}}";
    }

    private static String toolsListBody(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/list\"}";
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
            this.reader = new Thread(this::readLoop, "bundle-cache-sse-reader");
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
