package com.veronicadavichi.mcprestbridge.notifications.dto;

import java.time.Instant;

public record NotificationView(
        Long id,
        String type,
        String title,
        String body,
        String targetType,
        Long targetId,
        String targetName,
        Long actorUserId,
        String actorName,
        Long requestId,
        boolean read,
        boolean dismissed,
        Instant createdAt,
        Instant readAt,
        Instant dismissedAt) {
}
