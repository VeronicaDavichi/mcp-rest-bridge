package com.veronicadavichi.mcprestbridge.modules.config.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.artifacts.service.ArtifactCleanupScheduler;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpBundleManager;
import com.veronicadavichi.mcprestbridge.modules.config.dto.ConfigItemInput;
import com.veronicadavichi.mcprestbridge.modules.config.dto.ConfigItemView;
import com.veronicadavichi.mcprestbridge.modules.config.dto.ConfigListResponse;
import com.veronicadavichi.mcprestbridge.modules.config.dto.ConfigPutRequest;
import com.veronicadavichi.mcprestbridge.modules.config.entity.ConfigEntity;
import com.veronicadavichi.mcprestbridge.modules.config.mapper.ConfigMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * GET/PUT /configs for the 11 page-managed keys. Reads show global/tenant/effective
 * typed values; writes validate the whole batch first, upsert in one transaction,
 * audit a summary (keys only) and invalidate the 60s cache after commit.
 */
@Service
public class ConfigAdminService {

    private final ConfigService configService;
    private final ConfigMapper configMapper;
    private final AuditService auditService;
    private final SnowflakeIdGenerator idGenerator;
    private final PermissionService permissionService;
    private final ArtifactCleanupScheduler artifactCleanupScheduler;
    private final Clock clock;
    private final McpBundleManager bundleManager;

    public ConfigAdminService(
            ConfigService configService,
            ConfigMapper configMapper,
            AuditService auditService,
            SnowflakeIdGenerator idGenerator,
            PermissionService permissionService,
            ArtifactCleanupScheduler artifactCleanupScheduler,
            Clock clock,
            McpBundleManager bundleManager) {
        this.configService = configService;
        this.configMapper = configMapper;
        this.auditService = auditService;
        this.idGenerator = idGenerator;
        this.permissionService = permissionService;
        this.artifactCleanupScheduler = artifactCleanupScheduler;
        this.clock = clock;
        this.bundleManager = bundleManager;
    }

    public ConfigListResponse list(Principal actor) {
        List<ConfigEntity> rows = configMapper.selectList(new QueryWrapper<ConfigEntity>()
                .in("scope", List.of("GLOBAL", "TENANT")));
        Map<String, String> global = new HashMap<>();
        Map<String, String> tenant = new HashMap<>();
        for (ConfigEntity row : rows) {
            if ("GLOBAL".equals(row.getScope()) && Long.valueOf(0L).equals(row.getTenantId())) {
                global.put(row.getConfigKey(), row.getValue());
            } else if ("TENANT".equals(row.getScope())
                    && Long.valueOf(actor.tenantId()).equals(row.getTenantId())) {
                tenant.put(row.getConfigKey(), row.getValue());
            }
        }
        boolean editable = permissionService.can(actor, PermissionService.Action.CONFIG_WRITE_TENANT,
                new PermissionService.Target(actor.tenantId()))
                || permissionService.can(actor, PermissionService.Action.CONFIG_WRITE_GLOBAL,
                new PermissionService.Target(actor.tenantId()));
        List<ConfigItemView> items = new ArrayList<>();
        for (ConfigRegistry.Definition definition : ConfigRegistry.definitions()) {
            String key = definition.key();
            String globalRaw = global.get(key);
            String tenantRaw = tenant.get(key);
            String effectiveRaw = tenantRaw != null ? tenantRaw : globalRaw;
            Object effective = ConfigRegistry.typed(definition, effectiveRaw);
            if (effective == null) {
                effective = definition.defaultTyped();
            }
            items.add(new ConfigItemView(
                    key,
                    definition.kind().name(),
                    definition.defaultTyped(),
                    ConfigRegistry.typed(definition, globalRaw),
                    ConfigRegistry.typed(definition, tenantRaw),
                    effective,
                    editable));
        }
        return new ConfigListResponse(items);
    }

