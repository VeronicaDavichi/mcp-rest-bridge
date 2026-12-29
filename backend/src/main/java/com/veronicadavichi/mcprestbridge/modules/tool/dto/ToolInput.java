package com.veronicadavichi.mcprestbridge.modules.tool.dto;

public record ToolInput(
        String name,
        String description,
        String httpMethod,
        String serviceId,
        String originPath,
        String mcpPath,
        ToolRequestInput request,
        ToolResponseInput response,
        Integer version) {
}
