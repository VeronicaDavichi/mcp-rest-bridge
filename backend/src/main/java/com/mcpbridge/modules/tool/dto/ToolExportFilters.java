package com.mcpbridge.modules.tool.dto;

public record ToolExportFilters(
        String keyword,
        String httpMethod,
        String serviceId,
        String path,
        Boolean enabled) {
}
