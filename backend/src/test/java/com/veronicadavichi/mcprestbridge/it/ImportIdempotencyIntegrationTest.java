package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportCommitResponse;
import com.veronicadavichi.mcprestbridge.modules.imports.service.ImportService;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ImportIdempotencyIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    @Autowired
    private ImportService importService;

    @BeforeEach
    void cleanTables() {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_import_session");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_operation_log");
    }

    @Test
    void repeatedAndConcurrentCommitWriteOnceAndReplayTheSameResult() throws Exception {
        String serviceId = createService("Idempotent service");
        String importId = upload(serviceId, "one.json", spec("oneTool", "/one"));
        JsonNode first = commit(serviceId, importId, "{}", 200);
        JsonNode second = commit(serviceId, importId, "{}", 200);
        assertThat(second.get("data")).isEqualTo(first.get("data"));
        assertThat(toolCount("oneTool")).isEqualTo(1);
        assertThat(auditCount("IMPORT_COMMIT", importId)).isEqualTo(1);

        String concurrentImport = upload(serviceId, "two.json", spec("concurrentTool", "/two"));
        AuthContext.Principal principal =
                new AuthContext.Principal(0L, "dev", "ROOT", 1L);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<ImportCommitResponse> task = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return TenantContext.callAs(1L,
                        () -> importService.commit(Long.parseLong(serviceId),
                                Long.parseLong(concurrentImport), null, principal));
            };
            Future<ImportCommitResponse> f1 = pool.submit(task);
            Future<ImportCommitResponse> f2 = pool.submit(task);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            ImportCommitResponse r1 = f1.get(20, TimeUnit.SECONDS);
            ImportCommitResponse r2 = f2.get(20, TimeUnit.SECONDS);
            assertThat(r1.status()).isEqualTo("COMMITTED");
            assertThat(r2).isEqualTo(r1);
            assertThat(r1.imported()).isEqualTo(1);
            assertThat(r1.overwritten()).isZero();
            assertThat(r1.failed()).isZero();
        } finally {
            pool.shutdownNow();
        }
        assertThat(toolCount("concurrentTool")).isEqualTo(1);
        assertThat(auditCount("IMPORT_COMMIT", concurrentImport)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOL_CREATE' AND target_name = ?",
                Integer.class, "concurrentTool")).isEqualTo(1);
        JsonNode replay = commit(serviceId, concurrentImport, "{}", 200);
        assertThat(replay.get("data").get("imported").asInt()).isEqualTo(1);
        assertThat(toolCount("concurrentTool")).isEqualTo(1);
    }

    @Test
    void expiredCancelledAndCommittedSessionsFollowTheStateMachine() throws Exception {
        String serviceId = createService("State service");
        String expiredImport = upload(serviceId, "expired.json", spec("expiredTool", "/expired"));
        jdbc().update("UPDATE mcp_import_session SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), Long.parseLong(expiredImport));
        commit(serviceId, expiredImport, "{}", 400);
        assertThat(toolCount("expiredTool")).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT status FROM mcp_import_session WHERE id = ?", String.class,
                Long.parseLong(expiredImport))).isEqualTo("PARSED");

        String cancelledImport = upload(serviceId, "cancelled.json", spec("cancelledTool", "/cancelled"));
        mockMvc.perform(delete("/api/v1/services/{sid}/imports/{iid}", serviceId, cancelledImport))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mockMvc.perform(delete("/api/v1/services/{sid}/imports/{iid}", serviceId, cancelledImport))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        commit(serviceId, cancelledImport, "{}", 400);
        assertThat(toolCount("cancelledTool")).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT status FROM mcp_import_session WHERE id = ?", String.class,
                Long.parseLong(cancelledImport))).isEqualTo("CANCELLED");

        String committedImport = upload(serviceId, "committed.json", spec("committedTool", "/committed"));
        commit(serviceId, committedImport, "{}", 200);
        mockMvc.perform(delete("/api/v1/services/{sid}/imports/{iid}", serviceId, committedImport))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));
        commit(serviceId, committedImport, "{}", 200);
        unknownSession(serviceId);
    }

    private void unknownSession(String serviceId) throws Exception {
        mockMvc.perform(post("/api/v1/services/{sid}/imports/{iid}/commit", serviceId, "999999999999999")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));
        mockMvc.perform(delete("/api/v1/services/{sid}/imports/{iid}", serviceId, "999999999999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));
    }

    private long toolCount(String name) {
        return jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_tool WHERE name_norm = ? AND deleted_seq = 0",
                Long.class, name.toLowerCase(java.util.Locale.ROOT));
    }

    private int auditCount(String action, String importId) {
        return jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = ? AND target_type = 'IMPORT' "
                        + "AND target_id = ?",
                Integer.class, action, Long.parseLong(importId));
    }

    private String upload(String serviceId, String fileName, String content) throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", fileName, "application/json", content.getBytes(StandardCharsets.UTF_8));
        MvcResult result = mockMvc.perform(multipart("/api/v1/services/{id}/imports", serviceId).file(file))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("importId").asString();
    }

    private JsonNode commit(String serviceId, String importId, String body, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/services/{sid}/imports/{iid}/commit", serviceId, importId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private static String spec(String operationId, String path) {
        return """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "T", "version": "1"},
                  "paths": {
                    "%s": {
                      "get": {
                        "operationId": "%s",
                        "responses": {"200": {"description": "ok"}}
                      }
                    }
                  }
                }
                """.formatted(path, operationId);
    }

    private String createService(String name) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "idem");
        body.put("urlPrefix", "http://example.test");
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }
}
