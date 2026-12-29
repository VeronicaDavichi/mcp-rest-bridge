package com.veronicadavichi.mcprestbridge.modules.access.dto;

import java.time.Instant;
import java.util.List;

public record ApiKeyView(
        Long id,
        String name,
        String description,
        String tokenPrefix,
        String status,
        String scopeMode,
        Instant expiresAt,
        boolean neverExpires,
        List<String> serviceIds,
        Instant lastUsedAt,
        String lastUsedIp,
        Long userId,
        String userDisplayName,
        Instant createdAt,
        Instant updatedAt) {
}
