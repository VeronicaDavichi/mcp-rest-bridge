package com.veronicadavichi.mcprestbridge.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

class WebContractMockMvcTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .addFilters(new TraceIdFilter())
                .build();
    }

    @Test
    void successEnvelopeAndTraceHeaderEchoValidIncomingTrace() throws Exception {
        MvcResult result = mockMvc.perform(get("/test/ok").header("X-Trace-Id", "trace-abc-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andExpect(jsonPath("$.message").value("OK"))
                .andExpect(jsonPath("$.data.hello").value("world"))
                .andExpect(jsonPath("$.traceId").value("trace-abc-123"))
                .andReturn();

        assertThat(result.getResponse().getHeader("X-Trace-Id")).isEqualTo("trace-abc-123");
    }

    @Test
    void invalidIncomingTraceIsReplacedByGenerated32HexId() throws Exception {
        MvcResult result = mockMvc.perform(get("/test/ok").header("X-Trace-Id", "bad value!"))
                .andExpect(status().isOk())
                .andReturn();

        String traceId = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getHeader("X-Trace-Id")).matches("[0-9a-f]{32}");
        assertThat(traceId).doesNotContain("bad value!");
    }

    @Test
    void bizExceptionKeepsHttpStatusDataAndTraceHeader() throws Exception {
        MvcResult result = mockMvc.perform(get("/test/biz"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.data.current.version").value(2))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andReturn();
        String body = result.getResponse().getContentAsString();
        String traceId = body.replaceAll("(?s).*\"traceId\":\"([^\"]+)\".*", "$1");
        assertThat(result.getResponse().getHeader("X-Trace-Id")).isEqualTo(traceId);
    }

    @Test
    void validationErrorsAreSortedAndReturn40001() throws Exception {
        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"count\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("count"))
                .andExpect(jsonPath("$.data.errors[1].field").value("name"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void malformedJsonReturns40001WithBodyField() throws Exception {
        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("body"));
    }

    @Test
    void wrongMethodAndMediaTypeUseDedicatedErrorCodes() throws Exception {
        mockMvc.perform(post("/test/ok"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value(40500));

        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("plain text"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(41500));
    }

    @Test
    void unhandledExceptionReturns50001WithoutStackTrace() throws Exception {
        MvcResult result = mockMvc.perform(get("/test/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(50001))
                .andExpect(jsonPath("$.message").value("服务器内部错误"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain("secret-stack-detail", "java.lang.RuntimeException");
        assertThat(result.getResponse().getHeader("X-Trace-Id")).isNotBlank();
    }

    @RestController
    @RequestMapping("/test")
    static class TestController {

        @GetMapping("/ok")
        public ApiResponse<Map<String, Object>> ok() {
            return ApiResponse.success(Map.of("hello", "world"));
        }

        @GetMapping("/biz")
        public ApiResponse<Object> biz() {
            throw new BizException(
                    ErrorCode.CONFLICT, "版本冲突", Map.of("current", Map.of("id", 5L, "version", 2)));
        }

        @PostMapping("/validate")
        public ApiResponse<Void> validate(@Valid @RequestBody Payload payload) {
            return ApiResponse.success(null);
        }

        @GetMapping("/boom")
        public ApiResponse<Void> boom() {
            throw new RuntimeException("secret-stack-detail");
        }
    }

    record Payload(@NotBlank String name, @Min(1) Integer count) {
    }
}
