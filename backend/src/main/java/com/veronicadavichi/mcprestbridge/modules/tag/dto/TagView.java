package com.veronicadavichi.mcprestbridge.modules.tag.dto;

import java.time.Instant;

public record TagView(
        Long id,
        String name,
        String color,
        int version,
        int serviceCount,
        Instant createdAt,
        Instant updatedAt) {
}
