package com.veronicadavichi.mcprestbridge.modules.change.dto;

import java.time.Instant;

public record ChangeRequestSubmitResponse(
        Long id, String status, Integer baseVersion, Instant createdAt) {
}
