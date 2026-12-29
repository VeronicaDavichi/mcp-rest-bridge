package com.veronicadavichi.mcprestbridge.modules.service.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.common.SensitiveValues;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.mapper.DialectSqlMapper;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpBundleManager;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceAuthParamView;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceDetail;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceInput;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceListItem;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceOption;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceStatusResult;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceAuthParamMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceTagMapper;
import com.veronicadavichi.mcprestbridge.modules.service.model.ServiceTagLink;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceValidator.ValidatedAuthParam;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceValidator.ValidatedService;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagRef;
import com.veronicadavichi.mcprestbridge.modules.tag.entity.TagEntity;
import com.veronicadavichi.mcprestbridge.modules.tag.mapper.TagMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ServiceService {

    private final ServiceMapper serviceMapper;
    private final ServiceAuthParamMapper authParamMapper;
    private final ServiceTagMapper serviceTagMapper;
    private final TagMapper tagMapper;
    private final DialectSqlMapper dialectSqlMapper;
    private final SnowflakeIdGenerator idGenerator;
    private final AuditService auditService;
    private final ServiceValidator validator;
    private final Clock clock;
    private final McpBundleManager bundleManager;

    public ServiceService(
            ServiceMapper serviceMapper,
            ServiceAuthParamMapper authParamMapper,
            ServiceTagMapper serviceTagMapper,
            TagMapper tagMapper,
            DialectSqlMapper dialectSqlMapper,
            SnowflakeIdGenerator idGenerator,
            AuditService auditService,
            ServiceValidator validator,
            Clock clock,
            McpBundleManager bundleManager) {
        this.serviceMapper = serviceMapper;
        this.authParamMapper = authParamMapper;
        this.serviceTagMapper = serviceTagMapper;
        this.tagMapper = tagMapper;
        this.dialectSqlMapper = dialectSqlMapper;
        this.idGenerator = idGenerator;
        this.auditService = auditService;
        this.validator = validator;
        this.clock = clock;
        this.bundleManager = bundleManager;
    }

    public PageResult<ServiceListItem> list(
            String keyword, String tagIdsRaw, Boolean enabled, PageParams params) {
        QueryWrapper<ServiceEntity> query = new QueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String escaped = TextNormalizer.escapeLike(TextNormalizer.normalize(keyword));
            query.and(wrapper -> wrapper.like("name_norm", escaped)
                    .or()
                    .apply("LOWER(description) LIKE {0}", "%" + escaped + "%"));
        }
        List<Long> tagIds = parseTagFilter(tagIdsRaw);
        if (!tagIds.isEmpty()) {
            Set<Long> serviceIds = new LinkedHashSet<>();
            for (ServiceTagLink link : serviceTagMapper.selectLinksByTagIds(tagIds)) {
                serviceIds.add(link.getServiceId());
            }
            if (serviceIds.isEmpty()) {
                return PageResult.of(List.of(), 0, params);
            }
            query.in("id", serviceIds);
        }
        if (enabled != null) {
            query.eq("enabled", enabled);
        }
        query.orderByDesc("updated_at", "id");
        Page<ServiceEntity> page = new Page<>(params.page(), params.pageSize());
        serviceMapper.selectPage(page, query);
        List<ServiceListItem> items = toListItems(page.getRecords());
        return PageResult.of(items, page.getTotal(), params);
    }

    public ServiceDetail get(long id) {
        return toDetail(requireService(id));
    }

    /** 010: run the same validator as a direct write without touching any row. */
    public void validateDraft(ServiceInput input, Long currentServiceId) {
        Map<Long, ServiceAuthParamEntity> existing =
                currentServiceId == null ? Map.of() : activeAuth(currentServiceId);
        validator.validateService(input, currentServiceId, existing);
    }

    /** Number of live tools under a service (used for the cascade-delete notification). */
    public int countActiveTools(long serviceId) {
        requireService(serviceId);
        return serviceMapper.selectToolParamSourcesByServiceId(serviceId).size();
    }

    public List<ServiceOption> options() {
        List<ServiceEntity> entities = serviceMapper.selectList(new QueryWrapper<ServiceEntity>()
                .orderByAsc("name_norm", "id"));
        List<ServiceOption> options = new ArrayList<>();
        for (ServiceEntity entity : entities) {
            options.add(new ServiceOption(
                    entity.getId(), entity.getName(), entity.getShortName(),
                    Boolean.TRUE.equals(entity.getEnabled())));
        }
        return options;
    }

    @Transactional
    public ServiceDetail create(ServiceInput input, Principal actor) {
        ValidatedService validated = validator.validateService(input, null, Map.of());
        Instant now = clock.instant();
        Timestamp ts = Timestamp.from(now);
        ServiceEntity entity = new ServiceEntity();
        entity.setId(idGenerator.nextId());
        applyServiceFields(entity, validated);
        entity.setCreatedAt(now);
        entity.setCreatedBy(actor.userId());
        entity.setUpdatedAt(now);
        entity.setUpdatedBy(actor.userId());
        entity.setVersion(0);
        entity.setDeletedSeq(0L);
        try {
            serviceMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        insertAuthParams(entity.getId(), validated.authParams(), now, ts, actor, false, Map.of());
        insertTags(entity.getId(), validated.tagIds(), ts, actor);
        audit(actor, "SERVICE_CREATE", "SERVICE", entity.getId(), entity.getName(),
                Map.of("id", entity.getId(), "name", entity.getName(), "count", validated.tagIds().size()));
        bundleManager.invalidateAfterCommit(actor.tenantId());
        return toDetail(entity);
    }

    @Transactional
    public ServiceDetail update(long id, ServiceInput input, Principal actor) {
        ServiceEntity current = requireService(id);
        ServiceDetail currentDetail = toDetail(current);
        if (input == null) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    com.veronicadavichi.mcprestbridge.common.ValidationErrors.data(
                            List.of(new com.veronicadavichi.mcprestbridge.common.ValidationError("body", "请求体不能为空"))));
        }
        if (input.version() == null || input.version().intValue() != current.getVersion().intValue()) {
            throw conflict(currentDetail);
        }
        Map<Long, ServiceAuthParamEntity> existingAuth = activeAuth(id);
        ValidatedService validated = validator.validateService(input, id, existingAuth);
        Instant now = clock.instant();
        Timestamp ts = Timestamp.from(now);
        applyServiceFields(current, validated);
        current.setUpdatedAt(now);
        current.setUpdatedBy(actor.userId());
        try {
            int rows = serviceMapper.updateById(current);
            if (rows == 0) {
                throw conflict(toDetail(requireService(id)));
            }
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        replaceAuthParams(id, validated.authParams(), existingAuth, now, ts, actor);
        serviceTagMapper.deleteByServiceId(id);
        insertTags(id, validated.tagIds(), ts, actor);
        audit(actor, "SERVICE_UPDATE", "SERVICE", id, current.getName(),
                Map.of("id", id, "name", current.getName(), "count", validated.authParams().size()));
        bundleManager.invalidateAfterCommit(actor.tenantId());
        return toDetail(requireService(id));
    }

    @Transactional
    public void delete(long id, Integer version, Principal actor) {
        DeleteOutcome outcome = doDelete(id, version, actor);
        audit(actor, "SERVICE_DELETE", "SERVICE", id, outcome.name(),
                Map.of("id", id, "name", outcome.name(), "toolCount", outcome.toolCount()));
        bundleManager.invalidateAfterCommit(actor.tenantId());
    }

    /** Per-item transaction used by batch delete; the batch writes one summary audit. */
    @Transactional
    public void deleteWithoutAudit(long id, Integer version, Principal actor) {
        doDelete(id, version, actor);
        bundleManager.invalidateAfterCommit(actor.tenantId());
    }

    @Transactional
    public ServiceStatusResult setStatus(long id, Boolean enabled, Principal actor) {
        StatusChange change = doSetStatus(id, enabled, actor);
        if (change.changed()) {
            audit(actor, "SERVICE_STATUS", "SERVICE", id, change.name(),
                    Map.of("id", id, "name", change.name(), "enabled", change.result().enabled(),
                            "version", change.result().version()));
            bundleManager.invalidateAfterCommit(actor.tenantId());
        }
        return change.result();
    }

    @Transactional
    public ServiceStatusResult setStatusWithoutAudit(long id, Boolean enabled, Principal actor) {
        StatusChange change = doSetStatus(id, enabled, actor);
        if (change.changed()) {
            bundleManager.invalidateAfterCommit(actor.tenantId());
        }
        return change.result();
    }

    @Transactional
    public boolean addTagsToService(long serviceId, List<Long> tagIds, Principal actor) {
        requireService(serviceId);
        Instant now = clock.instant();
        Timestamp ts = Timestamp.from(now);
        int inserted = 0;
        for (Long tagId : tagIds) {
            inserted += dialectSqlMapper.insertServiceTagIgnore(actor.tenantId(), serviceId, tagId, ts);
        }
        if (inserted > 0) {
            serviceMapper.bumpVersions(List.of(serviceId), ts, actor.userId());
        }
        return inserted > 0;
    }

    @Transactional
    public boolean removeTagsFromService(long serviceId, List<Long> tagIds, Principal actor) {
        requireService(serviceId);
        Instant now = clock.instant();
        Timestamp ts = Timestamp.from(now);
        int deleted = 0;
        for (Long tagId : tagIds) {
            deleted += serviceTagMapper.deleteByServiceIdAndTagId(serviceId, tagId);
        }
        if (deleted > 0) {
            serviceMapper.bumpVersions(List.of(serviceId), ts, actor.userId());
        }
        return deleted > 0;
    }

    private record DeleteOutcome(String name, int toolCount) {
    }

    private record StatusChange(ServiceStatusResult result, boolean changed, String name) {
    }

    private DeleteOutcome doDelete(long id, Integer version, Principal actor) {
        ServiceEntity current = requireService(id);
        ServiceDetail currentDetail = toDetail(current);
        if (version == null || version.intValue() != current.getVersion().intValue()) {
            throw conflict(currentDetail);
        }
        int toolCount = serviceMapper.selectToolParamSourcesByServiceId(id).size();
        Instant now = clock.instant();
        Timestamp ts = Timestamp.from(now);
        int rows = serviceMapper.softDeleteById(id, version, ts, actor.userId());
        if (rows == 0) {
            throw conflict(toDetail(requireService(id)));
        }
        serviceMapper.softDeleteToolsByServiceId(id, ts, actor.userId());
        authParamMapper.softDeleteByServiceId(id, ts, actor.userId());
        serviceTagMapper.deleteByServiceId(id);
        return new DeleteOutcome(current.getName(), toolCount);
    }

    private StatusChange doSetStatus(long id, Boolean enabled, Principal actor) {
        if (enabled == null) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    com.veronicadavichi.mcprestbridge.common.ValidationErrors.data(
                            List.of(new com.veronicadavichi.mcprestbridge.common.ValidationError("enabled", "enabled 不能为空"))));
        }
        ServiceEntity current = requireService(id);
        if (Boolean.valueOf(enabled).equals(current.getEnabled())) {
            return new StatusChange(
                    new ServiceStatusResult(id, enabled, current.getVersion()), false, current.getName());
        }
        Instant now = clock.instant();
        int rows = serviceMapper.updateEnabledIfChanged(
                id, enabled, Timestamp.from(now), actor.userId());
        ServiceEntity latest = requireService(id);
        boolean changed = rows > 0;
        return new StatusChange(
                new ServiceStatusResult(id, Boolean.TRUE.equals(latest.getEnabled()), latest.getVersion()),
                changed, latest.getName());
    }

    private void replaceAuthParams(
            long serviceId,
            List<ValidatedAuthParam> rows,
            Map<Long, ServiceAuthParamEntity> existing,
            Instant now,
            Timestamp ts,
            Principal actor) {
        Set<Long> keptIds = new HashSet<>();
        for (ValidatedAuthParam row : rows) {
            if (row.id() != null) {
                keptIds.add(row.id());
            }
        }
        for (ServiceAuthParamEntity entity : existing.values()) {
            if (!keptIds.contains(entity.getId())) {
                authParamMapper.softDeleteById(entity.getId(), ts, actor.userId());
            }
        }
        insertAuthParams(serviceId, rows, now, ts, actor, true, existing);
    }

    private void insertAuthParams(
            long serviceId,
            List<ValidatedAuthParam> rows,
            Instant now,
            Timestamp ts,
            Principal actor,
            boolean allowExisting,
            Map<Long, ServiceAuthParamEntity> existing) {
        for (ValidatedAuthParam row : rows) {
            if (allowExisting && row.id() != null && existing.containsKey(row.id())) {
                ServiceAuthParamEntity entity = existing.get(row.id());
                applyAuthFields(entity, row);
                entity.setUpdatedAt(now);
                entity.setUpdatedBy(actor.userId());
                int updated = authParamMapper.updateById(entity);
                if (updated == 0) {
                    throw new BizException(ErrorCode.CONFLICT);
                }
                continue;
            }
            ServiceAuthParamEntity entity = new ServiceAuthParamEntity();
            entity.setId(idGenerator.nextId());
            entity.setServiceId(serviceId);
            applyAuthFields(entity, row);
            entity.setCreatedAt(now);
            entity.setCreatedBy(actor.userId());
            entity.setUpdatedAt(now);
            entity.setUpdatedBy(actor.userId());
            entity.setVersion(0);
            entity.setDeletedSeq(0L);
            authParamMapper.insert(entity);
        }
    }

    private static void applyAuthFields(ServiceAuthParamEntity entity, ValidatedAuthParam row) {
        entity.setLocation(row.location());
        entity.setOriginName(row.originName());
        entity.setMcpName(row.mcpName());
        entity.setDescription(row.description());
        entity.setRelation(row.relation());
        entity.setSeq(row.seq());
        entity.setValue(row.value());
        entity.setRequired(true);
        entity.setNonEmpty(false);
        entity.setOverridable(row.value() == null);
        entity.setIsSensitive(row.sensitive());
    }

    private void insertTags(long serviceId, List<Long> tagIds, Timestamp ts, Principal actor) {
        for (Long tagId : tagIds) {
            dialectSqlMapper.insertServiceTagIgnore(actor.tenantId(), serviceId, tagId, ts);
        }
    }

    private static void applyServiceFields(ServiceEntity entity, ValidatedService validated) {
        entity.setName(validated.name());
        entity.setNameNorm(validated.nameNorm());
        entity.setShortName(validated.shortName());
        entity.setUrlPrefix(validated.urlPrefix());
        entity.setDescription(validated.description());
        entity.setEnabled(validated.enabled());
    }

    private ServiceEntity requireService(long id) {
        ServiceEntity entity = serviceMapper.selectById(id);
        if (entity == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "服务不存在");
        }
        return entity;
    }

    private Map<Long, ServiceAuthParamEntity> activeAuth(long serviceId) {
        List<ServiceAuthParamEntity> rows = authParamMapper.selectList(
                new QueryWrapper<ServiceAuthParamEntity>()
                        .eq("service_id", serviceId)
                        .orderByAsc("seq", "id"));
        Map<Long, ServiceAuthParamEntity> map = new LinkedHashMap<>();
        for (ServiceAuthParamEntity row : rows) {
            map.put(row.getId(), row);
        }
        return map;
    }

    private ServiceDetail toDetail(ServiceEntity entity) {
        List<TagRef> tags = tagsByServiceIds(List.of(entity.getId()))
                .getOrDefault(entity.getId(), List.of());
        List<ServiceAuthParamEntity> params = authParamMapper.selectList(
                new QueryWrapper<ServiceAuthParamEntity>()
                        .eq("service_id", entity.getId())
                        .orderByAsc("seq", "id"));
        List<ServiceAuthParamView> views = new ArrayList<>();
        for (ServiceAuthParamEntity param : params) {
            String value;
            if (param.getValue() == null) {
                value = null;
            } else if (Boolean.TRUE.equals(param.getIsSensitive())) {
                value = SensitiveValues.mask(param.getValue());
            } else {
                value = param.getValue();
            }
            views.add(new ServiceAuthParamView(
                    param.getId(), param.getLocation(), param.getOriginName(), param.getMcpName(),
                    param.getDescription(), param.getRelation(), param.getSeq(), value,
                    Boolean.TRUE.equals(param.getIsSensitive()),
                    Boolean.TRUE.equals(param.getRequired()),
                    Boolean.TRUE.equals(param.getNonEmpty()),
                    Boolean.TRUE.equals(param.getOverridable())));
        }
        return new ServiceDetail(
                entity.getId(), entity.getName(), entity.getShortName(), entity.getUrlPrefix(),
                entity.getDescription(), Boolean.TRUE.equals(entity.getEnabled()), tags, views,
                entity.getVersion(), entity.getCreatedAt(), entity.getUpdatedAt());
    }

    private List<ServiceListItem> toListItems(List<ServiceEntity> entities) {
        List<Long> ids = entities.stream().map(ServiceEntity::getId).toList();
        Map<Long, List<TagRef>> tags = tagsByServiceIds(ids);
        List<ServiceListItem> items = new ArrayList<>();
        for (ServiceEntity entity : entities) {
            items.add(new ServiceListItem(
                    entity.getId(), entity.getName(), entity.getShortName(), entity.getUrlPrefix(),
                    entity.getDescription(), Boolean.TRUE.equals(entity.getEnabled()),
                    tags.getOrDefault(entity.getId(), List.of()),
                    entity.getVersion(), entity.getCreatedAt(), entity.getUpdatedAt()));
        }
        return items;
    }

    private Map<Long, List<TagRef>> tagsByServiceIds(List<Long> serviceIds) {
        if (serviceIds.isEmpty()) {
            return Map.of();
        }
        List<ServiceTagLink> links = serviceTagMapper.selectLinksByServiceIds(serviceIds);
        if (links.isEmpty()) {
            return Map.of();
        }
        Set<Long> tagIds = new LinkedHashSet<>();
        Map<Long, Set<Long>> tagsByService = new HashMap<>();
        for (ServiceTagLink link : links) {
            tagIds.add(link.getTagId());
            tagsByService.computeIfAbsent(link.getServiceId(), key -> new HashSet<>()).add(link.getTagId());
        }
        List<TagEntity> tags = tagMapper.selectList(new QueryWrapper<TagEntity>()
                .in("id", tagIds).orderByAsc("name_norm", "id"));
        Map<Long, List<TagRef>> result = new LinkedHashMap<>();
        for (Long serviceId : serviceIds) {
            Set<Long> linked = tagsByService.getOrDefault(serviceId, Set.of());
            List<TagRef> refs = new ArrayList<>();
            for (TagEntity tag : tags) {
                if (linked.contains(tag.getId())) {
                    refs.add(new TagRef(tag.getId(), tag.getName(), tag.getColor()));
                }
            }
            result.put(serviceId, refs);
        }
        return result;
    }

    private List<Long> parseTagFilter(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> values = Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
        if (values.isEmpty()) {
            return List.of();
        }
        return validator.parseIds(values, "tagIds");
    }

    private void audit(
            Principal actor,
            String action,
            String targetType,
            Long targetId,
            String targetName,
            Map<String, Object> detail) {
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                .userId(actor.userId())
                .userName(actor.username())
                .targetType(targetType)
                .targetId(targetId)
                .targetName(targetName)
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
    }

    private static BizException conflict(ServiceDetail current) {
        return new BizException(
                ErrorCode.CONFLICT, ErrorCode.CONFLICT.defaultMessage(), Map.of("current", current));
    }
}
