package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 007 T-RT10 / RT16: saving a service, importing a tool and toggling tool
 * status never probe the upstream; only tools/call does.
 */
class McpLazyValidationIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static HttpServer upstream;
    private static int upstreamPort;

    @Autowired
    private AuditBatchWriter auditBatchWriter;

    @BeforeAll
    static void startUpstream() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/echo", exchange -> {
            exchange.getRequestBody().readAllBytes();
            CALLS.incrementAndGet();
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        upstream.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "lazy-upstream");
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
    void clean() {
        CALLS.set(0);
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_import_session");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_operation_log");
    }

    @Test
    void saveImportAndEnableNeverProbeUpstream() throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", "Lazy Svc");
        service.put("shortName", "lazysvc");
        service.put("urlPrefix", "http://127.0.0.1:" + upstreamPort + "/api");
        service.put("enabled", true);
        MvcResult created = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(service)))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString()).isEqualTo(200);
        String serviceId = JSON.readTree(created.getResponse().getContentAsString())
                .get("data").get("id").asString();
        assertThat(CALLS.get()).as("service save must not probe upstream").isZero();

        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "T", "version": "1"},
                  "paths": {
                    "/echo": {
                      "get": {
                        "operationId": "importEcho",
                        "responses": {"200": {"description": "ok",
                          "content": {"application/json": {"schema": {"type": "object"}}}}}
                      }
                    }
                  }
                }
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "lazy.json", "application/octet-stream", spec.getBytes(StandardCharsets.UTF_8));
        MvcResult uploaded = mockMvc.perform(multipart("/api/v1/services/{id}/imports", serviceId).file(file))
                .andReturn();
        assertThat(uploaded.getResponse().getStatus())
                .as(uploaded.getResponse().getContentAsString()).isEqualTo(200);
        String importId = JSON.readTree(uploaded.getResponse().getContentAsString())
                .get("data").get("importId").asString();
        assertThat(CALLS.get()).as("import upload must not probe upstream").isZero();

        MvcResult committed = mockMvc.perform(post("/api/v1/services/{sid}/imports/{iid}/commit",
                        serviceId, importId)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andReturn();
        assertThat(committed.getResponse().getStatus())
                .as(committed.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(CALLS.get()).as("import commit must not probe upstream").isZero();

        String toolId = jdbc().queryForObject(
                "SELECT id FROM mcp_tool WHERE name_norm = 'importecho'", String.class);
        assertThat(toolId).isNotBlank();

        // Disable, re-enable: still no upstream probe.
        MvcResult disabled = mockMvc.perform(patch("/api/v1/tools/{id}/status", toolId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andReturn();
        assertThat(disabled.getResponse().getStatus())
                .as(disabled.getResponse().getContentAsString()).isEqualTo(200);
        MvcResult enabled = mockMvc.perform(patch("/api/v1/tools/{id}/status", toolId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andReturn();
        assertThat(enabled.getResponse().getStatus())
                .as(enabled.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(CALLS.get()).as("tool status toggles must not probe upstream").isZero();

        // tools/list is also lazy; only tools/call triggers the upstream request.
        MvcResult listed = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andReturn();
        assertThat(listed.getResponse().getStatus()).isEqualTo(200);
        assertThat(listed.getResponse().getContentAsString()).contains("\"importEcho\"");
        assertThat(CALLS.get()).as("tools/list must not probe upstream").isZero();

        MvcResult called = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\","
                                + "\"params\":{\"name\":\"importEcho\",\"arguments\":{}}}"))
                .andReturn();
        assertThat(called.getResponse().getStatus()).isEqualTo(200);
        JsonNode result = JSON.readTree(called.getResponse().getContentAsString()).get("result");
        assertThat(result.get("isError").asBoolean()).isFalse();
        assertThat(result.get("content").get(0).get("text").asString()).contains("\"ok\":true");
        assertThat(CALLS.get()).as("tools/call is the only upstream probe").isEqualTo(1);
        // Flush the async TOOLS_CALL audit so it does not race Spring shutdown.
        auditBatchWriter.flushNow();
    }
}
