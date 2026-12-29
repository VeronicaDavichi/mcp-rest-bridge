package com.veronicadavichi.mcprestbridge.it;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.config.ConfigCache;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupService;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class ApplicationSmokeTest extends AbstractIntegrationTest {

    @Autowired
    private Environment environment;

    @Autowired
    private ConfigCache configCache;

    @Autowired
    private CleanupService cleanupService;

    @Autowired
    private AuditBatchWriter auditBatchWriter;

    @Autowired
    @Qualifier("mcpAsync")
    private ThreadPoolTaskExecutor mcpAsync;

    @Test
    void fullContextBootsWithSeededSchemaAndAllFoundationBeans() {
        assertThat(environment.getProperty("MCP_DB_DIALECT")).isEqualTo(TEST_DIALECT);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = TRUE", Integer.class)).isEqualTo(5);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_tenant WHERE id = 1 AND code = 'default'", Integer.class)).isEqualTo(1);
        // Seed tag contents are verified against isolated clean databases in
        // SchemaMigrationContractTest; integration tests intentionally clear mcp_tag.
        assertThat(configCache).isNotNull();
        assertThat(cleanupService).isNotNull();
        assertThat(auditBatchWriter).isNotNull();
        assertThat(mcpAsync.getCorePoolSize()).isEqualTo(4);
    }

    @Test
    void unknownRouteReturnsEnvelopeAndTraceHeaderThroughRealHttp() {
        given(http())
                .header("X-Trace-Id", "it-http-trace")
                .when()
                .get("/api/v1/route-that-does-not-exist")
                .then()
                .statusCode(404)
                .header("X-Trace-Id", "it-http-trace")
                .body("code", equalTo(40401))
                .body("traceId", equalTo("it-http-trace"))
                .body("message", equalTo("资源不存在"));
    }

    @Test
    void unknownRouteReturnsTheSameEnvelopeThroughMockMvc() throws Exception {
        mockMvc.perform(get("/api/v1/route-that-does-not-exist").header("X-Trace-Id", "it-mock-trace"))
                .andExpect(status().isNotFound())
                .andExpect(header().string("X-Trace-Id", "it-mock-trace"))
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(jsonPath("$.traceId").value("it-mock-trace"));
    }

    @Test
    void missingTraceHeaderIsReplacedByAGeneratedTraceId() {
        String traceId = given(http())
                .when()
                .get("/api/v1/route-that-does-not-exist")
                .then()
                .statusCode(404)
                .extract()
                .header("X-Trace-Id");
        assertThat(traceId).matches("[0-9a-f]{32}");
    }
}
