package com.veronicadavichi.mcprestbridge.common;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record ApiResponse<T>(int code, String message, T data, String traceId) {

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(
                ErrorCode.SUCCESS.code(),
                ErrorCode.SUCCESS.defaultMessage(),
                data,
                TraceIdFilter.currentOrCreate());
    }

    public static <T> ApiResponse<T> partial(T data) {
        return new ApiResponse<>(
                ErrorCode.PARTIAL_SUCCESS.code(),
                ErrorCode.PARTIAL_SUCCESS.defaultMessage(),
                data,
                TraceIdFilter.currentOrCreate());
    }

    public static <T> ApiResponse<T> of(ErrorCode code, String message, T data) {
        return new ApiResponse<>(code.code(), message, data, TraceIdFilter.currentOrCreate());
    }
}
