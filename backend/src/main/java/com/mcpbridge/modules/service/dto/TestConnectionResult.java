package com.mcpbridge.modules.service.dto;

public record TestConnectionResult(
        boolean reachable,
        Integer statusCode,
        long durationMs,
        String bodyPreview,
        TestConnectionError error) {
}
