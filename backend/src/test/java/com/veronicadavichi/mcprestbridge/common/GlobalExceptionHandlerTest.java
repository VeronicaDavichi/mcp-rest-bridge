package com.veronicadavichi.mcprestbridge.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.NoHandlerFoundException;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void mapsNoHandlerFoundTo404EnvelopeWithTraceId() {
        ResponseEntity<ApiResponse<Object>> response =
                handler.handleNotFound(new NoHandlerFoundException("GET", "/api/v1/nope", new HttpHeaders()));

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(40401);
        assertThat(response.getBody().message()).isEqualTo("资源不存在");
        assertThat(response.getBody().traceId()).isNotBlank();
        assertThat(response.getHeaders().getFirst(TraceIdFilter.TRACE_ID_HEADER))
                .isEqualTo(response.getBody().traceId());
    }

    @Test
    void mapsBizExceptionDataAndUses502ForUpstreamUnavailable() {
        BizException conflict = new BizException(ErrorCode.CONFLICT, "版本冲突", Map.of("version", 3));
        ResponseEntity<ApiResponse<Object>> conflictResponse = handler.handleBiz(conflict);
        assertThat(conflictResponse.getStatusCode().value()).isEqualTo(409);
        assertThat(conflictResponse.getBody().code()).isEqualTo(40901);
        assertThat(conflictResponse.getBody().data()).isEqualTo(Map.of("version", 3));

        ResponseEntity<ApiResponse<Object>> upstreamResponse =
                handler.handleBiz(new BizException(ErrorCode.UPSTREAM_UNAVAILABLE));
        assertThat(upstreamResponse.getStatusCode().value()).isEqualTo(502);
        assertThat(upstreamResponse.getBody().code()).isEqualTo(50002);
    }
}
