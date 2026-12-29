package com.veronicadavichi.mcprestbridge.notifications.dto;

import java.time.Instant;

public record NotificationReadResult(Long id, Instant readAt) {
}
