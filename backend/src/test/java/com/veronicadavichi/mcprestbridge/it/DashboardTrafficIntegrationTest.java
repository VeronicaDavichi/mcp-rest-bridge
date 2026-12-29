package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DashboardTrafficIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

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
    void overviewCountsLiveServicesAndToolsForCurrentTenantRegardlessOfEnabled() throws Exception {
        String s1 = createService("Overview one", true);
        createService("Overview two", false);
        Timestamp now = Timestamp.from(Instant.parse("2026-01-01T00:00:00Z"));
        insertTool(91_001L, 1L, Long.parseLong(s1), "t1", 0, now);
        insertTool(91_002L, 1L, Long.parseLong(s1), "t2", 0, now);
        insertTool(91_003L, 2L, Long.parseLong(s1), "t3", 0, now);
        insertTool(91_004L, 1L, Long.parseLong(s1), "deleted", 999, now);

        mockMvc.perform(get("/api/v1/dashboard/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andExpect(jsonPath("$.data.services").value(2))
                .andExpect(jsonPath("$.data.tools").value(2))
                .andExpect(jsonPath("$.data.resources").value(0))
                .andExpect(jsonPath("$.data.prompts").value(0));
    }

    @Test
    void trafficBucketsFillEmptyPointsAndExcludeOtherSourcesAndTenants() throws Exception {
        insertLog(1, 1, "MCP", "TOOLS_CALL", "SUCCESS", 100, "2026-01-01T10:15:00Z");
        insertLog(2, 1, "MCP", "TOOLS_CALL", "FAIL", 300, "2026-01-01T10:45:00Z");
        insertLog(3, 1, "MCP", "TOOLS_CALL", "SUCCESS", 50, "2026-01-02T00:10:00Z");
        insertLog(4, 1, "CONSOLE", "SERVICE_CREATE", "SUCCESS", 200, "2026-01-01T10:30:00Z");
        insertLog(5, 1, "MCP", "TOOLS_LIST", "SUCCESS", 999, "2026-01-01T10:30:00Z");
        insertLog(6, 2, "MCP", "TOOLS_CALL", "SUCCESS", 500, "2026-01-01T10:30:00Z");

        MvcResult hourly = mockMvc.perform(get("/api/v1/dashboard/traffic")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-01-03T00:00:00Z")
                        .param("granularity", "hour"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andExpect(jsonPath("$.data.from").value("2026-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.data.to").value("2026-01-03T00:00:00Z"))
                .andExpect(jsonPath("$.data.granularity").value("hour"))
                .andExpect(jsonPath("$.data.points.length()").value(48))
                .andReturn();
        JsonNode points = JSON.readTree(hourly.getResponse().getContentAsString())
                .get("data").get("points");
        JsonNode ten = point(points, "2026-01-01 10:00:00");
        assertThat(ten.get("calls").asLong()).isEqualTo(2);
        assertThat(ten.get("failures").asLong()).isEqualTo(1);
        assertThat(ten.get("avgDurationMs").asLong()).isEqualTo(200);
        JsonNode empty = point(points, "2026-01-01 00:00:00");
        assertThat(empty.get("calls").asLong()).isZero();
        assertThat(empty.get("failures").asLong()).isZero();
        assertThat(empty.get("avgDurationMs").asLong()).isZero();
        JsonNode midnight = point(points, "2026-01-02 00:00:00");
        assertThat(midnight.get("calls").asLong()).isEqualTo(1);
        assertThat(midnight.get("avgDurationMs").asLong()).isEqualTo(50);

        mockMvc.perform(get("/api/v1/dashboard/traffic")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-01-03T00:00:00Z")
                        .param("granularity", "day"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.points.length()").value(2))
                .andExpect(jsonPath("$.data.points[0].bucketStart").value("2026-01-01 00:00:00"))
                .andExpect(jsonPath("$.data.points[0].calls").value(2))
                .andExpect(jsonPath("$.data.points[0].failures").value(1))
                .andExpect(jsonPath("$.data.points[0].avgDurationMs").value(200))
                .andExpect(jsonPath("$.data.points[1].bucketStart").value("2026-01-02 00:00:00"))
                .andExpect(jsonPath("$.data.points[1].calls").value(1))
                .andExpect(jsonPath("$.data.points[1].avgDurationMs").value(50));
    }

    @Test
    void trafficDefaultsAndRangeValidation() throws Exception {
        MvcResult defaults = mockMvc.perform(get("/api/v1/dashboard/traffic"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.granularity").value("day"))
                .andReturn();
        JsonNode data = JSON.readTree(defaults.getResponse().getContentAsString()).get("data");
        Instant from = Instant.parse(data.get("from").asString());
        Instant to = Instant.parse(data.get("to").asString());
        assertThat(Duration.between(from, to)).isEqualTo(Duration.ofDays(7));
        assertThat(data.get("points").size()).isGreaterThanOrEqualTo(7);

        mockMvc.perform(get("/api/v1/dashboard/traffic")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-01-08T00:00:00Z")
                        .param("granularity", "hour"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.points.length()").value(168));
        mockMvc.perform(get("/api/v1/dashboard/traffic")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-01-08T00:00:01Z")
                        .param("granularity", "hour"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(get("/api/v1/dashboard/traffic")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-04-01T00:00:00Z")
                        .param("granularity", "day"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/dashboard/traffic")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-04-01T00:00:01Z")
                        .param("granularity", "day"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(get("/api/v1/dashboard/traffic")
                        .param("from", "2026-01-03T00:00:00Z")
                        .param("to", "2026-01-01T00:00:00Z"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(get("/api/v1/dashboard/traffic").param("granularity", "week"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(get("/api/v1/dashboard/traffic").param("from", "not-a-date"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("from"));
    }

    private static JsonNode point(JsonNode points, String bucketStart) {
        for (JsonNode point : points) {
            if (point.get("bucketStart").asString().equals(bucketStart)) {
                return point;
            }
        }
        throw new AssertionError("Missing point " + bucketStart);
    }

    private void insertLog(
            long id, long tenantId, String source, String action, String result,
            Integer durationMs, String createdAt) {
        jdbc().update("""
                INSERT INTO mcp_operation_log (
                    id, tenant_id, source, action, result, duration_ms, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)""",
                id, tenantId, source, action, result, durationMs, Timestamp.from(Instant.parse(createdAt)));
    }

    private void insertTool(
            long id, long tenantId, long serviceId, String name, long deletedSeq, Timestamp now) {
        jdbc().update("""
                INSERT INTO mcp_tool (
                    id, tenant_id, service_id, name, name_norm, http_method, origin_path,
                    enabled, param_count, created_at, updated_at, version, deleted_seq
                ) VALUES (?, ?, ?, ?, ?, 'GET', '/echo', TRUE, 0, ?, ?, 0, ?)""",
                id, tenantId, serviceId, name, name, now, now, deletedSeq);
    }

    private String createService(String name, boolean enabled) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", "dash");
        body.put("urlPrefix", "http://example.test");
        body.put("enabled", enabled);
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString()).get("data").get("id").asString();
    }
}
