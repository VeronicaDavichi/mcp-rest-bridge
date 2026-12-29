package com.veronicadavichi.mcprestbridge.modules.change.dto;

import java.time.Instant;

public record ChangeRequestApproveResponse(
        Long id, String status, Long appliedObjectId, Instant appliedAt) {
}
