package com.veronicadavichi.mcprestbridge.mcp.session;

/**
 * Session metadata storage selected by MCP_SESSION_STORE=redis|db|memory. The
 * live SSE stream itself is process-local; this store owns the 30-minute
 * sliding TTL and the principal binding used by A1.
 */
public interface McpSessionStore {

    void save(SessionRecord record);

    /** Returns null when missing or expired. */
    SessionRecord find(String sessionId);

    void delete(String sessionId);

    String mode();
}
