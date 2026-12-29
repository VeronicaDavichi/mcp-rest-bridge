package com.veronicadavichi.mcprestbridge.modules.access.dto;

import java.time.Instant;

public record AgentTokenCreateRequest(
        String name, String description, Instant expiresAt, Boolean neverExpires) {
}
