package com.veronicadavichi.mcprestbridge.notifications.dto;

import java.time.Instant;

public record NotificationDismissResult(Long id, Instant dismissedAt) {
}
