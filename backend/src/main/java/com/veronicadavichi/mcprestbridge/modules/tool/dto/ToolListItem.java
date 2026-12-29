package com.veronicadavichi.mcprestbridge.modules.tool.dto;

import java.time.Instant;

public record ToolListItem(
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
        Instant updatedAt) {
}
