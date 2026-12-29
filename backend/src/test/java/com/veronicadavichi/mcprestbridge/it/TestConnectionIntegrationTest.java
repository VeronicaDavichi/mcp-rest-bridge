package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class TestConnectionIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private HttpServer server;
    private ExecutorService serverExecutor;
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private final AtomicReference<String> lastAuthHeader = new AtomicReference<>();
    private final AtomicReference<String> lastCookie = new AtomicReference<>();
    private final AtomicInteger echoHits = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_operation_log");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo", exchange -> {
            echoHits.incrementAndGet();
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            lastAuthHeader.set(exchange.getRequestHeaders().getFirst("X-Test"));
            lastCookie.set(exchange.getRequestHeaders().getFirst("Cookie"));
            respond(exchange, 200, "x".repeat(5000));
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/echo");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/fail", exchange -> respond(exchange, 500, "boom"));
        server.createContext("/nocontent", exchange -> {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(6000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                exchange.close();
                return;
            }
            respond(exchange, 200, "late");
        });
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            serverExecutor = null;
        }
    }

    @Test
    void injectsHeaderCookieQuerySkipsDynamicAndBodyAndCapsPreview() throws Exception {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        List<Map<String, Object>> auth = new ArrayList<>();
        auth.add(authParam("HEADER", "X-Test", "header-value"));
        auth.add(authParam("COOKIE", "sid", "cookie-value"));
        auth.add(authParam("QUERY", "q", "hello world"));
        auth.add(authParam("QUERY", "dyn", null));
        auth.add(authParam("BODY_JSON", "ignored", "body-value"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("urlPrefix", base);
        body.put("testPath", "/echo?x=1");
        body.put("authParams", auth);

        MvcResult result = mockMvc.perform(post("/api/v1/services/test-connection")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andExpect(jsonPath("$.data.reachable").value(true))
                .andExpect(jsonPath("$.data.statusCode").value(200))
                .andExpect(jsonPath("$.data.error").isEmpty())
                .andReturn();
        JsonNode data = JSON.readTree(result.getResponse().getContentAsString()).get("data");
        assertThat(data.get("bodyPreview").asString()).hasSize(4096);
        assertThat(data.get("durationMs").asLong()).isNotNegative();
        assertThat(lastAuthHeader.get()).isEqualTo("header-value");
        assertThat(lastCookie.get()).isEqualTo("sid=cookie-value");
        assertThat(lastQuery.get()).isEqualTo("x=1&q=hello%20world");
    }

    @Test
    void resolvesMaskFromSavedServiceAndRejectsUnresolvableMask() throws Exception {
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("name", "Saved for test");
        create.put("shortName", "saved");
        create.put("urlPrefix", "http://127.0.0.1:" + server.getAddress().getPort());
        create.put("authParams", List.of(fullAuthParam("apiKey", "stored-secret")));
        MvcResult created = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(create)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode serviceData = JSON.readTree(created.getResponse().getContentAsString()).get("data");
        String serviceId = serviceData.get("id").asString();
        String paramId = serviceData.get("authParams").get(0).get("id").asString();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("urlPrefix", "http://127.0.0.1:" + server.getAddress().getPort());
        body.put("testPath", "/echo");
        body.put("serviceId", serviceId);
        List<Map<String, Object>> auth = new ArrayList<>();
        auth.add(authParam("HEADER", "X-Test", "***"));
        auth.get(0).put("id", paramId);
        auth.get(0).put("mcpName", "apiKey");
        body.put("authParams", auth);
        mockMvc.perform(post("/api/v1/services/test-connection")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reachable").value(true))
                .andExpect(jsonPath("$.data.statusCode").value(200));
        assertThat(lastAuthHeader.get()).isEqualTo("stored-secret");

        Map<String, Object> unresolved = new LinkedHashMap<>(body);
        unresolved.remove("serviceId");
        mockMvc.perform(post("/api/v1/services/test-connection")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(unresolved)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("authParams[0].value"));
    }

    @Test
    void doesNotFollowRedirectsAndTreatsHttpErrorsAndNoContentAsReachable() throws Exception {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        int hitsBefore = echoHits.get();
        postTestPath(base, "/redirect")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reachable").value(true))
                .andExpect(jsonPath("$.data.statusCode").value(302));
        assertThat(echoHits.get()).isEqualTo(hitsBefore);

        postTestPath(base, "/fail")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reachable").value(true))
                .andExpect(jsonPath("$.data.statusCode").value(500));
        postTestPath(base, "/nocontent")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reachable").value(true))
                .andExpect(jsonPath("$.data.statusCode").value(204))
                .andExpect(jsonPath("$.data.bodyPreview").value(""));
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_operation_log", Integer.class))
                .isZero();
    }

    @Test
    void classifiesTimeoutConnectionRefusedAndDnsFailures() throws Exception {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        postTestPath(base, "/slow")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reachable").value(false))
                .andExpect(jsonPath("$.data.statusCode").isEmpty())
                .andExpect(jsonPath("$.data.bodyPreview").isEmpty())
                .andExpect(jsonPath("$.data.error.kind").value("TIMEOUT"));

        int freePort;
        try (ServerSocket socket = new ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }
        postTestPath("http://127.0.0.1:" + freePort, "/echo")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reachable").value(false))
                .andExpect(jsonPath("$.data.error.kind").value("CONNECT"));

        postTestPath("http://does-not-exist.invalid", "/")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reachable").value(false))
                .andExpect(jsonPath("$.data.error.kind").value("DNS"));
    }

    @Test
    void validatesUrlTestPathAndMaskSyntax() throws Exception {
        mockMvc.perform(post("/api/v1/services/test-connection")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"urlPrefix\":\"ftp://example.test\",\"testPath\":\"echo\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("testPath"))
                .andExpect(jsonPath("$.data.errors[1].field").value("urlPrefix"));
    }

    private org.springframework.test.web.servlet.ResultActions postTestPath(String base, String path)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("urlPrefix", base);
        body.put("testPath", path);
        return mockMvc.perform(post("/api/v1/services/test-connection")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(body)));
    }

    private static Map<String, Object> authParam(String location, String originName, String value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("location", location);
        row.put("originName", originName);
        row.put("value", value);
        return row;
    }

    private static Map<String, Object> fullAuthParam(String mcpName, String value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("location", "HEADER");
        row.put("originName", "X-Key");
        row.put("mcpName", mcpName);
        row.put("description", "key");
        row.put("value", value);
        row.put("sensitive", true);
        row.put("relation", "AND");
        return row;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
