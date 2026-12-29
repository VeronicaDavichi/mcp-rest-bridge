package com.veronicadavichi.mcprestbridge.modules.config.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.config.ConfigCache;
import com.veronicadavichi.mcprestbridge.modules.config.entity.ConfigEntity;
import com.veronicadavichi.mcprestbridge.modules.config.mapper.ConfigMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

/**
 * Minimal effective-configuration reader for 009 (JWT TTL and access mode).
 * 010 extends this with the full key table and the config endpoints.
 * Resolution: TENANT &gt; GLOBAL &gt; default.
 */
@Service
public class ConfigService {

    public static final String ACCESS_CHANGE_MODE = ConfigRegistry.ACCESS_CHANGE_MODE;
    public static final String CONSOLE_JWT_TTL_MINUTES = ConfigRegistry.CONSOLE_JWT_TTL_MINUTES;
    public static final String FILE_INTERFACE_ENABLED = ConfigRegistry.FILE_INTERFACE_ENABLED;
    public static final String UPSTREAM_TIMEOUT_MS = ConfigRegistry.UPSTREAM_TIMEOUT_MS;
    public static final String LOG_RETENTION_DAYS = ConfigRegistry.LOG_RETENTION_DAYS;
    public static final String NOTIFY_RETENTION_DAYS = ConfigRegistry.NOTIFY_RETENTION_DAYS;
    public static final String IMPORT_MAX_FILE_MB = ConfigRegistry.IMPORT_MAX_FILE_MB;
    public static final String ARTIFACT_SIZE_WARN_MB = ConfigRegistry.ARTIFACT_SIZE_WARN_MB;
    public static final String ARTIFACT_TTL_HOURS = ConfigRegistry.ARTIFACT_TTL_HOURS;
    public static final String ARTIFACT_URL_TTL_MINUTES = ConfigRegistry.ARTIFACT_URL_TTL_MINUTES;
    public static final String ARTIFACT_CLEANUP_CRON = ConfigRegistry.ARTIFACT_CLEANUP_CRON;

    private static final Logger log = LoggerFactory.getLogger(ConfigService.class);
    private static final Map<String, String> DEFAULTS = ConfigRegistry.defaults();
    private static final int JWT_TTL_MIN = 5;
    private static final int JWT_TTL_MAX = 43200;

    private final ConfigMapper configMapper;
    private final ConfigCache configCache;

    public ConfigService(ConfigMapper configMapper, ConfigCache configCache) {
        this.configMapper = configMapper;
        this.configCache = configCache;
    }

    public String effective(long tenantId, String key) {
        String value = configCache.getOrLoad(tenantId, this::loadTenantValues).get(key);
        return value == null ? DEFAULTS.get(key) : value;
    }

    public int effectiveInt(long tenantId, String key) {
        String raw = effective(tenantId, key);
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            return Integer.parseInt(DEFAULTS.get(key));
        }
    }

    public int consoleJwtTtlMinutes(long tenantId) {
        int value = effectiveInt(tenantId, CONSOLE_JWT_TTL_MINUTES);
        return value < JWT_TTL_MIN || value > JWT_TTL_MAX ? Integer.parseInt(DEFAULTS.get(CONSOLE_JWT_TTL_MINUTES)) : value;
    }

    public boolean fileInterfaceEnabled(long tenantId) {
        return Boolean.parseBoolean(effective(tenantId, FILE_INTERFACE_ENABLED));
    }

    public int upstreamTimeoutMs(long tenantId) {
        int value = effectiveInt(tenantId, UPSTREAM_TIMEOUT_MS);
        return value < 500 || value > 19000 ? 15000 : value;
    }

    public int artifactSizeWarnMb(long tenantId) {
        int value = effectiveInt(tenantId, ARTIFACT_SIZE_WARN_MB);
        return value < 1 || value > 1024 ? 20 : value;
    }

    public int artifactTtlHours(long tenantId) {
        int value = effectiveInt(tenantId, ARTIFACT_TTL_HOURS);
        return value < 1 || value > 720 ? 168 : value;
    }

    public int artifactUrlTtlMinutes(long tenantId) {
        int value = effectiveInt(tenantId, ARTIFACT_URL_TTL_MINUTES);
        return value < 1 || value > 1440 ? 15 : value;
    }

    /** {@code APPROVAL} enables draft-style change requests for USERs; anything else is SIMPLE. */
    public String changeMode(long tenantId) {
        String value = effective(tenantId, ACCESS_CHANGE_MODE);
        return "APPROVAL".equals(value) ? "APPROVAL" : "SIMPLE";
    }

    public int logRetentionDays(long tenantId) {
        int value = effectiveInt(tenantId, LOG_RETENTION_DAYS);
        return value < 1 || value > 3650 ? 180 : value;
    }

    public int notifyRetentionDays(long tenantId) {
        int value = effectiveInt(tenantId, NOTIFY_RETENTION_DAYS);
        return value < 1 || value > 365 ? 30 : value;
    }

    public int importMaxFileMb(long tenantId) {
        int value = effectiveInt(tenantId, IMPORT_MAX_FILE_MB);
        return value < 1 || value > 100 ? 10 : value;
    }

    /**
     * Cleanup runs across all tenants, so only the GLOBAL row applies. Config
     * changes to the cron take effect on the next application start.
     */
    public String artifactCleanupCron() {
        String value = DEFAULTS.get(ARTIFACT_CLEANUP_CRON);
        try {
            List<ConfigEntity> rows = configMapper.selectList(new QueryWrapper<ConfigEntity>()
                    .eq("scope", "GLOBAL")
                    .eq("tenant_id", 0L)
                    .eq("config_key", ARTIFACT_CLEANUP_CRON));
            if (!rows.isEmpty() && rows.get(0).getValue() != null && !rows.get(0).getValue().isBlank()) {
                value = rows.get(0).getValue().trim();
            }
        } catch (RuntimeException ex) {
            log.warn("Artifact cleanup cron lookup failed; using default: {}", ex.getClass().getSimpleName());
        }
        try {
            CronExpression.parse(value);
            return value;
        } catch (RuntimeException ex) {
            return DEFAULTS.get(ARTIFACT_CLEANUP_CRON);
        }
    }

    public void invalidate(long tenantId) {
        configCache.invalidateAndBroadcast(tenantId);
    }

    private Map<String, String> loadTenantValues(long tenantId) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>(DEFAULTS);
        List<ConfigEntity> rows;
        try {
            rows = configMapper.selectList(new QueryWrapper<ConfigEntity>()
                    .in("scope", List.of("GLOBAL", "TENANT")));
        } catch (RuntimeException ex) {
            log.warn("Config lookup failed; falling back to defaults: {}", ex.getClass().getSimpleName());
            return values;
        }
        for (ConfigEntity row : rows) {
            if ("GLOBAL".equals(row.getScope()) && row.getTenantId() != null && row.getTenantId() == 0L) {
                values.put(row.getConfigKey(), row.getValue());
            }
        }
        for (ConfigEntity row : rows) {
            if ("TENANT".equals(row.getScope()) && row.getTenantId() != null && row.getTenantId() == tenantId) {
                values.put(row.getConfigKey(), row.getValue());
            }
        }
        return values;
    }
}
