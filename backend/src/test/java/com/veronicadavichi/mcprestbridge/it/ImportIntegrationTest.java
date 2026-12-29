package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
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

class ImportIntegrationTest extends AbstractIntegrationTest {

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
    void uploadsMinimalOpenApiAndCommits() throws Exception {
        String serviceId = createService("Import target");
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "T", "version": "1"},
                  "paths": {
                    "/pets/{id}": {
                      "get": {
                        "operationId": "getPet",
                        "summary": "Get a pet",
                        "parameters": [
                          {"name": "id", "in": "path", "required": true, "schema": {"type": "string"}},
                          {"name": "verbose", "in": "query", "required": false, "description": "verbose flag", "schema": {"type": "boolean"}},
                          {"name": "X-Trace", "in": "header", "required": false, "description": "trace", "schema": {"type": "string"}},
                          {"name": "sid", "in": "cookie", "required": false, "description": "session", "schema": {"type": "string"}}
                        ],
                        "responses": {
                          "200": {
                            "description": "ok",
                            "content": {"application/json": {"schema": {"type": "object"}, "example": {"ok": true}}}
                          }
                        }
                      }
                    }
                  }
                }
                """;
        JsonNode upload = upload(serviceId, "spec.json", spec, 200);
        assertThat(upload.get("code").asInt()).isEqualTo(20000);
        JsonNode data = upload.get("data");
        String importId = data.get("importId").asString();
        assertThat(data.get("serviceId").asString()).isEqualTo(serviceId);
        assertThat(data.get("fileName").asString()).isEqualTo("spec.json");
        assertThat(data.get("itemTotal").asInt()).isEqualTo(1);
        assertThat(data.get("warningCount").asInt()).isZero();
        assertThat(data.get("duplicateFile").asBoolean()).isFalse();
        assertThat(data.get("fileSha256").asString()).hasSize(64);
        JsonNode candidate = data.get("candidates").get(0);
        assertThat(candidate.get("candidateId").asString()).hasSize(16);
        assertThat(candidate.get("name").asString()).isEqualTo("getPet");
        assertThat(candidate.get("httpMethod").asString()).isEqualTo("GET");
        assertThat(candidate.get("originPath").asString()).isEqualTo("/pets/{id}");
        assertThat(candidate.get("mcpPath").asString()).isEqualTo("/pets/{id}");
        assertThat(candidate.get("hasRequestBody").asBoolean()).isFalse();
        assertThat(candidate.get("hasResponseBody").asBoolean()).isTrue();
        assertThat(candidate.get("mcpType").asString()).isEqualTo("TOOL");

        String parsedJson = jdbc().queryForObject(
                "SELECT parsed_json FROM mcp_import_session WHERE id = ?", String.class, Long.parseLong(importId));
        assertThat(parsedJson).contains("\"specVersion\": \"3.0\"", "\"fileFormat\": \"json\"");
        String filePath = jdbc().queryForObject(
                "SELECT file_path FROM mcp_import_session WHERE id = ?", String.class, Long.parseLong(importId));
        assertThat(Files.exists(Path.of(filePath))).isFalse();

        JsonNode committed = commit(serviceId, importId, "{}", 200);
        assertThat(committed.get("data").get("status").asString()).isEqualTo("COMMITTED");
        assertThat(committed.get("data").get("total").asInt()).isEqualTo(1);
        assertThat(committed.get("data").get("imported").asInt()).isEqualTo(1);
        assertThat(committed.get("data").get("overwritten").asInt()).isZero();
        assertThat(committed.get("data").get("failed").asInt()).isZero();

        JsonNode tools = JSON.readTree(mockMvc.perform(get("/api/v1/tools")
                        .param("serviceId", serviceId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("data");
        assertThat(tools.get("total").asInt()).isEqualTo(1);
        assertThat(tools.get("list").get(0).get("name").asString()).isEqualTo("getPet");
        String toolId = tools.get("list").get(0).get("id").asString();
        mockMvc.perform(get("/api/v1/tools/{id}", toolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("getPet"))
                .andExpect(jsonPath("$.data.request.pathParams[0].mcpName").value("id"))
                .andExpect(jsonPath("$.data.request.queryParams[0].mcpName").value("verbose"))
                .andExpect(jsonPath("$.data.request.queryParams[0].value").isEmpty())
                .andExpect(jsonPath("$.data.request.queryParams[0].required").value(false))
                .andExpect(jsonPath("$.data.request.headers[0].mcpName").value("X_Trace"))
                .andExpect(jsonPath("$.data.request.cookies[0].mcpName").value("sid"))
                .andExpect(jsonPath("$.data.response.success.type").value("json"));
    }

    @Test
    void uploadSupportsVersionFormatMatrixAndValidatesInputs() throws Exception {
        String serviceId = createService("Matrix service");
        record Case(String fileName, String content, String format, String version, String name) {
        }
        List<Case> cases = List.of(
                new Case("s2.json", jsonSpec("swagger", "2.0", "/s2", "s2Op"), "json", "2.0", "s2Op"),
                new Case("s2.yaml", """
                        swagger: "2.0"
                        info:
                          title: T
                          version: "1"
                        paths:
                          /s2yaml:
                            get:
                              operationId: s2Yaml
                              responses:
                                "200":
                                  description: ok
                        """, "yaml", "2.0", "s2Yaml"),
                new Case("o30.json", jsonSpec("openapi", "3.0.3", "/o30", "o30Op"), "json", "3.0", "o30Op"),
                new Case("o30.yaml", """
                        openapi: 3.0.3
                        info:
                          title: T
                          version: "1"
                        paths:
                          /o30yaml:
                            get:
                              operationId: o30Yaml
                              responses:
                                "200":
                                  description: ok
                        """, "yaml", "3.0", "o30Yaml"),
                new Case("o31.yaml", jsonSpec("openapi", "3.1.0", "/o31", "o31Op"), "json", "3.1", "o31Op"),
                new Case("o31.json", """
                        openapi: 3.1.0
                        info:
                          title: T
                          version: "1"
                        paths:
                          /o31yaml:
                            get:
                              operationId: o31Yaml
                              responses:
                                "200":
                                  description: ok
                        """, "yaml", "3.1", "o31Yaml"));
        for (Case item : cases) {
            JsonNode upload = upload(serviceId, item.fileName(), item.content(), 200);
            assertThat(upload.get("data").get("itemTotal").asInt()).as(item.fileName()).isEqualTo(1);
            assertThat(upload.get("data").get("candidates").get(0).get("name").asString())
                    .isEqualTo(item.name());
            String parsed = jdbc().queryForObject(
                    "SELECT parsed_json FROM mcp_import_session WHERE id = ?", String.class,
                    Long.parseLong(upload.get("data").get("importId").asString()));
            assertThat(parsed).as(item.fileName())
                    .contains("\"fileFormat\": \"" + item.format() + "\"")
                    .contains("\"specVersion\": \"" + item.version() + "\"");
            String path = jdbc().queryForObject(
                    "SELECT file_path FROM mcp_import_session WHERE id = ?", String.class,
                    Long.parseLong(upload.get("data").get("importId").asString()));
            assertThat(Files.exists(Path.of(path))).isFalse();
        }

        // content wins over extension; duplicateFile flips after the first session is committed.
        String duplicateContent = jsonSpec("openapi", "3.0.3", "/dup", "dupOp");
        JsonNode first = upload(serviceId, "same.json", duplicateContent, 200);
        assertThat(first.get("data").get("duplicateFile").asBoolean()).isFalse();
        commit(serviceId, first.get("data").get("importId").asString(), "{}", 200);
        JsonNode second = upload(serviceId, "same.json", duplicateContent, 200);
        assertThat(second.get("data").get("duplicateFile").asBoolean()).isTrue();

        JsonNode badExt = upload(serviceId, "spec.txt", duplicateContent, 400);
        assertThat(badExt.get("code").asInt()).isEqualTo(40001);
        JsonNode badVersion = upload(serviceId, "v32.json",
                "{\"openapi\":\"3.2.0\",\"info\":{\"title\":\"T\",\"version\":\"1\"},\"paths\":{}}", 400);
        assertThat(badVersion.get("code").asInt()).isEqualTo(40001);
        assertThat(badVersion.get("message").asString()).contains("3.2.0");
        JsonNode badContent = upload(serviceId, "broken.json", "this is not a spec", 400);
        assertThat(badContent.get("code").asInt()).isEqualTo(40001);
        upload("999999999999999", "spec.json", duplicateContent, 404);

        // >10MB is rejected by the multipart layer or the service guard, always as 40001.
        byte[] huge = new byte[10 * 1024 * 1024 + 1];
        java.util.Arrays.fill(huge, (byte) ' ');
        MockMultipartFile hugeFile = new MockMultipartFile("file", "huge.json", "application/json", huge);
        MvcResult hugeResult = mockMvc.perform(multipart("/api/v1/services/{id}/imports", serviceId)
                        .file(hugeFile))
                .andReturn();
        assertThat(hugeResult.getResponse().getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(hugeResult.getResponse().getContentAsString()).get("code").asInt())
                .isEqualTo(40001);
    }

    @Test
    void extractsFormDataBlobSwaggerTwoParametersAndSanitizedNames() throws Exception {
        String serviceId = createService("Extraction service");
        String formSpec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "T", "version": "1"},
                  "paths": {
                    "/upload": {
                      "post": {
                        "operationId": "uploadFile",
                        "requestBody": {
                          "content": {
                            "multipart/form-data": {
                              "schema": {
                                "type": "object",
                                "required": ["file"],
                                "properties": {
                                  "file": {"type": "string", "format": "binary", "description": "file"},
                                  "note": {"type": "string", "description": "note"}
                                }
                              }
                            }
                          }
                        },
                        "responses": {"200": {"description": "ok"}}
                      }
                    }
                  }
                }
                """;
        String formImport = upload(serviceId, "form.json", formSpec, 200).get("data").get("importId").asString();
        commit(serviceId, formImport, "{}", 200);
        String uploadId = toolIdByName(serviceId, "uploadFile");
        mockMvc.perform(get("/api/v1/tools/{id}", uploadId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.request.requestBody.type").value("formData"))
                .andExpect(jsonPath("$.data.request.requestBody.params[0].type").value("BLOB_BASE64"))
                .andExpect(jsonPath("$.data.request.requestBody.params[0].required").value(true))
                .andExpect(jsonPath("$.data.request.requestBody.params[0].blobConfig.submitAs").value("multipart"))
                .andExpect(jsonPath("$.data.request.requestBody.params[0].blobConfig.fieldName").value("file"))
                .andExpect(jsonPath("$.data.request.requestBody.params[1].type").value("string"));

        String swaggerSpec = """
                {
                  "swagger": "2.0",
                  "info": {"title": "T", "version": "1"},
                  "paths": {
                    "/pets": {
                      "post": {
                        "operationId": "createPetS2",
                        "parameters": [
                          {"name": "verbose", "in": "query", "type": "boolean", "required": false, "description": "verbose"},
                          {"name": "body", "in": "body", "required": true, "schema": {
                            "type": "object",
                            "required": ["name"],
                            "properties": {
                              "name": {"type": "string", "description": "name"},
                              "age": {"type": "integer", "description": "age"}
                            }
                          }}
                        ],
                        "responses": {
                          "200": {"description": "ok", "schema": {"type": "object", "example": {"id": 1}}},
                          "400": {"description": "bad"}
                        }
                      }
                    }
                  }
                }
                """;
        JsonNode swaggerUpload = upload(serviceId, "s2params.json", swaggerSpec, 200);
        assertThat(swaggerUpload.get("data").get("candidates").get(0).get("hasRequestBody").asBoolean()).isTrue();
        assertThat(swaggerUpload.get("data").get("candidates").get(0).get("hasResponseBody").asBoolean()).isTrue();
        commit(serviceId, swaggerUpload.get("data").get("importId").asString(), "{}", 200);
        mockMvc.perform(get("/api/v1/tools/{id}", toolIdByName(serviceId, "createPetS2")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.request.queryParams[0].mcpName").value("verbose"))
                .andExpect(jsonPath("$.data.request.queryParams[0].type").value("boolean"))
                .andExpect(jsonPath("$.data.request.requestBody.type").value("json"))
                .andExpect(jsonPath("$.data.request.requestBody.params[0].originName").value("name"))
                .andExpect(jsonPath("$.data.request.requestBody.params[0].required").value(true))
                .andExpect(jsonPath("$.data.request.requestBody.params[1].type").value("number"))
                .andExpect(jsonPath("$.data.response.success.type").value("json"))
                .andExpect(jsonPath("$.data.response.failure.type").value("json"));

        String weirdSpec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "T", "version": "1"},
                  "paths": {
                    "/w1": {"get": {"operationId": "bad name!!", "responses": {"200": {"description": "ok"}}}},
                    "/w2": {"get": {"operationId": "bad name", "responses": {"200": {"description": "ok"}}}}
                  }
                }
                """;
        JsonNode weird = upload(serviceId, "weird.json", weirdSpec, 200);
        assertThat(weird.get("data").get("candidates").get(0).get("name").asString()).isEqualTo("bad_name");
        assertThat(weird.get("data").get("candidates").get(1).get("name").asString()).isEqualTo("bad_name_2");
    }

    private JsonNode upload(String serviceId, String fileName, String content, int expectedStatus) throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", fileName, "application/octet-stream", content.getBytes(StandardCharsets.UTF_8));
        MvcResult result = mockMvc.perform(multipart("/api/v1/services/{id}/imports", serviceId).file(file))
                .andExpect(status().is(expectedStatus))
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
        body.put("shortName", "impo");
        body.put("urlPrefix", "http://example.test");
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private String toolIdByName(String serviceId, String name) throws Exception {
        JsonNode tools = JSON.readTree(mockMvc.perform(get("/api/v1/tools")
                        .param("serviceId", serviceId).param("name", name))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("data").get("list");
        for (JsonNode tool : tools) {
            if (tool.get("name").asString().equals(name)) {
                return tool.get("id").asString();
            }
        }
        throw new AssertionError("Tool not found: " + name);
    }

    private static String jsonSpec(String key, String version, String path, String operationId) {
        return """
                {
                  "%s": "%s",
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
                """.formatted(key, version, path, operationId);
    }
}
