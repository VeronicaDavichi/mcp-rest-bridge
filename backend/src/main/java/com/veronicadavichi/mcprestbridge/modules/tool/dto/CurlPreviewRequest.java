package com.veronicadavichi.mcprestbridge.modules.tool.dto;

public record CurlPreviewRequest(
        Integer seq,
        String httpMethod,
        String serviceId,
        String path,
        ToolRequestInput request) {
}
