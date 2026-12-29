package com.veronicadavichi.mcprestbridge.notifications;

import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import org.springframework.stereotype.Component;

/**
 * Bounded in-memory observer of committed notification events (diagnostics and
 * 010 tests). NotificationService records here synchronously in afterCommit,
 * then fans the same event out asynchronously into mcp_user_notification.
 */
@Component
public class RecordingNotificationPublisher {

    private static final int MAX_EVENTS = 1000;
    private final Deque<NotificationEvent> events = new ConcurrentLinkedDeque<>();

    public void record(NotificationEvent event) {
        events.addLast(event);
        while (events.size() > MAX_EVENTS) {
            events.pollFirst();
        }
    }

    public List<NotificationEvent> events() {
        return List.copyOf(events);
    }

    public void clear() {
        events.clear();
    }
}
