package com.veronicadavichi.mcprestbridge.mcp.protocol;

import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Local cancellation table for form 1/2 (M18): key = tokenId + JSON-RPC id.
 * The 007 runtime registers in-flight calls and consumes these marks; 006 only
 * records {@code notifications/cancelled} (initialize is never cancellable).
 */
@Component
public class McpCancellationRegistry {

    private static final long RETENTION_MILLIS = 5 * 60 * 1000L;
    private final ConcurrentHashMap<String, Long> cancelled = new ConcurrentHashMap<>();
    private final java.util.Set<String> inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public void begin(Long tokenId, JsonNode requestId) {
        if (requestId != null && !requestId.isNull()) {
            inFlight.add(key(tokenId, requestId));
        }
    }

    public void end(Long tokenId, JsonNode requestId) {
        if (requestId != null && !requestId.isNull()) {
            inFlight.remove(key(tokenId, requestId));
        }
    }

    public boolean isInFlight(Long tokenId, JsonNode requestId) {
        return requestId != null && !requestId.isNull() && inFlight.contains(key(tokenId, requestId));
    }

    public void cancel(Long tokenId, JsonNode requestId) {
        if (requestId == null || requestId.isNull()) {
            return;
        }
        cancelled.put(key(tokenId, requestId), System.currentTimeMillis());
        long cutoff = System.currentTimeMillis() - RETENTION_MILLIS;
        cancelled.entrySet().removeIf(entry -> entry.getValue() < cutoff);
    }

    public boolean isCancelled(Long tokenId, JsonNode requestId) {
        if (requestId == null || requestId.isNull()) {
            return false;
        }
        Long at = cancelled.get(key(tokenId, requestId));
        return at != null && at >= System.currentTimeMillis() - RETENTION_MILLIS;
    }

    public void clear(Long tokenId, JsonNode requestId) {
        if (requestId != null && !requestId.isNull()) {
            cancelled.remove(key(tokenId, requestId));
        }
    }

    public static String key(Long tokenId, JsonNode requestId) {
        long token = tokenId == null ? 0L : tokenId;
        String id = requestId.isString() ? "s:" + requestId.asString() : "n:" + requestId.toString();
        return token + "|" + id;
    }
}
