package com.veronicadavichi.mcprestbridge.modules.tool.dto;

import java.time.Instant;

public record ToolDetail(
        Long id,
        String name,
        String description,
        String httpMethod,
        Long serviceId,
        String serviceName,
        String originPath,
        String mcpPath,
        boolean enabled,
        int paramCount,
        int version,
        Instant createdAt,
        Instant updatedAt,
        ToolRequestView request,
        ToolResponseView response) {
}
