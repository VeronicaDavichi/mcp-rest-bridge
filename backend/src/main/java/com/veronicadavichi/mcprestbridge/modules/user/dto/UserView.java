package com.veronicadavichi.mcprestbridge.modules.user.dto;

import java.time.Instant;

public record UserView(
        Long id,
        String username,
        String displayName,
        String role,
        String status,
        String email,
        boolean mustChangePassword,
        Instant lastLoginAt,
        Instant createdAt,
        Instant updatedAt,
        Integer version) {
}
