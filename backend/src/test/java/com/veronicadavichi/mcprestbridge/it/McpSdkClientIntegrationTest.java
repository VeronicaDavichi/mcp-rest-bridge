package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSession;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSessionRegistry;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * 006 T-M10 / REQ-M3: SDK 2.1.0 client happy path for form 1 (SSE, 2024-11-05)
 * and form 2 (Streamable HTTP, 2025-03-26/06-18/11-25), using the official
 * {@code HttpClientSseClientTransport} / {@code HttpClientStreamableHttpTransport}.
 * Form 3 (2026-07-28) is covered by DSH real-client evidence (014) and raw HTTP.
 */
class McpSdkClientIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static HttpServer upstream;
    private static int upstreamPort;

    @Autowired
    private SseSessionRegistry sseSessionRegistry;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeAll
    static void startUpstream() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/echo", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        upstream.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "sdk-client-upstream");
            thread.setDaemon(true);
            return thread;
        }));
        upstream.start();
        upstreamPort = upstream.getAddress().getPort();
    }

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    @BeforeEach
    void clean() throws Exception {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_session");
        jdbc().update("DELETE FROM mcp_operation_log");
        createServiceAndTool();
    }

    @AfterEach
    void terminateSseSessions() {
        if (redis.keys("mcp:session:*") != null) {
            for (String key : redis.keys("mcp:session:*")) {
                String id = key.substring("mcp:session:".length());
                SseSession session = sseSessionRegistry.get(id);
                if (session != null) {
                    sseSessionRegistry.terminate(session, "sdk-test-cleanup");
                }
            }
        }
    }

    @Test
    void sdkClientHappyPathOnForm1Sse() {
        HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder(base())
                .sseEndpoint("/sse")
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        runHappyPath(transport, "2024-11-05");
    }

    @Test
    void sdkClientHappyPathOnForm2StreamableHttp() {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(base())
                .endpoint("/mcp")
                .openConnectionOnStartup(false)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        runHappyPath(transport, null);
    }

    private void runHappyPath(McpClientTransport transport, String expectedVersion) {
        McpSyncClient client = McpClient.sync(transport)
                .clientInfo(new McpSchema.Implementation("sdk-client-test", "1.0"))
                .requestTimeout(Duration.ofSeconds(10))
                .initializationTimeout(Duration.ofSeconds(10))
                .build();
        try {
            McpSchema.InitializeResult init = client.initialize();
            if (expectedVersion != null) {
                assertThat(init.protocolVersion()).isEqualTo(expectedVersion);
            } else {
                assertThat(init.protocolVersion()).isIn(
                        "2025-03-26", "2025-06-18", "2025-11-25");
            }
            assertThat(init.serverInfo().name()).isEqualTo("mcp-rest-bridge");
            assertThat(init.capabilities().tools()).isNotNull();
            assertThat(init.capabilities().tools().listChanged()).isFalse();

            McpSchema.ListToolsResult list = client.listTools();
            assertThat(list.tools()).extracting(McpSchema.Tool::name).containsExactly("sdkEcho");

            McpSchema.CallToolResult call = client.callTool(
                    new McpSchema.CallToolRequest("sdkEcho", Map.of()));
            assertThat(call.isError()).isFalse();
            assertThat(call.content()).hasSize(1);
            assertThat(call.content().get(0)).isInstanceOf(McpSchema.TextContent.class);
            assertThat(((McpSchema.TextContent) call.content().get(0)).text()).contains("\"ok\":true");
        } finally {
            client.closeGracefully();
        }
    }

    private String base() {
        return "http://localhost:" + port;
    }

    private void createServiceAndTool() throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", "SDK Svc");
        service.put("shortName", "sdksvc");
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
        tool.put("name", "sdkEcho");
        tool.put("httpMethod", "POST");
        tool.put("serviceId", serviceId);
        tool.put("originPath", "/echo");
        tool.put("request", request);
        tool.put("response", Map.of("success", Map.of("type", "json")));
        MvcResult toolCreated = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(tool)))
                .andReturn();
        assertThat(toolCreated.getResponse().getStatus())
                .as(toolCreated.getResponse().getContentAsString()).isEqualTo(200);
    }
}
