package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ImportCommitIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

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
    void commitOverwritesSameServiceFailsOtherServiceDeselectsAndAppliesOverrides() throws Exception {
        String serviceA = createService("Import A");
        String serviceB = createService("Import B");
        String existingA = createTool("createThing", serviceA, "POST", "/things");
        mockMvc.perform(patch("/api/v1/tools/{id}/status", existingA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        String existingB = createTool("sharedName", serviceB, "GET", "/shared");

        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "T", "version": "1"},
                  "paths": {
                    "/things": {
                      "post": {
                        "operationId": "createThing",
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {
                                "type": "object",
                                "required": ["name"],
                                "properties": {
                                  "name": {"type": "string", "description": "name field"},
                                  "tags": {"type": "array", "items": {"type": "string"}, "description": "tag list"},
                                  "count": {"type": "integer", "description": "count"},
                                  "enabled": {"type": "boolean", "description": "enabled flag"}
                                }
                              },
                              "example": {"name": "x"}
                            }
                          }
                        },
                        "responses": {
                          "201": {"description": "created", "content": {"application/json": {"example": {"id": 1}}}},
                          "400": {"description": "bad", "content": {"application/json": {"example": {"error": "bad"}}}}
                        }
                      },
                      "trace": {"operationId": "ignoredTrace"}
                    },
                    "/shared": {
                      "get": {
                        "operationId": "sharedName",
                        "description": "shared tool",
                        "responses": {"200": {"description": "ok"}}
                      }
                    }
                  }
                }
                """;
        JsonNode upload = upload(serviceA, "commit.json", spec);
        assertThat(upload.get("data").get("warningCount").asInt()).isEqualTo(1);
        assertThat(upload.get("data").get("itemTotal").asInt()).isEqualTo(2);
        Map<String, JsonNode> candidates = candidatesById(upload.get("data"));
        JsonNode createCandidate = null;
        JsonNode sharedCandidate = null;
        for (JsonNode candidate : upload.get("data").get("candidates")) {
            if ("createThing".equals(candidate.get("name").asString())) {
                createCandidate = candidate;
            } else {
                sharedCandidate = candidate;
            }
        }
        assertThat(createCandidate.get("conflict").get("type").asString()).isEqualTo("NAME");
        assertThat(createCandidate.get("conflict").get("existingToolId").asString()).isEqualTo(existingA);
        assertThat(createCandidate.get("duplicatePathMethod").asBoolean()).isTrue();
        assertThat(sharedCandidate.get("conflict").get("existingToolId").asString()).isEqualTo(existingB);
        assertThat(sharedCandidate.get("duplicatePathMethod").asBoolean()).isFalse();
        String importId = upload.get("data").get("importId").asString();

        JsonNode committed = commit(serviceA, importId, "{}", 200);
        JsonNode result = committed.get("data");
        assertThat(result.get("status").asString()).isEqualTo("COMMITTED");
        assertThat(result.get("total").asInt()).isEqualTo(2);
        assertThat(result.get("imported").asInt()).isEqualTo(1);
        assertThat(result.get("overwritten").asInt()).isEqualTo(1);
        assertThat(result.get("failed").asInt()).isEqualTo(1);
        assertThat(result.get("failedItems").get(0).get("name").asString()).isEqualTo("sharedName");
        assertThat(result.get("failedItems").get(0).get("code").asInt()).isEqualTo(40002);
        assertThat(result.get("failedItems").get(0).get("candidateId").asString())
                .isEqualTo(sharedCandidate.get("candidateId").asString());

        mockMvc.perform(get("/api/v1/tools/{id}", existingA))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.version").value(2))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.enabled").value(false))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.request.requestBody.type").value("json"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.response.success.type").value("json"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.response.failure.type").value("json"));
        mockMvc.perform(get("/api/v1/tools/{id}", existingB))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.version").value(0));
        String commitAudit = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'IMPORT_COMMIT'", String.class);
        assertThat(commitAudit).contains(
                "\"total\": 2", "\"imported\": 1", "\"overwritten\": 1", "\"failed\": 1");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOL_UPDATE'", Integer.class))
                .isEqualTo(1);

        // A second commit of the same session replays, without creating/updating anything.
        JsonNode replay = commit(serviceA, importId, "{}", 200);
        assertThat(replay.get("data")).isEqualTo(result);
        assertThat(jdbc().queryForObject(
                "SELECT version FROM mcp_tool WHERE id = ?", Integer.class, Long.parseLong(existingA)))
                .isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'IMPORT_COMMIT'", Integer.class))
                .isEqualTo(1);

        // Invalid overrides are request-level 40001 and leave the session PARSED and retryable.
        String secondImport = upload(serviceA, "commit2.json", spec).get("data").get("importId").asString();
        JsonNode retry = commit(serviceA, secondImport, JSON.writeValueAsString(Map.of(
                "overrides", List.of(Map.of("candidateId", createCandidate.get("candidateId").asString(),
                        "mcpType", "RESOURCE")))), 400);
        assertThat(retry.get("code").asInt()).isEqualTo(40001);
        commit(serviceA, secondImport, "{\"deselected\":[\"unknown-id\"]}", 400);
        commit(serviceA, secondImport, JSON.writeValueAsString(Map.of(
                "overrides", List.of(Map.of("candidateId", createCandidate.get("candidateId").asString(),
                        "name", "bad name")))), 400);
        commit(serviceA, secondImport, JSON.writeValueAsString(Map.of(
                "overrides", List.of(Map.of("candidateId", createCandidate.get("candidateId").asString(),
                        "mcpPath", "relative")))), 400);

        Map<String, Object> valid = new LinkedHashMap<>();
        valid.put("deselected", List.of(sharedCandidate.get("candidateId").asString()));
        Map<String, Object> override = new LinkedHashMap<>();
        override.put("candidateId", createCandidate.get("candidateId").asString());
        override.put("name", "renamedThing");
        override.put("mcpPath", "/renamed");
        valid.put("overrides", List.of(override));
        JsonNode finalCommit = commit(serviceA, secondImport, JSON.writeValueAsString(valid), 200);
        assertThat(finalCommit.get("data").get("total").asInt()).isEqualTo(1);
        assertThat(finalCommit.get("data").get("imported").asInt()).isEqualTo(1);
        assertThat(finalCommit.get("data").get("overwritten").asInt()).isZero();
        assertThat(finalCommit.get("data").get("failed").asInt()).isZero();
        mockMvc.perform(get("/api/v1/tools").param("serviceId", serviceA).param("name", "renamedThing"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.total").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.list[0].originPath").value("/things"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.list[0].mcpPath").value("/renamed"));
        // Original tool remains; deselected candidate was neither created nor updated.
        mockMvc.perform(get("/api/v1/tools/{id}", existingA)).andExpect(status().isOk());
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_tool WHERE service_id = ? AND name_norm = 'sharedname'",
                Integer.class, Long.parseLong(serviceA))).isZero();
    }

    private Map<String, JsonNode> candidatesById(JsonNode data) {
        Map<String, JsonNode> map = new LinkedHashMap<>();
        for (JsonNode candidate : data.get("candidates")) {
            map.put(candidate.get("candidateId").asString(), candidate);
        }
        return map;
    }

    private JsonNode upload(String serviceId, String fileName, String content) throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", fileName, "application/json", content.getBytes(StandardCharsets.UTF_8));
        MvcResult result = mockMvc.perform(multipart("/api/v1/services/{id}/imports", serviceId).file(file))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode commit(String serviceId, String importId, String body, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/services/{sid}/imports/{iid}/commit", serviceId, importId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private String createService(String name) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "impc");
        body.put("urlPrefix", "http://example.test");
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private String createTool(String name, String serviceId, String method, String path) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("httpMethod", method);
        body.put("serviceId", serviceId);
        body.put("originPath", path);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        body.put("request", request);
        body.put("response", Map.of("success", Map.of("type", "json")));
        MvcResult result = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }
}
