package com.veronicadavichi.mcprestbridge.infra.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.veronicadavichi.mcprestbridge.infra.service.ReadinessService;

class HealthControllerTest {

    @Test
    void readyReturns200WithChecksWhenUpAnd503WithChecksWhenDown() throws Exception {
        ReadinessService readiness = mock(ReadinessService.class);
        when(readiness.health()).thenReturn(Map.of("status", "UP"));
        LinkedHashMap<String, String> up = new LinkedHashMap<>();
        up.put("db", "UP");
        up.put("redis", "UP");
        up.put("flyway", "UP");
        when(readiness.check()).thenReturn(new ReadinessService.CheckResult(true, up));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new HealthController(readiness)).build();

        mockMvc.perform(get("/healthz"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.code").doesNotExist())
                .andExpect(jsonPath("$.traceId").doesNotExist());
        mockMvc.perform(get("/readyz"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.checks.db").value("UP"))
                .andExpect(jsonPath("$.checks.redis").value("UP"))
                .andExpect(jsonPath("$.checks.flyway").value("UP"))
                .andExpect(jsonPath("$.code").doesNotExist());

        LinkedHashMap<String, String> down = new LinkedHashMap<>();
        down.put("db", "DOWN");
        down.put("redis", "UP");
        down.put("flyway", "DOWN");
        when(readiness.check()).thenReturn(new ReadinessService.CheckResult(false, down));
        mockMvc.perform(get("/readyz"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.checks.db").value("DOWN"))
                .andExpect(jsonPath("$.checks.redis").value("UP"))
                .andExpect(jsonPath("$.checks.flyway").value("DOWN"))
                .andExpect(jsonPath("$.code").doesNotExist());
    }
}
