package com.veronicadavichi.mcprestbridge.modules.config.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.scheduling.support.CronExpression;
import tools.jackson.databind.JsonNode;

/**
 * The 11 page-managed configuration keys (010). This whitelist is the single
 * source for type, default, range/enum and cron validation; env keys live in
 * EnvProperties and never appear here.
 */
public final class ConfigRegistry {

    public enum Kind {
        INT, BOOL, ENUM, STRING
    }

    public record Definition(
            String key,
            Kind kind,
            String defaultValue,
            Integer min,
            Integer max,
            Set<String> allowed,
            boolean cron,
            boolean tenantScoped) {

        public Object defaultTyped() {
            return typed(this, defaultValue);
        }
    }

    public static final String ACCESS_CHANGE_MODE = "access.change_mode";
    public static final String CONSOLE_JWT_TTL_MINUTES = "auth.console_jwt_ttl_minutes";
    public static final String FILE_INTERFACE_ENABLED = "mcp.file_interface_enabled";
    public static final String UPSTREAM_TIMEOUT_MS = "mcp.upstream_timeout_ms";
    public static final String LOG_RETENTION_DAYS = "log.retention_days";
    public static final String NOTIFY_RETENTION_DAYS = "notify.retention_days";
    public static final String IMPORT_MAX_FILE_MB = "import.max_file_mb";
    public static final String ARTIFACT_SIZE_WARN_MB = "artifact.size_warn_mb";
    public static final String ARTIFACT_TTL_HOURS = "artifact.ttl_hours";
    public static final String ARTIFACT_URL_TTL_MINUTES = "artifact.url_ttl_minutes";
    public static final String ARTIFACT_CLEANUP_CRON = "artifact.cleanup_cron";

    private static final List<Definition> DEFINITIONS = List.of(
            new Definition(ACCESS_CHANGE_MODE, Kind.ENUM, "SIMPLE", null, null,
                    Set.of("SIMPLE", "APPROVAL"), false, true),
            new Definition(CONSOLE_JWT_TTL_MINUTES, Kind.INT, "10080", 5, 43200, null, false, true),
            new Definition(FILE_INTERFACE_ENABLED, Kind.BOOL, "true", null, null, null, false, true),
            new Definition(UPSTREAM_TIMEOUT_MS, Kind.INT, "15000", 500, 19000, null, false, true),
            new Definition(LOG_RETENTION_DAYS, Kind.INT, "180", 1, 3650, null, false, true),
            new Definition(NOTIFY_RETENTION_DAYS, Kind.INT, "30", 1, 365, null, false, true),
            new Definition(IMPORT_MAX_FILE_MB, Kind.INT, "10", 1, 100, null, false, true),
            new Definition(ARTIFACT_SIZE_WARN_MB, Kind.INT, "20", 1, 1024, null, false, true),
            new Definition(ARTIFACT_TTL_HOURS, Kind.INT, "168", 1, 720, null, false, true),
            new Definition(ARTIFACT_URL_TTL_MINUTES, Kind.INT, "15", 1, 1440, null, false, true),
            // Cleanup is cross-tenant and scheduled once; a per-tenant cron would be meaningless.
            new Definition(ARTIFACT_CLEANUP_CRON, Kind.STRING, "0 30 3 * * ?", null, null, null, true, false));

    private static final Map<String, Definition> BY_KEY = new LinkedHashMap<>();
    private static final Map<String, String> DEFAULTS = new LinkedHashMap<>();

    static {
        for (Definition definition : DEFINITIONS) {
            BY_KEY.put(definition.key(), definition);
            DEFAULTS.put(definition.key(), definition.defaultValue());
        }
    }

    private ConfigRegistry() {
    }

    public static List<Definition> definitions() {
        return DEFINITIONS;
    }

    public static Optional<Definition> find(String key) {
        return Optional.ofNullable(key == null ? null : BY_KEY.get(key));
    }

    public static Map<String, String> defaults() {
        return Map.copyOf(DEFAULTS);
    }

    /** Typed value for GET/list; null when unset or invalid. */
    public static Object typed(Definition definition, String raw) {
        if (raw == null) {
            return null;
        }
        return switch (definition.kind()) {
            case INT -> {
                try {
                    int value = Integer.parseInt(raw.trim());
                    if (definition.min() != null && value < definition.min()) {
                        yield null;
                    }
                    if (definition.max() != null && value > definition.max()) {
                        yield null;
                    }
                    yield value;
                } catch (NumberFormatException ex) {
                    yield null;
                }
            }
            case BOOL -> "true".equalsIgnoreCase(raw) || "false".equalsIgnoreCase(raw)
                    ? Boolean.parseBoolean(raw) : null;
            case ENUM -> definition.allowed().contains(raw) ? raw : null;
            case STRING -> validString(definition, raw) ? raw : null;
        };
    }

    /** Returns a field error message for a submitted JSON value, or null when valid. */
    public static String validateValue(Definition definition, JsonNode value) {
        if (value == null || value.isNull()) {
            return "值不能为空";
        }
        return switch (definition.kind()) {
            case INT -> {
                if (!value.isIntegralNumber()) {
                    yield "必须为整数";
                }
                long number = value.asLong();
                if (definition.min() != null && number < definition.min()
                        || definition.max() != null && number > definition.max()) {
                    yield "取值范围 " + definition.min() + ".." + definition.max();
                }
                yield null;
            }
            case BOOL -> value.isBoolean() ? null : "必须为 JSON 布尔值 true/false";
            case ENUM -> {
                if (!value.isString()) {
                    yield "必须为字符串枚举";
                }
                yield definition.allowed().contains(value.asString()) ? null
                        : "枚举值仅允许 " + String.join("|", new java.util.TreeSet<>(definition.allowed()));
            }
            case STRING -> {
                if (!value.isString()) {
                    yield "必须为字符串";
                }
                String text = value.asString();
                if (text.isBlank()) {
                    yield "值不能为空";
                }
                if (text.length() > 500) {
                    yield "长度不能超过 500";
                }
                if (definition.cron()) {
                    yield validCron(text) ? null : "Cron 表达式非法（需 6 段 Spring CronExpression）";
                }
                yield null;
            }
        };
    }

    public static String storedValue(Definition definition, JsonNode value) {
        return switch (definition.kind()) {
            case INT -> String.valueOf(value.asLong());
            case BOOL -> String.valueOf(value.asBoolean());
            case ENUM, STRING -> value.asString();
        };
    }

    private static boolean validString(Definition definition, String raw) {
        if (raw.isBlank() || raw.length() > 500) {
            return false;
        }
        return !definition.cron() || validCron(raw);
    }

    private static boolean validCron(String raw) {
        if (raw.trim().split("\\s+").length != 6) {
            return false;
        }
        try {
            CronExpression.parse(raw);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
