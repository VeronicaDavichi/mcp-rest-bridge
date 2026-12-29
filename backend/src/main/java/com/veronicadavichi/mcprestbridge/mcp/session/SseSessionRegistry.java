package com.veronicadavichi.mcprestbridge.mcp.session;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Process-local registry for form-1 SSE connections. It also emits the 15s
 * keepalive comment and reaps sessions whose 30-minute sliding TTL expired.
 */
@Component
public class SseSessionRegistry implements InitializingBean, DisposableBean {

    public static final long KEEPALIVE_SECONDS = 15L;
    private static final Logger log = LoggerFactory.getLogger(SseSessionRegistry.class);

    private final ConcurrentHashMap<String, SseSession> sessions = new ConcurrentHashMap<>();
    private final McpSessionStore store;
    private final Clock clock;
    private ScheduledExecutorService scheduler;

    public SseSessionRegistry(McpSessionStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    @Override
    public void afterPropertiesSet() {
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mcp-sse-keepalive");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(
                this::keepAlive, KEEPALIVE_SECONDS, KEEPALIVE_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        for (SseSession session : sessions.values()) {
            forget(session);
        }
    }

    public void register(SseSession session) {
        sessions.put(session.record().sessionId(), session);
    }

    public SseSession get(String sessionId) {
        return sessions.get(sessionId);
    }

    public int size() {
        return sessions.size();
    }

    /** Client disconnected or request aborted: drop local and durable state without completing again. */
    public void forget(SseSession session) {
        if (session.markClosed()) {
            sessions.remove(session.record().sessionId());
            deleteQuietly(session.record().sessionId());
        }
    }

    /** Server-side termination (expiry, 10 A1 mismatches, failed write): close the stream too. */
    public void terminate(SseSession session, String reason) {
        if (session.markClosed()) {
            sessions.remove(session.record().sessionId());
            deleteQuietly(session.record().sessionId());
            log.info("Closing SSE session (tenantId={}, reason={})", session.record().tenantId(), reason);
            session.complete();
        }
    }

    private void deleteQuietly(String sessionId) {
        try {
            store.delete(sessionId);
        } catch (RuntimeException ex) {
            log.warn("Failed to delete SSE session from store: {}", ex.getClass().getSimpleName());
        }
    }

    private void keepAlive() {
        Instant now = clock.instant();
        for (SseSession session : sessions.values()) {
            if (session.closed()) {
                continue;
            }
            if (session.record().expired(now)) {
                terminate(session, "ttl-expired");
                continue;
            }
            if (!session.send(SseEmitter.event().comment("keepalive"))) {
                terminate(session, "keepalive-failed");
            }
        }
    }
}
