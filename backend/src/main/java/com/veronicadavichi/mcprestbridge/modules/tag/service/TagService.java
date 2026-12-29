package com.veronicadavichi.mcprestbridge.modules.tag.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.mapper.DialectSqlMapper;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceTagMapper;
import com.veronicadavichi.mcprestbridge.modules.service.model.ServiceTagLink;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceValidator;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagCreateRequest;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagRenameRequest;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagRenameResponse;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagUpdateRequest;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagView;
import com.veronicadavichi.mcprestbridge.modules.tag.entity.TagEntity;
import com.veronicadavichi.mcprestbridge.modules.tag.mapper.TagMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TagService {

    private static final Pattern COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    private static final int MAX_RENAME_TAGS = 100;

    private final TagMapper tagMapper;
    private final ServiceMapper serviceMapper;
    private final ServiceTagMapper serviceTagMapper;
    private final DialectSqlMapper dialectSqlMapper;
    private final SnowflakeIdGenerator idGenerator;
    private final AuditService auditService;
    private final ServiceValidator validator;
    private final Clock clock;

    public TagService(
            TagMapper tagMapper,
            ServiceMapper serviceMapper,
            ServiceTagMapper serviceTagMapper,
            DialectSqlMapper dialectSqlMapper,
            SnowflakeIdGenerator idGenerator,
            AuditService auditService,
            ServiceValidator validator,
            Clock clock) {
        this.tagMapper = tagMapper;
        this.serviceMapper = serviceMapper;
        this.serviceTagMapper = serviceTagMapper;
        this.dialectSqlMapper = dialectSqlMapper;
        this.idGenerator = idGenerator;
        this.auditService = auditService;
        this.validator = validator;
        this.clock = clock;
    }

    public List<TagView> list() {
        List<TagEntity> tags = tagMapper.selectList(new QueryWrapper<TagEntity>()
                .orderByAsc("name_norm", "id"));
        if (tags.isEmpty()) {
            return List.of();
        }
        List<Long> tagIds = tags.stream().map(TagEntity::getId).toList();
        Set<Long> liveServiceIds = liveServiceIds();
        Map<Long, Integer> counts = new HashMap<>();
        for (ServiceTagLink link : serviceTagMapper.selectLinksByTagIds(tagIds)) {
            if (liveServiceIds.contains(link.getServiceId())) {
                counts.merge(link.getTagId(), 1, Integer::sum);
            }
        }
        List<TagView> views = new ArrayList<>();
        for (TagEntity tag : tags) {
            views.add(toView(tag, counts.getOrDefault(tag.getId(), 0)));
        }
        return views;
    }

    @Transactional
    public TagView create(TagCreateRequest request, Principal actor) {
        List<ValidationError> errors = new ArrayList<>();
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        String name = validateName(request.name(), "name", errors);
        String color = validateColor(request.color(), "color", errors);
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        String nameNorm = TextNormalizer.normalize(name);
        if (tagMapper.selectCount(new QueryWrapper<TagEntity>().eq("name_norm", nameNorm)) > 0) {
            throw new BizException(ErrorCode.DUPLICATE, "标签名已存在");
        }
        Instant now = clock.instant();
        TagEntity tag = new TagEntity();
        tag.setId(idGenerator.nextId());
        tag.setName(name);
        tag.setNameNorm(nameNorm);
        tag.setColor(color);
        tag.setCreatedAt(now);
        tag.setCreatedBy(actor.userId());
        tag.setUpdatedAt(now);
        tag.setUpdatedBy(actor.userId());
        tag.setVersion(0);
        tag.setDeletedSeq(0L);
        try {
            tagMapper.insert(tag);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        audit(actor, "TAG_CREATE", "TAG", tag.getId(), name,
                Map.of("id", tag.getId(), "name", name, "version", 0));
        return toView(tag, 0);
    }

    @Transactional
    public TagView update(long id, TagUpdateRequest request, Principal actor) {
        TagEntity current = requireTag(id);
        TagView currentView = toView(current, countLiveServices(id));
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        if (request.getVersion() == null
                || request.getVersion().intValue() != current.getVersion().intValue()) {
            throw conflict(currentView);
        }
        List<ValidationError> errors = new ArrayList<>();
        if (!request.isNameProvided() && !request.isColorProvided()) {
            errors.add(new ValidationError("_global", "至少提供 name 或 color"));
        }
        String name = request.isNameProvided()
                ? validateName(request.getName(), "name", errors) : null;
        String color = request.isColorProvided()
                ? validateColor(request.getColor(), "color", errors) : null;
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        String nameNorm = name == null ? null : TextNormalizer.normalize(name);
        if (nameNorm != null && tagMapper.selectCount(new QueryWrapper<TagEntity>()
                .eq("name_norm", nameNorm).ne("id", id)) > 0) {
            throw new BizException(ErrorCode.DUPLICATE, "标签名已存在");
        }
        Instant now = clock.instant();
        if (request.isNameProvided()) {
            current.setName(name);
            current.setNameNorm(nameNorm);
        }
        if (request.isColorProvided()) {
            current.setColor(color);
        }
        current.setUpdatedAt(now);
        current.setUpdatedBy(actor.userId());
        try {
            if (tagMapper.updateById(current) == 0) {
                throw conflict(toView(requireTag(id), countLiveServices(id)));
            }
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        TagEntity updated = requireTag(id);
        audit(actor, "TAG_UPDATE", "TAG", id, updated.getName(),
                Map.of("id", id, "name", updated.getName(), "version", updated.getVersion()));
        return toView(updated, countLiveServices(id));
    }

    @Transactional
    public void delete(long id, Integer version, Principal actor) {
        TagEntity current = requireTag(id);
        int serviceCount = countLiveServices(id);
        if (version == null || version.intValue() != current.getVersion().intValue()) {
            throw conflict(toView(current, serviceCount));
        }
        List<Long> affected = liveServiceIdsLinkedTo(List.of(id));
        Instant now = clock.instant();
        Timestamp ts = Timestamp.from(now);
        int rows = tagMapper.softDeleteById(id, version, ts, actor.userId());
        if (rows == 0) {
            throw conflict(toView(requireTag(id), countLiveServices(id)));
        }
        serviceTagMapper.deleteByTagId(id);
        if (!affected.isEmpty()) {
            serviceMapper.bumpVersions(affected, ts, actor.userId());
        }
        audit(actor, "TAG_DELETE", "TAG", id, current.getName(),
                Map.of("id", id, "name", current.getName(), "count", affected.size()));
    }

    @Transactional
    public TagRenameResponse rename(TagRenameRequest request, Principal actor) {
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        List<ValidationError> errors = new ArrayList<>();
        String newName = validateName(request.newName(), "newName", errors);
        List<String> rawTagIds = request.tagIds() == null ? List.of() : request.tagIds();
        if (rawTagIds.size() > MAX_RENAME_TAGS) {
            errors.add(new ValidationError("tagIds", "tagIds 不能超过 100 个"));
        }
        List<Long> tagIds = validator.parseIds(rawTagIds, "tagIds");
        Map<Long, TagEntity> selectedMap = loadTags(tagIds, "tagIds", errors);
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        String nameNorm = TextNormalizer.normalize(newName);
        TagEntity target = tagMapper.selectOne(new QueryWrapper<TagEntity>()
                .eq("name_norm", nameNorm));
        Instant now = clock.instant();
        Timestamp ts = Timestamp.from(now);
        boolean created = false;
        boolean targetAlreadyBumped = false;
        List<Long> selectedIds = tagIds.stream().filter(selectedMap::containsKey).toList();
        List<Long> mergedIds = new ArrayList<>();
        int affectedCount = 0;
        if (selectedIds.isEmpty()) {
            if (target == null) {
                try {
                    tagMapper.insert(newTag(newName, nameNorm, now, actor));
                } catch (DuplicateKeyException ex) {
                    throw new BizException(ErrorCode.DUPLICATE, "标签名已存在");
                }
                target = tagMapper.selectOne(new QueryWrapper<TagEntity>()
                        .eq("name_norm", nameNorm));
                created = true;
            }
        } else if (target == null) {
            target = selectedIds.stream().map(selectedMap::get)
                    .min(java.util.Comparator.comparing(TagEntity::getId)).orElseThrow();
            target.setName(newName);
            target.setNameNorm(nameNorm);
            target.setUpdatedAt(now);
            target.setUpdatedBy(actor.userId());
            try {
                if (tagMapper.updateById(target) == 0) {
                    throw new BizException(ErrorCode.CONFLICT);
                }
            } catch (DuplicateKeyException ex) {
                throw new BizException(ErrorCode.DUPLICATE, "标签名已存在");
            }
            targetAlreadyBumped = true;
            target = requireTag(target.getId());
        }
        if (target != null) {
            Long targetId = target.getId();
            List<Long> selectedLiveServiceIds = liveServiceIdsLinkedTo(selectedIds);
            affectedCount = selectedLiveServiceIds.size();
            for (Long selectedId : selectedIds) {
                if (selectedId.equals(targetId)) {
                    continue;
                }
                TagEntity merged = selectedMap.get(selectedId);
                mergedIds.add(selectedId);
                List<ServiceTagLink> links = serviceTagMapper.selectLinksByTagIds(List.of(selectedId));
                for (ServiceTagLink link : links) {
                    dialectSqlMapper.insertServiceTagIgnore(
                            actor.tenantId(), link.getServiceId(), targetId, ts);
                }
                tagMapper.softDeleteWithoutVersion(selectedId, ts, actor.userId());
                serviceTagMapper.deleteByTagId(selectedId);
            }
            if (!targetAlreadyBumped && !mergedIds.isEmpty()) {
                // A rename or a merge changes the target row; bump once.
                TagEntity fresh = requireTag(targetId);
                fresh.setUpdatedAt(now);
                fresh.setUpdatedBy(actor.userId());
                if (tagMapper.updateById(fresh) == 0) {
                    throw new BizException(ErrorCode.CONFLICT);
                }
            }
            if (!selectedLiveServiceIds.isEmpty()) {
                serviceMapper.bumpVersions(selectedLiveServiceIds, ts, actor.userId());
            }
        }
        TagEntity resultTag = requireTag(target.getId());
        TagView view = toView(resultTag, countLiveServices(target.getId()));
        List<String> mergedTagIds = mergedIds.stream().map(String::valueOf).toList();
        audit(actor, "TAG_RENAME", "TAG", target.getId(), resultTag.getName(),
                Map.of("created", created, "mergedCount", mergedIds.size(),
                        "affectedServiceCount", affectedCount));
        return new TagRenameResponse(view, created, mergedTagIds, affectedCount);
    }

    private TagEntity newTag(String name, String nameNorm, Instant now, Principal actor) {
        TagEntity tag = new TagEntity();
        tag.setId(idGenerator.nextId());
        tag.setName(name);
        tag.setNameNorm(nameNorm);
        tag.setColor(null);
        tag.setCreatedAt(now);
        tag.setCreatedBy(actor.userId());
        tag.setUpdatedAt(now);
        tag.setUpdatedBy(actor.userId());
        tag.setVersion(0);
        tag.setDeletedSeq(0L);
        return tag;
    }

    private Map<Long, TagEntity> loadTags(List<Long> ids, String field, List<ValidationError> errors) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<TagEntity> found = tagMapper.selectList(new QueryWrapper<TagEntity>().in("id", ids));
        Map<Long, TagEntity> map = new LinkedHashMap<>();
        for (TagEntity tag : found) {
            map.put(tag.getId(), tag);
        }
        for (Long id : ids) {
            if (!map.containsKey(id)) {
                errors.add(new ValidationError(field, "标签不存在: " + id));
            }
        }
        return map;
    }

    private List<Long> liveServiceIdsLinkedTo(List<Long> tagIds) {
        if (tagIds.isEmpty()) {
            return List.of();
        }
        Set<Long> linked = new LinkedHashSet<>();
        for (ServiceTagLink link : serviceTagMapper.selectLinksByTagIds(tagIds)) {
            linked.add(link.getServiceId());
        }
        if (linked.isEmpty()) {
            return List.of();
        }
        List<Long> live = new ArrayList<>();
        for (ServiceEntity entity : serviceMapper.selectList(
                new QueryWrapper<ServiceEntity>().select("id").in("id", linked))) {
            live.add(entity.getId());
        }
        return live;
    }

    private Set<Long> liveServiceIds() {
        Set<Long> live = new HashSet<>();
        for (ServiceEntity entity : serviceMapper.selectList(
                new QueryWrapper<ServiceEntity>().select("id"))) {
            live.add(entity.getId());
        }
        return live;
    }

    private int countLiveServices(long tagId) {
        return liveServiceIdsLinkedTo(List.of(tagId)).size();
    }

    private TagEntity requireTag(long id) {
        TagEntity tag = tagMapper.selectById(id);
        if (tag == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "标签不存在");
        }
        return tag;
    }

    private TagView toView(TagEntity tag, int serviceCount) {
        return new TagView(
                tag.getId(), tag.getName(), tag.getColor(), tag.getVersion(), serviceCount,
                tag.getCreatedAt(), tag.getUpdatedAt());
    }

    private static String validateName(String raw, String field, List<ValidationError> errors) {
        String name = raw == null ? null : raw.trim();
        if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > 50) {
            errors.add(new ValidationError(field, "标签名长度必须为 1..50"));
            return null;
        }
        return name;
    }

    private static String validateColor(String raw, String field, List<ValidationError> errors) {
        if (raw == null) {
            return null;
        }
        String color = raw.trim();
        if (!COLOR.matcher(color).matches()) {
            errors.add(new ValidationError(field, "颜色必须为 #RRGGBB 或 null"));
            return null;
        }
        return color;
    }

    private void audit(
            Principal actor, String action, String targetType, Long targetId,
            String targetName, Map<String, Object> detail) {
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

    private static BizException conflict(TagView current) {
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
