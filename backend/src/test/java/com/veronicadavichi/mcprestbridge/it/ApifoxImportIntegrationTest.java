package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.veronicadavichi.mcprestbridge.support.MockApifoxServer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ApifoxImportIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String TOKEN = "apifox-header-token-integration";

    @BeforeEach
    void clean() {
        APIFOX.reset();
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_import_session");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_operation_log");
    }

    @Test
    void listsProjectsAndModulesThroughApifoxReadApi() throws Exception {
        APIFOX.respond("GET", "/api/v1/user-projects", 200, """
                {"success":true,"data":[
                  {"id":9191073,"name":"mcp-rest-bridge-verify","teamId":3455081,
                   "description":"verify","type":"HTTP"}
                ]}
                """);
        APIFOX.respond("GET", "/api/v1/projects/9191073/modules", 200, """
                {"success":true,"data":[
                  {"id":9120425,"name":"mcp-rest-bridge-apifox-mcp","description":"","type":"MODULE"}
                ]}
                """);

        MvcResult projects = mockMvc.perform(get("/api/v1/apifox/projects")
                        .header("X-Apifox-Access-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andReturn();
        JsonNode projectData = JSON.readTree(projects.getResponse().getContentAsString()).get("data");
        assertThat(projectData).hasSize(1);
        assertThat(projectData.get(0).get("id").asString()).isEqualTo("9191073");
        assertThat(projectData.get(0).get("name").asString()).isEqualTo("mcp-rest-bridge-verify");
        assertThat(projectData.get(0).get("teamId").asString()).isEqualTo("3455081");
        assertThat(projects.getResponse().getContentAsString()).doesNotContain(TOKEN);
        MockApifoxServer.Capture projectCall = APIFOX.capture("GET", "/api/v1/user-projects");
        assertThat(projectCall.authorization()).isEqualTo("Bearer " + TOKEN);
        assertThat(projectCall.apiVersion()).isEqualTo("2026-05-28");

        MvcResult modules = mockMvc.perform(get("/api/v1/apifox/projects/9191073/modules")
                        .param("branchId", "9020246")
                        .header("X-Apifox-Access-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andReturn();
        JsonNode moduleData = JSON.readTree(modules.getResponse().getContentAsString()).get("data");
        assertThat(moduleData).hasSize(1);
        assertThat(moduleData.get(0).get("id").asString()).isEqualTo("9120425");
        assertThat(moduleData.get(0).get("type").asString()).isEqualTo("MODULE");
        assertThat(modules.getResponse().getContentAsString()).doesNotContain(TOKEN);
        MockApifoxServer.Capture moduleCall = APIFOX.capture("GET", "/api/v1/projects/9191073/modules");
        assertThat(moduleCall.projectId()).isEqualTo("9191073");
        assertThat(moduleCall.branchId()).isEqualTo("9020246");
        assertThat(moduleCall.query()).isNull();
    }

    @Test
    void importsFromApifoxModuleCommitsAndAuditsWithoutTokenLeak() throws Exception {
        String serviceId = createService("Apifox import target");
        APIFOX.respond("POST", "/api/v1/projects/9191073/export-openapi", 200, twoEndpointSpec());

        MvcResult result = mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Apifox-Access-Token", TOKEN)
                        .content("""
                                {"projectId":"9191073","moduleId":"9120425","branchId":"9020246"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain(TOKEN);
        JsonNode data = JSON.readTree(body).get("data");
        String importId = data.get("importId").asString();
        assertThat(data.get("fileName").asString())
                .isEqualTo("apifox-9191073-9120425-b9020246.json");
        assertThat(data.get("itemTotal").asInt()).isEqualTo(2);
        assertThat(data.get("warningCount").asInt()).isZero();
        assertThat(data.get("duplicateFile").asBoolean()).isFalse();
        assertThat(data.get("fileSha256").asString()).hasSize(64);
        assertThat(data.get("candidates").get(0).get("name").asString()).isEqualTo("getPet");
        assertThat(data.get("candidates").get(1).get("name").asString()).isEqualTo("createPet");

        Map<String, Object> session = jdbc().queryForMap(
                "SELECT status, file_name, file_path, item_total FROM mcp_import_session WHERE id = ?",
                Long.parseLong(importId));
        assertThat(session.get("status")).isEqualTo("PARSED");
        assertThat(session.get("file_name")).isEqualTo("apifox-9191073-9120425-b9020246.json");
        assertThat(session.get("file_path"))
                .isEqualTo("apifox://projects/9191073/modules/9120425/branches/9020246");
        assertThat(((Number) session.get("item_total")).intValue()).isEqualTo(2);
        String rawDetail = jdbc().queryForObject(
                "SELECT detail_json FROM mcp_operation_log WHERE action = 'IMPORT_UPLOAD' ORDER BY id DESC LIMIT 1",
                String.class);
        assertThat(rawDetail).doesNotContain(TOKEN);
        JsonNode detail = JSON.readTree(rawDetail);
        assertThat(detail.path("source").asString()).isEqualTo("APIFOX");
        assertThat(detail.path("apifoxProjectId").asLong()).isEqualTo(9191073L);
        assertThat(detail.path("apifoxModuleId").asLong()).isEqualTo(9120425L);
        assertThat(detail.path("apifoxBranchId").asLong()).isEqualTo(9020246L);
        assertThat(detail.path("count").asInt()).isEqualTo(2);

        MockApifoxServer.Capture exportCall = APIFOX.capture("POST", "/api/v1/projects/9191073/export-openapi");
        assertThat(exportCall.authorization()).isEqualTo("Bearer " + TOKEN);
        assertThat(exportCall.projectId()).isEqualTo("9191073");
        assertThat(exportCall.branchId()).isEqualTo("9020246");
        JsonNode exportBody = JSON.readTree(exportCall.body());
        assertThat(exportBody.path("moduleId").asLong()).isEqualTo(9120425L);
        assertThat(exportBody.path("scope").path("type").asString()).isEqualTo("ALL");

        MvcResult committed = mockMvc.perform(post(
                                "/api/v1/services/{sid}/imports/{iid}/commit", serviceId, importId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imported").value(2))
                .andReturn();
        assertThat(committed.getResponse().getContentAsString()).doesNotContain(TOKEN);
        mockMvc.perform(get("/api/v1/tools").param("serviceId", serviceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));

        // Same exported content on a new import is flagged duplicate after commit;
        // omitting branchId keeps the synthetic filename/path branch-free.
        MvcResult second = mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Apifox-Access-Token", TOKEN)
                        .content("{\"projectId\":9191073,\"moduleId\":9120425}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode secondData = JSON.readTree(second.getResponse().getContentAsString()).get("data");
        String secondImportId = secondData.get("importId").asString();
        assertThat(secondData.get("fileName").asString()).isEqualTo("apifox-9191073-9120425.json");
        assertThat(secondData.get("duplicateFile").asBoolean()).isTrue();
        assertThat(APIFOX.capture("POST", "/api/v1/projects/9191073/export-openapi").branchId()).isNull();
        assertThat(jdbc().queryForObject(
                        "SELECT file_path FROM mcp_import_session WHERE id = ?", String.class,
                        Long.parseLong(secondImportId)))
                .isEqualTo("apifox://projects/9191073/modules/9120425");
        mockMvc.perform(delete("/api/v1/services/{sid}/imports/{iid}", serviceId, secondImportId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000));
    }

    @Test
    void validatesRequestTokenAndMapsUpstreamFailures() throws Exception {
        String serviceId = createService("Apifox error target");
        String payload = "{\"projectId\":\"9191073\",\"moduleId\":\"9120425\"}";

        mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("accessToken"));
        assertThat(APIFOX.hitCount()).isZero();

        mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Apifox-Access-Token", TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("body"));

        mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Apifox-Access-Token", TOKEN)
                        .content("{\"projectId\":\"bad\",\"moduleId\":\"9120425\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("projectId"));
        mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Apifox-Access-Token", TOKEN)
                        .content("{\"projectId\":\"9191073\",\"moduleId\":\"0\",\"branchId\":\"-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("moduleId"));
        assertThat(APIFOX.hitCount()).isZero();

        mockMvc.perform(post("/api/v1/services/999999999/imports/apifox")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Apifox-Access-Token", TOKEN)
                        .content(payload))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));
        assertThat(APIFOX.hitCount()).isZero();

        record Failure(int status, int expectedCode, String field, String messagePart) {
        }
        List<Failure> failures = List.of(
                new Failure(401, 40001, "accessToken", "访问令牌"),
                new Failure(403, 40001, "projectId", "项目不存在"),
                new Failure(404, 40001, "moduleId", "模块不存在"),
                new Failure(400, 40001, "moduleId", "请求参数无效"),
                new Failure(500, 50002, null, "服务暂时不可用"));
        for (Failure failure : failures) {
            APIFOX.reset();
            APIFOX.respond("POST", "/api/v1/projects/9191073/export-openapi", failure.status(),
                    "{\"success\":false,\"errorMessage\":\"upstream-secret-" + TOKEN + "\"}");
            MvcResult result = mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("X-Apifox-Access-Token", TOKEN)
                            .content(payload))
                    .andReturn();
            String response = result.getResponse().getContentAsString();
            int httpStatus = result.getResponse().getStatus();
            JsonNode root = JSON.readTree(response);
            assertThat(httpStatus).as("upstream " + failure.status()).isEqualTo(
                    failure.expectedCode() == 50002 ? 502 : 400);
            assertThat(root.get("code").asInt()).as("upstream " + failure.status())
                    .isEqualTo(failure.expectedCode());
            assertThat(root.get("message").asString()).as("upstream " + failure.status())
                    .contains(failure.messagePart())
                    .doesNotContain("upstream-secret")
                    .doesNotContain(TOKEN);
            if (failure.field() != null) {
                assertThat(root.path("data").path("errors").get(0).path("field").asString())
                        .isEqualTo(failure.field());
            }
            assertThat(response).doesNotContain(TOKEN, "upstream-secret");
        }
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_import_session", Integer.class)).isZero();
    }

    @Test
    void rejectsEmptyAndOversizedApifoxExportsWithoutCreatingSession() throws Exception {
        String serviceId = createService("Apifox empty target");
        APIFOX.respond("POST", "/api/v1/projects/9191073/export-openapi", 200, """
                {"openapi":"3.0.1","info":{"title":"empty","version":"1"},"paths":{}}
                """);
        mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Apifox-Access-Token", TOKEN)
                        .content("{\"projectId\":\"9191073\",\"moduleId\":\"9120425\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("moduleId"))
                .andExpect(jsonPath("$.message").value("该 Apifox 模块没有可导入的 HTTP 接口"));
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_import_session", Integer.class)).isZero();

        String huge = "{\"openapi\":\"3.0.1\",\"info\":{\"title\":\"big\",\"version\":\"1\"},"
                + "\"paths\":{},\"pad\":\"" + "x".repeat(10 * 1024 * 1024) + "\"}";
        APIFOX.respond("POST", "/api/v1/projects/9191073/export-openapi", 200, huge);
        mockMvc.perform(post("/api/v1/services/{sid}/imports/apifox", serviceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Apifox-Access-Token", TOKEN)
                        .content("{\"projectId\":\"9191073\",\"moduleId\":\"9120425\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("moduleId"))
                .andExpect(jsonPath("$.message").value("Apifox 导出内容超过 10MB"));
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_import_session", Integer.class)).isZero();
    }

    @Test
    void rejectsDiscoveryCallsWithoutTokenOrWithInvalidIds() throws Exception {
        mockMvc.perform(get("/api/v1/apifox/projects"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("accessToken"));
        mockMvc.perform(get("/api/v1/apifox/projects/bad/modules")
                        .header("X-Apifox-Access-Token", TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("projectId"));
        mockMvc.perform(get("/api/v1/apifox/projects/9191073/modules")
                        .param("branchId", "0")
                        .header("X-Apifox-Access-Token", TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("branchId"));
        assertThat(APIFOX.hitCount()).isZero();

        APIFOX.respond("GET", "/api/v1/user-projects", 401, "{\"success\":false}");
        mockMvc.perform(get("/api/v1/apifox/projects")
                        .header("X-Apifox-Access-Token", TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("accessToken"));
    }

    private String createService(String name) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "apix");
        body.put("urlPrefix", "http://example.test");
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }

    private static String twoEndpointSpec() {
        return """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Apifox module A", "version": "1"},
                  "paths": {
                    "/pets/{id}": {
                      "get": {
                        "operationId": "getPet",
                        "summary": "Get a pet",
                        "parameters": [
                          {"name": "id", "in": "path", "required": true, "schema": {"type": "string"}}
                        ],
                        "responses": {
                          "200": {
                            "description": "ok",
                            "content": {"application/json": {"schema": {"type": "object"}, "example": {"ok": true}}}
                          }
                        }
                      }
                    },
                    "/pets": {
                      "post": {
                        "operationId": "createPet",
                        "summary": "Create a pet",
                        "requestBody": {
                          "required": true,
                          "content": {
                            "application/json": {
                              "schema": {"type": "object", "properties": {"name": {"type": "string"}}}
                            }
                          }
                        },
                        "responses": {"200": {"description": "ok"}}
                      }
                    }
                  }
                }
                """;
    }

}
