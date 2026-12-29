package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

/** 012 O6: in jwt mode the probe endpoints stay public (no JWT / agent token). */
class HealthJwtIntegrationTest extends AbstractJwtIntegrationTest {

    @Test
    void probesDoNotRequireConsoleOrAgentCredentials() throws Exception {
        MvcResult health = mockMvc.perform(get("/healthz")).andReturn();
        assertThat(health.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(health).get("status").asString()).isEqualTo("UP");

        MvcResult ready = mockMvc.perform(get("/readyz")).andReturn();
        assertThat(ready.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(ready).get("status").asString()).isEqualTo("UP");
        assertThat(body(ready).get("checks").get("db").asString()).isEqualTo("UP");
        assertThat(body(ready).get("checks").get("redis").asString()).isEqualTo("UP");
    }
}
