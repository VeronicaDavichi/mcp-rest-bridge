package com.veronicadavichi.mcprestbridge.mcp.session;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryMcpSessionStore implements McpSessionStore {

    private final Clock clock;
    private final ConcurrentHashMap<String, SessionRecord> sessions = new ConcurrentHashMap<>();

    public MemoryMcpSessionStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void save(SessionRecord record) {
        sessions.put(record.sessionId(), record);
    }

    @Override
    public SessionRecord find(String sessionId) {
        SessionRecord record = sessions.get(sessionId);
        if (record == null) {
            return null;
        }
        if (record.expired(clock.instant())) {
            sessions.remove(sessionId);
            return null;
        }
        return record;
    }

    @Override
    public void delete(String sessionId) {
        sessions.remove(sessionId);
    }

    @Override
    public String mode() {
        return "memory";
    }
}
