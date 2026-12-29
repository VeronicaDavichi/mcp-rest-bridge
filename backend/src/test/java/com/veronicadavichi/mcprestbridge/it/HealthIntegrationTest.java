package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 012 O6: public /healthz and /readyz outside the management envelope. */
class HealthIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    @Test
    void healthIsPublicAndReadyProbesDbRedisAndFlyway() throws Exception {
        MvcResult health = mockMvc.perform(get("/healthz").header("X-Trace-Id", "health-trace-1"))
                .andReturn();
        assertThat(health.getResponse().getStatus()).isEqualTo(200);
        assertThat(health.getResponse().getContentType()).contains(MediaType.APPLICATION_JSON_VALUE);
        assertThat(health.getResponse().getHeader("X-Trace-Id")).isEqualTo("health-trace-1");
        JsonNode healthBody = JSON.readTree(health.getResponse().getContentAsString());
        assertThat(healthBody.get("status").asString()).isEqualTo("UP");
        assertThat(healthBody.has("code")).isFalse();
        assertThat(healthBody.has("message")).isFalse();
        assertThat(healthBody.has("traceId")).isFalse();

        MvcResult ready = mockMvc.perform(get("/readyz")).andReturn();
        assertThat(ready.getResponse().getStatus()).isEqualTo(200);
        assertThat(ready.getResponse().getContentType()).contains(MediaType.APPLICATION_JSON_VALUE);
        assertThat(ready.getResponse().getHeader("X-Trace-Id")).isNotBlank();
        JsonNode readyBody = JSON.readTree(ready.getResponse().getContentAsString());
        assertThat(readyBody.get("status").asString()).isEqualTo("UP");
        assertThat(readyBody.get("checks").get("db").asString()).isEqualTo("UP");
        assertThat(readyBody.get("checks").get("redis").asString()).isEqualTo("UP");
        assertThat(readyBody.get("checks").get("flyway").asString()).isEqualTo("UP");
        assertThat(readyBody.has("code")).isFalse();
    }
}
