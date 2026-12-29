package com.veronicadavichi.mcprestbridge.modules.access.dto;

import java.time.Instant;

public record AgentTokenView(
        Long id,
        String name,
        String tokenPrefix,
        String status,
        Instant expiresAt,
        Instant lastUsedAt,
        String lastUsedIp,
        Long ownerUserId,
        String ownerDisplayName,
        Instant createdAt,
        Instant updatedAt) {
}
