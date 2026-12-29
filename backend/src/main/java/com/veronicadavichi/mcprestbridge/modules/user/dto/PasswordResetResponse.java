package com.veronicadavichi.mcprestbridge.modules.user.dto;

public record PasswordResetResponse(Long userId, String temporaryPassword) {
}
