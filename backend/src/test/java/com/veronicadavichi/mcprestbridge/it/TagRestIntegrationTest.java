package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class TagRestIntegrationTest extends AbstractIntegrationTest {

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
    void tagCrudPatchSemanticsVersioningAndDeleteBumpsServices() throws Exception {
        String alpha = createTag("Alpha", "#1677FF");
        String beta = createTag("beta", null);

        mockMvc.perform(get("/api/v1/tags"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].name").value("Alpha"))
                .andExpect(jsonPath("$.data[1].name").value("beta"))
                .andExpect(jsonPath("$.data[0].serviceCount").value(0));
        mockMvc.perform(post("/api/v1/tags")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" alpha \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));
        mockMvc.perform(post("/api/v1/tags")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"BadColor\",\"color\":\"red\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // Only name is sent: omitted color must stay untouched via @JsonSetter tracking.
        mockMvc.perform(put("/api/v1/tags/{id}", alpha)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Alpha2\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Alpha2"))
                .andExpect(jsonPath("$.data.color").value("#1677FF"))
                .andExpect(jsonPath("$.data.version").value(1));
        mockMvc.perform(put("/api/v1/tags/{id}", alpha)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"NoVersion\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.data.current.version").value(1));
        mockMvc.perform(put("/api/v1/tags/{id}", alpha)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"beta\",\"version\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));

        String serviceId = createService("Tagged service", List.of(alpha));
        String secondService = createService("Beta service", List.of(beta));
        JsonNode withCounts = JSON.readTree(mockMvc.perform(get("/api/v1/tags"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("data");
        for (JsonNode tag : withCounts) {
            if (tag.get("id").asString().equals(alpha) || tag.get("id").asString().equals(beta)) {
                assertThat(tag.get("serviceCount").asInt()).isEqualTo(1);
            }
        }

        mockMvc.perform(delete("/api/v1/tags/{id}", alpha).param("version", "0"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.data.current.id").value(alpha));
        mockMvc.perform(delete("/api/v1/tags/{id}", alpha).param("version", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

        mockMvc.perform(get("/api/v1/tags"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value("beta"));
        assertThat(jdbc().queryForObject(
                "SELECT version FROM mcp_service WHERE id = ?", Integer.class, Long.parseLong(serviceId)))
                .isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT version FROM mcp_service WHERE id = ?", Integer.class, Long.parseLong(secondService)))
                .isZero();
        mockMvc.perform(get("/api/v1/services/{id}", serviceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tags.length()").value(0));
        assertThat(jdbc().queryForObject(
                "SELECT CASE WHEN deleted_seq = id THEN 1 ELSE 0 END FROM mcp_tag WHERE id = ?",
                Integer.class, Long.parseLong(alpha))).isEqualTo(1);
        String detail = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'TAG_DELETE'", String.class);
        assertThat(detail).contains("\"count\": 1", "Alpha2");
    }

    @Test
    void renameMergesIntoExistingTargetRenamesSelectedAndCreatesWhenMissing() throws Exception {
        String oldOne = createTag("OldOne", null);
        String oldTwo = createTag("OldTwo", null);
        String third = createTag("Third", null);
        String s1 = createService("S1", List.of(oldOne, oldTwo));
        String s2 = createService("S2", List.of(oldTwo));
        String s3 = createService("S3", List.of(oldOne));
        String s4 = createService("S4", List.of());

        MvcResult merged = mockMvc.perform(post("/api/v1/tags/rename")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "newName", "third", "tagIds", List.of(oldOne, oldTwo)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(false))
                .andExpect(jsonPath("$.data.tag.id").value(third))
                .andExpect(jsonPath("$.data.tag.name").value("Third"))
                .andExpect(jsonPath("$.data.tag.version").value(1))
                .andExpect(jsonPath("$.data.tag.serviceCount").value(3))
                .andExpect(jsonPath("$.data.mergedTagIds.length()").value(2))
                .andExpect(jsonPath("$.data.affectedServiceCount").value(3))
                .andReturn();
        JsonNode mergeData = JSON.readTree(merged.getResponse().getContentAsString()).get("data");
        assertThat(mergeData.get("mergedTagIds").get(0).asString()).isEqualTo(oldOne);
        assertThat(mergeData.get("mergedTagIds").get(1).asString()).isEqualTo(oldTwo);

        assertThat(liveTags()).containsExactly("Third");
        List<Long> linked = jdbc().queryForList(
                "SELECT service_id FROM mcp_service_tag WHERE tag_id = ? ORDER BY service_id",
                Long.class, Long.parseLong(third));
        assertThat(linked).containsExactlyInAnyOrder(
                Long.parseLong(s1), Long.parseLong(s2), Long.parseLong(s3));
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service_tag", Integer.class)).isEqualTo(3);
        assertServiceVersion(s1, 1);
        assertServiceVersion(s2, 1);
        assertServiceVersion(s3, 1);
        assertServiceVersion(s4, 0);
        String detail = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'TAG_RENAME'", String.class);
        assertThat(detail).contains("\"mergedCount\": 2", "\"affectedServiceCount\": 3")
                .doesNotContain("OldOne", "OldTwo");

        // No target: the selected tag with the smallest id is renamed in place.
        mockMvc.perform(post("/api/v1/tags/rename")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "newName", "Renamed", "tagIds", List.of(third)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(false))
                .andExpect(jsonPath("$.data.tag.id").value(third))
                .andExpect(jsonPath("$.data.tag.name").value("Renamed"))
                .andExpect(jsonPath("$.data.tag.version").value(2))
                .andExpect(jsonPath("$.data.mergedTagIds.length()").value(0))
                .andExpect(jsonPath("$.data.affectedServiceCount").value(3));
        assertServiceVersion(s1, 2);
        assertServiceVersion(s2, 2);
        assertServiceVersion(s3, 2);
        assertServiceVersion(s4, 0);

        mockMvc.perform(post("/api/v1/tags/rename")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newName\":\"Fresh\",\"tagIds\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(true))
                .andExpect(jsonPath("$.data.tag.name").value("Fresh"))
                .andExpect(jsonPath("$.data.tag.version").value(0))
                .andExpect(jsonPath("$.data.tag.serviceCount").value(0))
                .andExpect(jsonPath("$.data.affectedServiceCount").value(0));
        JsonNode fresh = JSON.readTree(mockMvc.perform(get("/api/v1/tags"))
                .andReturn().getResponse().getContentAsString()).get("data");
        String freshId = null;
        for (JsonNode tag : fresh) {
            if (tag.get("name").asString().equals("Fresh")) {
                freshId = tag.get("id").asString();
            }
        }
        assertThat(freshId).isNotNull();
        mockMvc.perform(post("/api/v1/tags/rename")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newName\":\"fresh\",\"tagIds\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(false))
                .andExpect(jsonPath("$.data.tag.id").value(freshId))
                .andExpect(jsonPath("$.data.tag.version").value(0));

        mockMvc.perform(post("/api/v1/tags/rename")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "newName", "Bad", "tagIds", List.of(MISSING_ID)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("tagIds"));
        assertThat(liveTags()).containsExactly("Fresh", "Renamed");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TAG_RENAME'", Integer.class))
                .isEqualTo(4);
    }

    @Test
    void tagUpdateCanExplicitlyClearColorAndRequiresAtLeastOneField() throws Exception {
        String tagId = createTag("ColorTag", "#123456");
        mockMvc.perform(put("/api/v1/tags/{id}", tagId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"color\":null,\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.color").isEmpty())
                .andExpect(jsonPath("$.data.version").value(1));
        mockMvc.perform(put("/api/v1/tags/{id}", tagId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        assertThat(jdbc().queryForObject(
                "SELECT color FROM mcp_tag WHERE id = ?", String.class, Long.parseLong(tagId))).isNull();
    }

    private List<String> liveTags() {
        return jdbc().queryForList(
                "SELECT name FROM mcp_tag WHERE deleted_seq = 0 ORDER BY name_norm, id", String.class);
    }

    private void assertServiceVersion(String id, int expected) {
        assertThat(jdbc().queryForObject(
                "SELECT version FROM mcp_service WHERE id = ?", Integer.class, Long.parseLong(id)))
                .as("service " + id + " version")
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
        return JSON.readTree(result.getResponse().getContentAsString())
                .get("data").get("id").asString();
    }

    private String createService(String name, List<String> tagIds) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "svc");
        body.put("urlPrefix", "http://example.test");
        body.put("tagIds", tagIds);
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString())
                .get("data").get("id").asString();
    }
}
