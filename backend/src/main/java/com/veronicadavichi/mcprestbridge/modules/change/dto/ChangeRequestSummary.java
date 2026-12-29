package com.veronicadavichi.mcprestbridge.modules.change.dto;

import java.time.Instant;

public record ChangeRequestSummary(
        Long id,
        String targetType,
        String action,
        Long targetId,
        Long parentServiceId,
        String targetName,
        Integer baseVersion,
        String status,
        Long requesterUserId,
        String requesterName,
        Instant createdAt,
        Instant reviewedAt,
        Long reviewerUserId,
        String reviewerName) {
}
