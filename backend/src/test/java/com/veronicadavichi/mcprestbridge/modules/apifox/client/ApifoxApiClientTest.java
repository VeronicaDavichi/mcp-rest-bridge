package com.veronicadavichi.mcprestbridge.modules.apifox.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.modules.apifox.client.ApifoxApiException.Kind;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxModuleView;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxProjectView;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ApifoxApiClientTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String TOKEN = "apifox-test-token-never-logged";

    private HttpServer server;
    private ExecutorService serverExecutor;
    private volatile int responseStatus;
    private volatile byte[] responseBody;
    private volatile String responseContentType;
    private volatile String responseLocation;
    private volatile long latencyMs;
    private final AtomicReference<String> method = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> apiVersion = new AtomicReference<>();
    private final AtomicReference<String> userAgent = new AtomicReference<>();
    private final AtomicReference<String> projectId = new AtomicReference<>();
    private final AtomicReference<String> branchId = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        responseStatus = 200;
        responseBody = "{\"success\":true,\"data\":[]}".getBytes(StandardCharsets.UTF_8);
        responseContentType = "application/json";
        responseLocation = null;
        latencyMs = 0;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        method.set(exchange.getRequestMethod());
        path.set(exchange.getRequestURI().getPath());
        authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        apiVersion.set(exchange.getRequestHeaders().getFirst("X-Apifox-Api-Version"));
        userAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
        projectId.set(exchange.getRequestHeaders().getFirst("X-Project-Id"));
        branchId.set(exchange.getRequestHeaders().getFirst("X-Branch-Id"));
        requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        if (latencyMs > 0) {
            try {
                Thread.sleep(latencyMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                exchange.close();
                return;
            }
        }
        if (responseContentType != null) {
            exchange.getResponseHeaders().add("Content-Type", responseContentType);
        }
        if (responseLocation != null) {
            exchange.getResponseHeaders().add("Location", responseLocation);
        }
        exchange.sendResponseHeaders(responseStatus, responseBody.length);
        exchange.getResponseBody().write(responseBody);
        exchange.close();
    }

    private ApifoxApiClient client() {
        return new ApifoxApiClient("http://127.0.0.1:" + server.getAddress().getPort(), 5000);
    }

    private void respond(int status, String body) {
        responseStatus = status;
        responseBody = body.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void listsProjectsWithFixedHeadersAndParsesMinimalFields() {
        respond(200, """
                {"success":true,"data":[
                  {"id":9191073,"name":"verify","teamId":3455081,"description":"d","type":"HTTP",
                   "icon":"ignored","roleType":1}
                ]}
                """);

        List<ApifoxProjectView> projects = client().listProjects(TOKEN);

        assertThat(projects).containsExactly(
                new ApifoxProjectView(9191073L, "verify", 3455081L, "d", "HTTP"));
        assertThat(method.get()).isEqualTo("GET");
        assertThat(path.get()).isEqualTo("/api/v1/user-projects");
        assertThat(authorization.get()).isEqualTo("Bearer " + TOKEN);
        assertThat(apiVersion.get()).isEqualTo("2026-05-28");
        assertThat(userAgent.get()).isEqualTo("mcp-rest-bridge/0.1.0");
        assertThat(projectId.get()).isNull();
        assertThat(branchId.get()).isNull();
    }

    @Test
    void listsModulesWithProjectAndOptionalBranchHeaders() {
        respond(200, """
                {"success":true,"data":[
                  {"id":9120425,"name":"module A","description":"","type":"MODULE","variables":[]}
                ]}
                """);

        List<ApifoxModuleView> modules = client().listModules(9191073L, 9020246L, TOKEN);

        assertThat(modules).containsExactly(
                new ApifoxModuleView(9120425L, "module A", "", "MODULE"));
        assertThat(path.get()).isEqualTo("/api/v1/projects/9191073/modules");
        assertThat(projectId.get()).isEqualTo("9191073");
        assertThat(branchId.get()).isEqualTo("9020246");
        assertThat(requestBody.get()).isEmpty();

        client().listModules(9191073L, null, TOKEN);
        assertThat(projectId.get()).isEqualTo("9191073");
        assertThat(branchId.get()).isNull();
    }

    @Test
    void postsExportBodyAndReturnsRawOpenApiBytes() {
        String openapi = """
                {"openapi":"3.0.1","info":{"title":"module A","version":"1"},"paths":{}}
                """;
        respond(200, openapi);

        byte[] bytes = client().exportModule(9191073L, 9120425L, 9020246L, TOKEN, 1024L * 1024L);

        assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo(openapi);
        assertThat(method.get()).isEqualTo("POST");
        assertThat(path.get()).isEqualTo("/api/v1/projects/9191073/export-openapi");
        assertThat(projectId.get()).isEqualTo("9191073");
        assertThat(branchId.get()).isEqualTo("9020246");
        assertThat(authorization.get()).isEqualTo("Bearer " + TOKEN);
        assertThat(requestBody.get()).contains("\"moduleId\":9120425", "\"oasVersion\":\"3.0\"");
        JsonNode body = JSON.readTree(requestBody.get());
        assertThat(body.path("scope").path("type").asString()).isEqualTo("ALL");
        assertThat(body.path("moduleId").asLong()).isEqualTo(9120425L);
    }

    @Test
    void mapsUpstreamStatusesWithoutLeakingToken() {
        record Case(int status, Kind kind) {
        }
        List<Case> cases = List.of(
                new Case(302, Kind.REDIRECT),
                new Case(400, Kind.BAD_REQUEST),
                new Case(401, Kind.UNAUTHORIZED),
                new Case(403, Kind.FORBIDDEN),
                new Case(404, Kind.NOT_FOUND),
                new Case(422, Kind.BAD_REQUEST),
                new Case(429, Kind.RATE_LIMITED),
                new Case(500, Kind.UPSTREAM_ERROR),
                new Case(503, Kind.UPSTREAM_ERROR));
        for (Case item : cases) {
            responseLocation = item.status() == 302 ? "https://elsewhere.example" : null;
            respond(item.status(), "{\"success\":false,\"errorMessage\":\"upstream says " + TOKEN + "\"}");
            assertThatThrownBy(() -> client().listProjects(TOKEN))
                    .isInstanceOfSatisfying(ApifoxApiException.class, ex -> {
                        assertThat(ex.kind()).isEqualTo(item.kind());
                        assertThat(ex.status()).isEqualTo(item.status());
                        assertThat(ex.getMessage()).doesNotContain(TOKEN);
                        assertThat(ex.toString()).doesNotContain(TOKEN);
                    });
        }
    }

    @Test
    void enforcesResponseSizeCap() {
        respond(200, "{\"openapi\":\"3.0.1\",\"pad\":\"" + "x".repeat(200) + "\"}");
        assertThatThrownBy(
                        () -> client().exportModule(9191073L, 9120425L, null, TOKEN, 100L))
                .isInstanceOfSatisfying(
                        ApifoxApiException.class,
                        ex -> assertThat(ex.kind()).isEqualTo(Kind.RESPONSE_TOO_LARGE));
    }

    @Test
    void rejectsInvalidEnvelopesAndMalformedData() {
        respond(200, "{\"success\":false,\"errorMessage\":\"no\"}");
        assertThatThrownBy(() -> client().listProjects(TOKEN))
                .isInstanceOfSatisfying(
                        ApifoxApiException.class,
                        ex -> assertThat(ex.kind()).isEqualTo(Kind.UPSTREAM_ERROR));

        respond(200, "not json");
        assertThatThrownBy(() -> client().listProjects(TOKEN))
                .isInstanceOfSatisfying(
                        ApifoxApiException.class,
                        ex -> assertThat(ex.kind()).isEqualTo(Kind.INVALID_RESPONSE));

        respond(200, "{\"success\":true,\"data\":[{\"name\":\"missing id\"}]}");
        assertThatThrownBy(() -> client().listProjects(TOKEN))
                .isInstanceOfSatisfying(
                        ApifoxApiException.class,
                        ex -> assertThat(ex.kind()).isEqualTo(Kind.INVALID_RESPONSE));
    }

    @Test
    void mapsTimeoutAndNetworkFailures() throws IOException {
        latencyMs = 700;
        ApifoxApiClient shortClient = new ApifoxApiClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), 100);
        assertThatThrownBy(() -> shortClient.listProjects(TOKEN))
                .isInstanceOfSatisfying(
                        ApifoxApiException.class,
                        ex -> assertThat(ex.kind()).isEqualTo(Kind.TIMEOUT));

        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            unusedPort = socket.getLocalPort();
        }
        ApifoxApiClient refused = new ApifoxApiClient("http://127.0.0.1:" + unusedPort, 500);
        assertThatThrownBy(() -> refused.listProjects(TOKEN))
                .isInstanceOfSatisfying(
                        ApifoxApiException.class,
                        ex -> assertThat(ex.kind()).isEqualTo(Kind.NETWORK));
    }
}
