package com.veronicadavichi.mcprestbridge.modules.tool.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpBundleManager;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolDetail;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolListItem;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolStatusResult;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.mapper.ToolMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolValidator.ValidatedTool;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ToolService {

    private static final Set<String> METHODS =
            Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");

    private final ToolMapper toolMapper;
    private final ServiceMapper serviceMapper;
    private final SnowflakeIdGenerator idGenerator;
    private final AuditService auditService;
    private final ToolValidator validator;
    private final Clock clock;
    private final McpBundleManager bundleManager;

    public ToolService(
            ToolMapper toolMapper,
            ServiceMapper serviceMapper,
            SnowflakeIdGenerator idGenerator,
            AuditService auditService,
            ToolValidator validator,
            Clock clock,
            McpBundleManager bundleManager) {
        this.toolMapper = toolMapper;
        this.serviceMapper = serviceMapper;
        this.idGenerator = idGenerator;
        this.auditService = auditService;
        this.validator = validator;
        this.clock = clock;
        this.bundleManager = bundleManager;
    }

    public PageResult<ToolListItem> list(
            String name, String httpMethod, String serviceIdRaw, String path,
            Boolean enabled, PageParams params) {
        List<ValidationError> errors = new ArrayList<>();
        QueryWrapper<ToolEntity> query = new QueryWrapper<>();
        if (name != null && !name.isBlank()) {
            query.like("name_norm", TextNormalizer.escapeLike(TextNormalizer.normalize(name)));
        }
        if (httpMethod != null && !httpMethod.isBlank()) {
            String method = httpMethod.trim();
            if (!METHODS.contains(method)) {
                errors.add(new ValidationError("httpMethod", "httpMethod 非法"));
            } else {
                query.eq("http_method", method);
            }
        }
        if (serviceIdRaw != null && !serviceIdRaw.isBlank()) {
            Long serviceId = parseLong(serviceIdRaw);
            if (serviceId == null) {
                errors.add(new ValidationError("serviceId", "serviceId 非法"));
            } else {
                query.eq("service_id", serviceId);
            }
        }
        if (path != null && !path.isBlank()) {
            query.like("origin_path", TextNormalizer.escapeLike(path.trim()));
        }
        if (enabled != null) {
            query.eq("enabled", enabled);
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        query.orderByDesc("updated_at", "id");
        Page<ToolEntity> page = new Page<>(params.page(), params.pageSize());
        toolMapper.selectPage(page, query);
        Map<Long, String> serviceNames = serviceNames(page.getRecords().stream()
                .map(ToolEntity::getServiceId).collect(java.util.stream.Collectors.toSet()));
        List<ToolListItem> items = new ArrayList<>();
        for (ToolEntity entity : page.getRecords()) {
            items.add(new ToolListItem(
                    entity.getId(), entity.getName(), entity.getDescription(), entity.getHttpMethod(),
                    entity.getServiceId(), serviceNames.get(entity.getServiceId()),
                    entity.getOriginPath(), entity.getMcpPath(), Boolean.TRUE.equals(entity.getEnabled()),
                    entity.getParamCount(), entity.getVersion(), entity.getUpdatedAt()));
        }
        return PageResult.of(items, page.getTotal(), params);
    }

    public ToolDetail get(long id) {
        return toDetail(requireTool(id));
    }

    /** 010: run the same validator as a direct write without touching any row. */
    public void validateDraft(ToolInput input, Long currentToolId) {
        String oldRequestJson = currentToolId == null ? null : requireTool(currentToolId).getRequestJson();
        validator.validate(input, currentToolId, oldRequestJson);
    }

    @Transactional
    public ToolDetail create(ToolInput input, Principal actor) {
        return doCreate(input, actor, true);
    }

    /**
     * 011 admin MCP: new objects are always drafts (enabled=0); only the
     * console may promote them.
     */
    @Transactional
    public ToolDetail createDraft(ToolInput input, Principal actor) {
        return doCreate(input, actor, false);
    }

    private ToolDetail doCreate(ToolInput input, Principal actor, boolean enabled) {
        ValidatedTool validated = validator.validate(input, null, null);
        Instant now = clock.instant();
        ToolEntity entity = new ToolEntity();
        entity.setId(idGenerator.nextId());
        apply(entity, validated);
        entity.setEnabled(enabled);
        entity.setCreatedAt(now);
        entity.setCreatedBy(actor.userId());
        entity.setUpdatedAt(now);
        entity.setUpdatedBy(actor.userId());
        entity.setVersion(0);
        entity.setDeletedSeq(0L);
        try {
            toolMapper.insertTool(entity, actor.tenantId());
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        audit(actor, "TOOL_CREATE", entity.getId(), entity.getName(),
                Map.of("id", entity.getId(), "name", entity.getName(),
                        "serviceId", entity.getServiceId(), "count", entity.getParamCount()));
        bundleManager.invalidateAfterCommit(actor.tenantId());
        return toDetail(requireTool(entity.getId()));
    }

    @Transactional
    public ToolDetail update(long id, ToolInput input, Principal actor) {
        ToolEntity current = requireTool(id);
        ToolDetail currentDetail = toDetail(current);
        if (input == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        if (input.version() == null || input.version().intValue() != current.getVersion().intValue()) {
            throw conflict(currentDetail);
        }
        ValidatedTool validated = validator.validate(input, id, current.getRequestJson());
        Instant now = clock.instant();
        ToolEntity candidate = new ToolEntity();
        candidate.setId(current.getId());
        apply(candidate, validated);
        candidate.setEnabled(current.getEnabled());
        candidate.setUpdatedAt(now);
        candidate.setUpdatedBy(actor.userId());
        candidate.setVersion(current.getVersion());
        try {
            if (toolMapper.updateTool(candidate, actor.tenantId()) == 0) {
                throw conflict(toDetail(requireTool(id)));
            }
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        ToolEntity updated = requireTool(id);
        audit(actor, "TOOL_UPDATE", id, updated.getName(),
                Map.of("id", id, "name", updated.getName(), "serviceId", updated.getServiceId(),
                        "count", updated.getParamCount(), "version", updated.getVersion()));
        bundleManager.invalidateAfterCommit(actor.tenantId());
        return toDetail(updated);
    }

    @Transactional
    public ToolStatusResult setStatus(long id, Boolean enabled, Principal actor) {
        if (enabled == null) {
            throw validationErrors(List.of(new ValidationError("enabled", "enabled 不能为空")));
        }
        ToolEntity current = requireTool(id);
        if (Boolean.valueOf(enabled).equals(current.getEnabled())) {
            return new ToolStatusResult(id, enabled, current.getVersion());
        }
        Instant now = clock.instant();
        int rows = toolMapper.updateEnabledIfChanged(
                id, enabled, Timestamp.from(now), actor.userId());
        ToolEntity latest = requireTool(id);
        if (rows > 0) {
            audit(actor, "TOOL_STATUS", id, latest.getName(),
                    Map.of("id", id, "name", latest.getName(),
                            "enabled", latest.getEnabled(), "version", latest.getVersion()));
            bundleManager.invalidateAfterCommit(actor.tenantId());
        }
        return new ToolStatusResult(id, Boolean.TRUE.equals(latest.getEnabled()), latest.getVersion());
    }

    @Transactional
    public void delete(long id, Integer version, Principal actor) {
        ToolEntity current = doDelete(id, version, actor);
        audit(actor, "TOOL_DELETE", id, current.getName(),
                Map.of("id", id, "name", current.getName()));
    }

    @Transactional
    public void deleteWithoutAudit(long id, Integer version, Principal actor) {
        doDelete(id, version, actor);
    }

    private ToolEntity doDelete(long id, Integer version, Principal actor) {
        ToolEntity current = requireTool(id);
        if (version == null || version.intValue() != current.getVersion().intValue()) {
            throw conflict(toDetail(current));
        }
        int rows = toolMapper.softDeleteById(id, version, Timestamp.from(clock.instant()), actor.userId());
        if (rows == 0) {
            throw conflict(toDetail(requireTool(id)));
        }
        bundleManager.invalidateAfterCommit(actor.tenantId());
        return current;
    }

    private void apply(ToolEntity entity, ValidatedTool validated) {
        entity.setServiceId(validated.serviceId());
        entity.setName(validated.name());
        entity.setNameNorm(validated.nameNorm());
        entity.setDescription(validated.description());
        entity.setHttpMethod(validated.httpMethod());
        entity.setOriginPath(validated.originPath());
        entity.setMcpPath(validated.mcpPath());
        entity.setRequestJson(ToolViews.writeRequest(validated.request()));
        entity.setResponseJson(ToolViews.writeResponse(validated.response()));
        entity.setParamCount(validated.paramCount());
    }

    private ToolEntity requireTool(long id) {
        ToolEntity entity = toolMapper.selectById(id);
        if (entity == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "工具不存在");
        }
        return entity;
    }

    private ToolDetail toDetail(ToolEntity entity) {
        Map<Long, String> names = serviceNames(Set.of(entity.getServiceId()));
        return new ToolDetail(
                entity.getId(), entity.getName(), entity.getDescription(), entity.getHttpMethod(),
                entity.getServiceId(), names.get(entity.getServiceId()), entity.getOriginPath(),
                entity.getMcpPath(), Boolean.TRUE.equals(entity.getEnabled()), entity.getParamCount(),
                entity.getVersion(), entity.getCreatedAt(), entity.getUpdatedAt(),
                ToolViews.requestView(ToolViews.parseRequest(entity.getRequestJson()), ToolViews.MaskMode.DETAIL),
                ToolViews.responseView(ToolViews.parseResponse(entity.getResponseJson())));
    }

    private Map<Long, String> serviceNames(Set<Long> ids) {
        Set<Long> valid = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id != null) {
                valid.add(id);
            }
        }
        Map<Long, String> names = new HashMap<>();
        if (!valid.isEmpty()) {
            for (ServiceEntity service : serviceMapper.selectBatchIds(valid)) {
                names.put(service.getId(), service.getName());
            }
        }
        return names;
    }

    private void audit(
            Principal actor, String action, Long targetId, String targetName, Map<String, Object> detail) {
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                .userId(actor.userId())
                .userName(actor.username())
                .targetType("TOOL")
                .targetId(targetId)
                .targetName(targetName)
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
    }

    private static Long parseLong(String raw) {
        try {
            long value = Long.parseLong(raw.trim());
            return value > 0 ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static BizException conflict(ToolDetail current) {
        return new BizException(
                ErrorCode.CONFLICT, ErrorCode.CONFLICT.defaultMessage(), Map.of("current", current));
    }

    private static BizException validationErrors(List<ValidationError> errors) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }
}
