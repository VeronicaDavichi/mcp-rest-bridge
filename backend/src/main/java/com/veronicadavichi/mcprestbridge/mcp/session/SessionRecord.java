package com.veronicadavichi.mcprestbridge.mcp.session;

import java.time.Duration;
import java.time.Instant;

/** Durable metadata for a form-1 SSE session (M9). */
public record SessionRecord(
        String sessionId,
        long tenantId,
        long userId,
        long tokenId,
        String transport,
        String negotiatedVersion,
        Instant createdAt,
        Instant lastSeenAt,
        Instant expiresAt) {

    public static final Duration TTL = Duration.ofMinutes(30);

    public SessionRecord touched(Instant now) {
        return new SessionRecord(
                sessionId, tenantId, userId, tokenId, transport, negotiatedVersion,
                createdAt, now, now.plus(TTL));
    }

    public boolean expired(Instant now) {
        return expiresAt == null || !expiresAt.isAfter(now);
    }
}
