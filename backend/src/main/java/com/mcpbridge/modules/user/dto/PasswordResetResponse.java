package com.mcpbridge.modules.user.dto;

public record PasswordResetResponse(Long userId, String temporaryPassword) {
}
