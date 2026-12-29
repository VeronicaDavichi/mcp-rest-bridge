package com.veronicadavichi.mcprestbridge.mcp.session;

import com.veronicadavichi.mcprestbridge.mcp.runtime.TenantMcpBundle;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** One live form-1 SSE connection: principal-bound metadata, bundle snapshot and emitter. */
public final class SseSession {

    private final SseEmitter emitter;
    private final TenantMcpBundle bundle;
    private volatile SessionRecord record;
    private final AtomicInteger mismatches = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();

    public SseSession(SessionRecord record, TenantMcpBundle bundle, SseEmitter emitter) {
        this.record = record;
        this.bundle = bundle;
        this.emitter = emitter;
    }

    public SessionRecord record() {
        return record;
    }

    public TenantMcpBundle bundle() {
        return bundle;
    }

    public SseEmitter emitter() {
        return emitter;
    }

    public void touch(Instant now) {
        this.record = record.touched(now);
    }

    public int incrementMismatch() {
        return mismatches.incrementAndGet();
    }

    public void resetMismatch() {
        mismatches.set(0);
    }

    public boolean markClosed() {
        return closed.compareAndSet(false, true);
    }

    public boolean closed() {
        return closed.get();
    }

    /** Serialized writes keep keepalives and POST-triggered messages from interleaving. */
    public synchronized boolean send(SseEmitter.SseEventBuilder event) {
        if (closed.get()) {
            return false;
        }
        try {
            emitter.send(event);
            return true;
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    public void complete() {
        try {
            emitter.complete();
        } catch (RuntimeException ignored) {
            // already closed
        }
    }
}
