package com.veronicadavichi.mcprestbridge.modules.auth.dto;

public record MeResponse(
        Long userId,
        String username,
        String displayName,
        String role,
        Long tenantId,
        String tenantCode,
        boolean mustChangePassword,
        String accessChangeMode) {
}
