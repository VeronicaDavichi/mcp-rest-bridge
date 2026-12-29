package com.veronicadavichi.mcprestbridge.modules.tool.dto;

public record ToolExportFilters(
        String keyword,
        String httpMethod,
        String serviceId,
        String path,
        Boolean enabled) {
}
