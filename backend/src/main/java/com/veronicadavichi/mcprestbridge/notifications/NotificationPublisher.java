package com.veronicadavichi.mcprestbridge.notifications;

/**
 * Port consumed by 010. 011's {@code NotificationService.publish(event)} will
 * implement it (after-commit async fan-out to mcp_user_notification rows).
 */
public interface NotificationPublisher {

    void publish(NotificationEvent event);
}
