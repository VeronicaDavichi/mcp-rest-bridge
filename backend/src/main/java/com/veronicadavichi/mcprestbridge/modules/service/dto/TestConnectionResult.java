package com.veronicadavichi.mcprestbridge.modules.service.dto;

public record TestConnectionResult(
        boolean reachable,
        Integer statusCode,
        long durationMs,
        String bodyPreview,
        TestConnectionError error) {
}
