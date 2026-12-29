package com.mcpbridge.notifications.dto;

import java.time.Instant;

public record NotificationReadResult(Long id, Instant readAt) {
}
