package com.mcpbridge.modules.tool.dto;

public record CurlPreviewRequest(
        Integer seq,
        String httpMethod,
        String serviceId,
        String path,
        ToolRequestInput request) {
}
