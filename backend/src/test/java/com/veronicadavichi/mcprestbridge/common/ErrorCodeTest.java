package com.veronicadavichi.mcprestbridge.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ErrorCodeTest {

    @Test
    void mapsCodesToMirroredHttpStatusesWithUpstreamException() {
        for (ErrorCode code : ErrorCode.values()) {
            if (code == ErrorCode.UPSTREAM_UNAVAILABLE) {
                assertThat(code.httpStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
            } else {
                assertThat(code.httpStatus().value()).isEqualTo(code.code() / 100);
            }
        }
        assertThat(ErrorCode.METHOD_NOT_ALLOWED.httpStatus()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(ErrorCode.MEDIA_TYPE_NOT_SUPPORTED.httpStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }

    @Test
    void exposesTheFiveDigitCodes() {
        assertThat(ErrorCode.SUCCESS.code()).isEqualTo(20000);
        assertThat(ErrorCode.PARTIAL_SUCCESS.code()).isEqualTo(20001);
        assertThat(ErrorCode.VALIDATION_ERROR.code()).isEqualTo(40001);
        assertThat(ErrorCode.CONFLICT.code()).isEqualTo(40901);
        assertThat(ErrorCode.INTERNAL_ERROR.code()).isEqualTo(50001);
        assertThat(ErrorCode.UPSTREAM_UNAVAILABLE.httpStatus().value()).isEqualTo(502);
    }
}