    @Transactional
    public ConfigListResponse update(ConfigPutRequest request, Principal actor) {
        List<ConfigItemInput> items = request == null ? null : request.items();
        if (items == null || items.isEmpty()) {
            throw validation("items", "items 不能为空");
        }
        if (items.size() > 50) {
            throw validation("items", "items 最多 50 项");
        }
        // Permission for GLOBAL comes before value validation (SUPER_ADMIN gets 40300, not 40001).
        boolean global = false;
        for (ConfigItemInput item : items) {
            if (item != null && "GLOBAL".equals(item.scope())) {
                global = true;
                break;
            }
        }
        if (global) {
            permissionService.require(actor, PermissionService.Action.CONFIG_WRITE_GLOBAL,
                    new PermissionService.Target(actor.tenantId()));
        }
        List<ValidationError> errors = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        List<ValidatedItem> valid = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            ConfigItemInput item = items.get(i);
            String prefix = "items[" + i + "]";
            if (item == null) {
                errors.add(new ValidationError(prefix, "配置项不能为空"));
                continue;
            }
            String scope = item.scope() == null ? null : item.scope().trim();
            if (scope == null || !(scope.equals("GLOBAL") || scope.equals("TENANT"))) {
                errors.add(new ValidationError(prefix + ".scope", "scope 仅支持 GLOBAL|TENANT"));
            }
            String key = item.key() == null ? null : item.key().trim();
            ConfigRegistry.Definition definition = key == null ? null
                    : ConfigRegistry.find(key).orElse(null);
            if (key == null || key.isEmpty()) {
                errors.add(new ValidationError(prefix + ".key", "key 不能为空"));
            } else if (definition == null) {
                errors.add(new ValidationError(prefix + ".key", "未知的配置键"));
            } else if (!seenKeys.add(key)) {
                errors.add(new ValidationError(prefix + ".key", "key 重复"));
            } else {
                if ("TENANT".equals(scope) && !definition.tenantScoped()) {
                    errors.add(new ValidationError(prefix + ".scope", "该键仅支持 GLOBAL"));
                }
                String valueError = ConfigRegistry.validateValue(definition, item.value());
                if (valueError != null) {
                    errors.add(new ValidationError(prefix + ".value", valueError));
                }
            }
            if (definition != null && scope != null
                    && (scope.equals("GLOBAL") || scope.equals("TENANT"))
                    && (scope.equals("GLOBAL") || definition.tenantScoped())
                    && ConfigRegistry.validateValue(definition, item.value()) == null) {
                valid.add(new ValidatedItem(definition, scope,
                        ConfigRegistry.storedValue(definition, item.value())));
            }
        }
        if (!errors.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    ValidationErrors.data(errors));
        }
        Instant now = clock.instant();
        List<ConfigEntity> existingRows = configMapper.selectList(new QueryWrapper<ConfigEntity>()
                .in("scope", List.of("GLOBAL", "TENANT")));
        Map<String, ConfigEntity> existing = new HashMap<>();
        for (ConfigEntity row : existingRows) {
            existing.put(row.getScope() + "|" + row.getTenantId() + "|" + row.getConfigKey(), row);
        }
        List<String> keys = new ArrayList<>();
        for (ValidatedItem item : valid) {
            long targetTenant = "GLOBAL".equals(item.scope()) ? 0L : actor.tenantId();
            keys.add(item.definition().key());
            ConfigEntity current = existing.get(item.scope() + "|" + targetTenant + "|"
                    + item.definition().key());
            if (current == null) {
                ConfigEntity entity = new ConfigEntity();
                entity.setId(idGenerator.nextId());
                entity.setScope(item.scope());
                entity.setTenantId(targetTenant);
                entity.setConfigKey(item.definition().key());
                entity.setValue(item.storedValue());
                entity.setValueType(item.definition().kind().name());
                entity.setCreatedAt(now);
                entity.setCreatedBy(actor.userId());
                entity.setUpdatedAt(now);
                entity.setUpdatedBy(actor.userId());
                entity.setVersion(0);
                configMapper.insert(entity);
            } else {
                current.setValue(item.storedValue());
                current.setValueType(item.definition().kind().name());
                current.setUpdatedAt(now);
                current.setUpdatedBy(actor.userId());
                current.setVersion((current.getVersion() == null ? 0 : current.getVersion()) + 1);
                configMapper.updateById(current);
            }
        }
        LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
        detail.put("keys", keys);
        detail.put("count", keys.size());
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", "CONFIG_UPDATE")
                .userId(actor.userId())
                .userName(actor.username())
                .targetType("CONFIG")
                .targetName("configs")
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
        long invalidateTenant = global ? 0L : actor.tenantId();
        boolean cronChanged = keys.contains(ConfigRegistry.ARTIFACT_CLEANUP_CRON);
        boolean bundleChanged = keys.contains(ConfigRegistry.FILE_INTERFACE_ENABLED);
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    if (cronChanged) {
                        artifactCleanupScheduler.reschedule();
                    }
                    configService.invalidate(invalidateTenant);
                    if (bundleChanged) {
                        bundleManager.invalidateAndBroadcast(invalidateTenant);
                    }
                }
            });
        } else {
            if (cronChanged) {
                artifactCleanupScheduler.reschedule();
            }
            configService.invalidate(invalidateTenant);
            if (bundleChanged) {
                bundleManager.invalidateAndBroadcast(invalidateTenant);
            }
        }
        return list(actor);
    }

    private record ValidatedItem(ConfigRegistry.Definition definition, String scope, String storedValue) {
    }

    private static BizException validation(String field, String message) {
        return new BizException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }
}
