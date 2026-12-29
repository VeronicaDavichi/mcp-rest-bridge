package com.veronicadavichi.mcprestbridge.modules.tenant.dto;

import java.time.Instant;

public record TenantView(
        Long id,
        String code,
        String name,
        String status,
        Instant expiresAt,
        Integer version,
        Instant createdAt,
        Instant updatedAt) {
}
