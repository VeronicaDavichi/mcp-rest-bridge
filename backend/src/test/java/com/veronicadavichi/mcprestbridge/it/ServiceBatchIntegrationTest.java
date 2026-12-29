package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ServiceBatchIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String MISSING_ID = "999999999999999";

    @BeforeEach
    void cleanTables() {
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_operation_log");
    }

    @Test
    void batchEnableDisableIsPartialAndIdempotent() throws Exception {
        String s1 = createService("Batch one");
        String s2 = createService("Batch two");

        JsonNode partial = postJson("/api/v1/services/batch/disable",
                Map.of("ids", List.of(s1, MISSING_ID, s2)));
        assertThat(partial.get("code").asInt()).isEqualTo(20001);
        assertThat(partial.get("data").get("successIds")).hasSize(2);
        assertThat(partial.get("data").get("failed")).hasSize(1);
        assertThat(partial.get("data").get("failed").get(0).get("id").asString()).isEqualTo(MISSING_ID);
        assertThat(partial.get("data").get("failed").get(0).get("code").asInt()).isEqualTo(40401);
        assertThat(enabled(s1)).isFalse();
        assertThat(enabled(s2)).isFalse();
        assertServiceVersion(s1, 1);
        assertServiceVersion(s2, 1);

        JsonNode repeat = postJson("/api/v1/services/batch/disable", Map.of("ids", List.of(s1, s2)));
        assertThat(repeat.get("code").asInt()).isEqualTo(20000);
        assertServiceVersion(s1, 1);
        assertServiceVersion(s2, 1);

        JsonNode enabled = postJson("/api/v1/services/batch/enable", Map.of("ids", List.of(s1)));
        assertThat(enabled.get("code").asInt()).isEqualTo(20000);
        assertThat(enabled(s1)).isTrue();
        assertServiceVersion(s1, 2);

        String partialDetail = auditDetail("SERVICE_BATCH_DISABLE", "\"requested\": 3");
        assertThat(partialDetail).contains("\"requested\": 3", "\"failedCount\": 1");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'SERVICE_BATCH_DISABLE'",
                Integer.class)).isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'SERVICE_BATCH_ENABLE'",
                Integer.class)).isEqualTo(1);

        mockMvc.perform(post("/api/v1/services/batch/enable")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("ids"));
    }

    @Test
    void batchDeleteReportsStaleVersionPerItemAndDeletesTheRest() throws Exception {
        String s1 = createService("Delete one");
        String s2 = createService("Delete two");

        Map<String, Object> deleteBody = new LinkedHashMap<>();
        deleteBody.put("items", List.of(
                Map.of("id", s1, "version", 0),
                Map.of("id", s2, "version", 9),
                Map.of("id", MISSING_ID, "version", 0)));
        JsonNode result = postJson("/api/v1/services/batch/delete", deleteBody);
        assertThat(result.get("code").asInt()).isEqualTo(20001);
        assertThat(result.get("data").get("successIds")).hasSize(1);
        assertThat(result.get("data").get("successIds").get(0).asString()).isEqualTo(s1);
        assertThat(result.get("data").get("failed")).hasSize(2);
        JsonNode stale = failedById(result, s2);
        assertThat(stale.get("code").asInt()).isEqualTo(40901);
        assertThat(stale.get("currentVersion").asInt()).isZero();
        JsonNode missing = failedById(result, MISSING_ID);
        assertThat(missing.get("code").asInt()).isEqualTo(40401);
        assertThat(missing.has("currentVersion")).isFalse();

        assertThat(liveServiceCount()).isEqualTo(1);
        assertThat(statusOf(s1)).isZero();
        assertThat(statusOf(s2)).isOne();
        String detail = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'SERVICE_BATCH_DELETE'",
                String.class);
        assertThat(detail).contains("\"requested\": 3", "\"successCount\": 1", "\"failedCount\": 2");

        JsonNode cleanup = postJson("/api/v1/services/batch/delete",
                Map.of("items", List.of(Map.of("id", s2, "version", 0))));
        assertThat(cleanup.get("code").asInt()).isEqualTo(20000);
        assertThat(liveServiceCount()).isZero();

        mockMvc.perform(post("/api/v1/services/batch/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"id\":\"" + s1 + "\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("items[0].version"));
    }

    @Test
    void batchTagsAddsAndRemovesWithPartialSuccessAndNoDuplicateAssociations() throws Exception {
        String tag1 = createTag("T1", null);
        String tag2 = createTag("T2", null);
        String s1 = createService("Tagged one");
        String s2 = createService("Tagged two");

        JsonNode added = postJson("/api/v1/services/batch/tags", Map.of(
                "ids", List.of(s1, MISSING_ID, s2),
                "tagIds", List.of(tag1),
                "mode", "add"));
        assertThat(added.get("code").asInt()).isEqualTo(20001);
        assertThat(added.get("data").get("successIds")).hasSize(2);
        assertThat(failedById(added, MISSING_ID).get("code").asInt()).isEqualTo(40401);
        assertThat(linksForTag(tag1)).containsExactlyInAnyOrder(
                Long.parseLong(s1), Long.parseLong(s2));
        assertServiceVersion(s1, 1);
        assertServiceVersion(s2, 1);

        JsonNode repeat = postJson("/api/v1/services/batch/tags", Map.of(
                "ids", List.of(s1, s2), "tagIds", List.of(tag1), "mode", "add"));
        assertThat(repeat.get("code").asInt()).isEqualTo(20000);
        assertThat(linksForTag(tag1)).hasSize(2);
        assertServiceVersion(s1, 1);
        assertServiceVersion(s2, 1);

        postJson("/api/v1/services/batch/tags", Map.of(
                "ids", List.of(s1), "tagIds", List.of(tag2), "mode", "add"));
        assertServiceVersion(s1, 2);

        JsonNode removed = postJson("/api/v1/services/batch/tags", Map.of(
                "ids", List.of(s1, s2), "tagIds", List.of(tag1), "mode", "remove"));
        assertThat(removed.get("code").asInt()).isEqualTo(20000);
        assertThat(linksForTag(tag1)).isEmpty();
        assertThat(linksForTag(tag2)).containsExactly(Long.parseLong(s1));
        assertServiceVersion(s1, 3);
        assertServiceVersion(s2, 2);

        String detail = auditDetail("SERVICE_BATCH_TAGS", "\"failedCount\": 1");
        assertThat(detail).contains("\"requested\": 3", "\"successCount\": 2");

        mockMvc.perform(post("/api/v1/services/batch/tags")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "ids", List.of(s1), "tagIds", List.of(MISSING_ID), "mode", "add"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("tagIds"));
        mockMvc.perform(post("/api/v1/services/batch/tags")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "ids", List.of(s1), "tagIds", List.of(tag2), "mode", "replace"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("mode"));
        assertThat(linksForTag(tag2)).containsExactly(Long.parseLong(s1));
        assertServiceVersion(s1, 3);
    }

    private JsonNode postJson(String path, Object body) throws Exception {
        MvcResult result = mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private String auditDetail(String action, String marker) {
        return jdbc().queryForList(
                        "SELECT detail_json FROM mcp_operation_log WHERE action = ?", String.class, action)
                .stream()
                .filter(detail -> detail != null && detail.contains(marker))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No audit detail for " + action + " containing " + marker));
    }

    private static JsonNode failedById(JsonNode result, String id) {
        for (JsonNode failure : result.get("data").get("failed")) {
            if (failure.get("id").asString().equals(id)) {
                return failure;
            }
        }
        throw new AssertionError("No failed item for " + id);
    }

    private boolean enabled(String id) {
        return Boolean.TRUE.equals(jdbc().queryForObject(
                "SELECT enabled FROM mcp_service WHERE id = ?", Boolean.class, Long.parseLong(id)));
    }

    private int liveServiceCount() {
        return jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service WHERE deleted_seq = 0", Integer.class);
    }

    private int statusOf(String id) {
        return jdbc().queryForObject(
                "SELECT CASE WHEN deleted_seq = 0 THEN 1 ELSE 0 END FROM mcp_service WHERE id = ?",
                Integer.class, Long.parseLong(id));
    }

    private List<Long> linksForTag(String tagId) {
        return jdbc().queryForList(
                "SELECT service_id FROM mcp_service_tag WHERE tag_id = ? ORDER BY service_id",
                Long.class, Long.parseLong(tagId));
    }

    private void assertServiceVersion(String id, int expected) {
        assertThat(jdbc().queryForObject(
                "SELECT version FROM mcp_service WHERE id = ?", Integer.class, Long.parseLong(id)))
                .isEqualTo(expected);
    }

    private String createTag(String name, String color) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        if (color != null) {
            body.put("color", color);
        }
        MvcResult result = mockMvc.perform(post("/api/v1/tags")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private String createService(String name) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "svc");
        body.put("urlPrefix", "http://example.test");
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }
}
