package com.veronicadavichi.mcprestbridge.infra.util;

import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/**
 * detail_json is a whitelist projection, never a copy of request bodies,
 * headers, arguments or credentials.
 */
public final class AuditDetails {

    private static final Set<String> ALLOWED_KEYS = Set.of(
            "id", "name", "result", "code", "errorCode", "httpStatus", "isError",
            "keys", "count", "version", "status", "enabled", "serviceId", "toolId",
            "targetId", "targetType", "durationMs", "success", "failed", "created",
            "updated", "deleted", "toolCount", "from", "to", "granularity",
            "requested", "successCount", "failedCount", "mergedCount", "affectedServiceCount",
            "total", "imported", "overwritten", "warningCount",
            // 016 Apifox import source: no token, only marker and external selection IDs.
            "source", "apifoxProjectId", "apifoxModuleId", "apifoxBranchId",
            "userId", "role", "neverExpires", "scopeMode", "permanent",
            // 008 BLOB_FETCH: host+path only (never query/userinfo/content), byte count and reason tag.
            "host", "path", "bytes", "reason", "action");
    private static final JsonMapper MAPPER = JacksonConfig.mapperForTests();

    private AuditDetails() {
    }

    public static Map<String, Object> sanitize(Map<String, ?> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, Object> safe = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (key == null || !ALLOWED_KEYS.contains(key) || value == null) {
                return;
            }
            Object sanitized = sanitizeValue(value);
            if (sanitized != null) {
                safe.put(key, sanitized);
            }
        });
        return safe;
    }

    public static String toJson(Map<String, ?> raw) {
        Map<String, Object> safe = sanitize(raw);
        if (safe.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(safe);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Unable to serialize audit detail", ex);
        }
    }

    private static Object sanitizeValue(Object value) {
        if (value instanceof String text) {
            return LogSanitizer.sanitize(text);
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> list = new ArrayList<>();
            for (Object item : collection) {
                Object sanitized = sanitizeValue(item);
                if (sanitized != null) {
                    list.add(sanitized);
                }
            }
            return list;
        }
        return null;
    }
}
