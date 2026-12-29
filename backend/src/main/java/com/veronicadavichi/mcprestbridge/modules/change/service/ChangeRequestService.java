package com.veronicadavichi.mcprestbridge.modules.change.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.common.SensitiveValues;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestApproveResponse;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestDetail;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestStatusResponse;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestSubmitRequest;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestSubmitResponse;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestSummary;
import com.veronicadavichi.mcprestbridge.modules.change.entity.ChangeRequestEntity;
import com.veronicadavichi.mcprestbridge.modules.change.mapper.ChangeRequestMapper;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceDetail;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceInput;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceService;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolDetail;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolInput;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolService;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import com.veronicadavichi.mcprestbridge.notifications.NotificationEvent;
import com.veronicadavichi.mcprestbridge.notifications.NotificationPublisher;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Draft-style change approval (010): submission validations R1-R5, CAS
 * approval + revalidation + atomic application through 004/005 domain methods,
 * reject/withdraw, masked detail, audit and after-commit notification events.
 */
@Service
public class ChangeRequestService {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final Set<String> TARGET_TYPES = Set.of("SERVICE", "TOOL");
    private static final Set<String> ACTIONS = Set.of("CREATE", "UPDATE", "DELETE");
    private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "REJECTED", "WITHDRAWN");
    private static final int MAX_NAME_NORM = 120;

    private final ChangeRequestMapper mapper;
    private final ConfigService configService;
    private final PermissionService permissionService;
    private final ServiceService serviceService;
    private final ToolService toolService;
    private final AuditService auditService;
    private final SnowflakeIdGenerator idGenerator;
    private final NotificationPublisher notificationPublisher;
    private final UserMapper userMapper;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    public ChangeRequestService(
            ChangeRequestMapper mapper,
            ConfigService configService,
            PermissionService permissionService,
            ServiceService serviceService,
            ToolService toolService,
            AuditService auditService,
            SnowflakeIdGenerator idGenerator,
            NotificationPublisher notificationPublisher,
            UserMapper userMapper,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.mapper = mapper;
        this.configService = configService;
        this.permissionService = permissionService;
        this.serviceService = serviceService;
        this.toolService = toolService;
        this.auditService = auditService;
        this.idGenerator = idGenerator;
        this.notificationPublisher = notificationPublisher;
        this.userMapper = userMapper;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ---- submit (R1-R5) -----------------------------------------------------

    public ChangeRequestSubmitResponse submit(ChangeRequestSubmitRequest request, Principal actor) {
        requireApprovalAccess(actor);
        if (request == null) {
            throw validation("body", "请求体不能为空");
        }
        String targetType = normalizeTargetType(request.targetType());
        String action = normalizeAction(request.action());
        boolean create = "CREATE".equals(action);
        boolean delete = "DELETE".equals(action);
        if (create) {
            if (request.targetId() != null && !request.targetId().isBlank()) {
                throw validation("targetId", "CREATE 不允许 targetId");
            }
            if (request.baseVersion() != null) {
                throw validation("baseVersion", "CREATE 不允许 baseVersion");
            }
        } else {
            if (request.targetId() == null || request.targetId().isBlank()) {
                throw validation("targetId", "targetId 必填");
            }
            if (request.baseVersion() == null) {
                throw validation("baseVersion", "baseVersion 必填");
            }
        }
        if (delete) {
            if (request.draft() != null && !request.draft().isNull()) {
                throw validation("draft", "DELETE 不允许 draft");
            }
        } else if (request.draft() == null || request.draft().isNull() || !request.draft().isObject()) {
            throw validation("draft", "draft 必填且必须为对象");
        }
        String[] dedupRef = new String[1];
        try {
            return transactionTemplate.execute(status -> {
                Prepared p = "SERVICE".equals(targetType)
                        ? prepareService(request, action, dedupRef)
                        : prepareTool(request, action, dedupRef);
                Instant now = clock.instant();
                long id = idGenerator.nextId();
                ChangeRequestEntity entity = new ChangeRequestEntity();
                entity.setId(id);
                entity.setTenantId(actor.tenantId());
                entity.setTargetType(targetType);
                entity.setAction(action);
                entity.setTargetId(p.targetId());
                entity.setTargetNameNorm(p.nameNorm());
                entity.setParentServiceId(p.parentServiceId());
                entity.setBaseVersion(p.baseVersion());
                entity.setDraftJson(p.draftJson());
                entity.setStatus("PENDING");
                entity.setDedupKey(p.dedupKey());
                entity.setRequesterUserId(actor.userId());
                entity.setRequesterName(displayName(actor));
                entity.setCreatedAt(now);
                entity.setCreatedBy(actor.userId());
                entity.setUpdatedAt(now);
                entity.setUpdatedBy(actor.userId());
                entity.setVersion(0);
                mapper.insertRequest(entity, p.draftJson());
                auditRequest(actor, "REQUEST_SUBMIT", entity, "PENDING", p.targetName());
                notificationPublisher.publish(NotificationEvent.builder(
                                NotificationEvent.REQUEST_SUBMITTED, actor.tenantId())
                        .actor(actor.userId(), displayName(actor))
                        .target(targetType, p.targetId(), p.targetName())
                        .request(id, action)
                        .requester(actor.userId(), displayName(actor))
                        .createdAt(now)
                        .build());
                return new ChangeRequestSubmitResponse(id, "PENDING", p.baseVersion(), now);
            });
        } catch (DuplicateKeyException ex) {
            ChangeRequestEntity existing = dedupRef[0] == null ? null
                    : findOne(new QueryWrapper<ChangeRequestEntity>().eq("dedup_key", dedupRef[0]));
            LinkedHashMap<String, Object> data = new LinkedHashMap<>();
            if (existing != null) {
                data.put("existingRequestId", existing.getId());
            }
            throw new BizException(ErrorCode.DUPLICATE, "存在进行中的变更申请", data);
        }
    }

    private record Prepared(
            Long targetId,
            String nameNorm,
            Long parentServiceId,
            Integer baseVersion,
            String draftJson,
            String dedupKey,
            String targetName) {
    }

    private Prepared prepareService(
            ChangeRequestSubmitRequest request, String action, String[] dedupRef) {
        if (request.parentServiceId() != null && !request.parentServiceId().isBlank()) {
            throw validation("parentServiceId", "服务申请不允许 parentServiceId");
        }
        if ("CREATE".equals(action)) {
            ServiceInput input = parseDraft(request.draft(), ServiceInput.class, "ServiceInput");
            String name = requireText(input.name(), "draft.name");
            serviceService.validateDraft(input, null);
            String nameNorm = normalizeName(name);
            String dedupKey = "C:SERVICE:" + nameNorm;
            dedupRef[0] = dedupKey;
            ensureNoPendingDedup(dedupKey);
            return new Prepared(null, nameNorm, null, null, request.draft().toString(), dedupKey, name);
        }
        long targetId = parseId(request.targetId(), "targetId");
        ServiceDetail current = serviceService.get(targetId);
        checkBaseVersion(request.baseVersion(), current.version(), current);
        String nameNorm = normalizeName(current.name());
        String dedupKey = "P:SERVICE:" + targetId;
        dedupRef[0] = dedupKey;
        ensureNoPendingDedup(dedupKey);
        if ("DELETE".equals(action)) {
            return new Prepared(targetId, nameNorm, null, request.baseVersion(), "null", dedupKey, current.name());
        }
        ServiceInput input = parseDraft(request.draft(), ServiceInput.class, "ServiceInput");
        String name = requireText(input.name(), "draft.name");
        serviceService.validateDraft(input, targetId);
        return new Prepared(targetId, nameNorm, null, request.baseVersion(),
                request.draft().toString(), dedupKey, name);
    }

    private Prepared prepareTool(
            ChangeRequestSubmitRequest request, String action, String[] dedupRef) {
        if ("CREATE".equals(action)) {
            if (request.parentServiceId() == null || request.parentServiceId().isBlank()) {
                throw validation("parentServiceId", "创建工具必须提供 parentServiceId");
            }
            long parent = parseId(request.parentServiceId(), "parentServiceId");
            ToolInput input = parseDraft(request.draft(), ToolInput.class, "ToolInput");
            long draftService = parseId(input.serviceId(), "draft.serviceId");
            if (parent != draftService) {
                throw validation("draft.serviceId", "draft.serviceId 必须等于 parentServiceId");
            }
            ensureNoPendingParentService(parent);
            String name = requireText(input.name(), "draft.name");
            toolService.validateDraft(input, null);
            String nameNorm = normalizeName(name);
            String dedupKey = "C:TOOL:" + nameNorm;
            dedupRef[0] = dedupKey;
            ensureNoPendingDedup(dedupKey);
            return new Prepared(null, nameNorm, parent, null, request.draft().toString(), dedupKey, name);
        }
        long targetId = parseId(request.targetId(), "targetId");
        ToolDetail current = toolService.get(targetId);
        checkBaseVersion(request.baseVersion(), current.version(), current);
        long parent = current.serviceId();
        Long requestParent = optionalId(request.parentServiceId(), "parentServiceId");
        if (requestParent != null && requestParent != parent) {
            throw validation("parentServiceId", "parentServiceId 与目标所属服务不一致");
        }
        ensureNoPendingParentService(parent);
        String dedupKey = "P:TOOL:" + targetId;
        dedupRef[0] = dedupKey;
        ensureNoPendingDedup(dedupKey);
        String nameNorm = normalizeName(current.name());
        if ("DELETE".equals(action)) {
            return new Prepared(targetId, nameNorm, parent, request.baseVersion(), "null", dedupKey, current.name());
        }
        ToolInput input = parseDraft(request.draft(), ToolInput.class, "ToolInput");
        if (input.serviceId() == null || input.serviceId().isBlank()) {
            input = withServiceId(input, String.valueOf(parent));
        } else if (parseId(input.serviceId(), "draft.serviceId") != parent) {
            throw validation("draft.serviceId", "draft.serviceId 必须等于目标所属服务");
        }
        String name = requireText(input.name(), "draft.name");
        toolService.validateDraft(input, targetId);
        return new Prepared(targetId, nameNorm, parent, request.baseVersion(),
                JSON.writeValueAsString(input), dedupKey, name);
    }

    private void ensureNoPendingDedup(String dedupKey) {
        ChangeRequestEntity existing = findOne(new QueryWrapper<ChangeRequestEntity>()
                .eq("dedup_key", dedupKey));
        if (existing != null) {
            throw duplicate(existing.getId());
        }
    }

    private void ensureNoPendingParentService(long parentServiceId) {
        ChangeRequestEntity existing = findOne(new QueryWrapper<ChangeRequestEntity>()
                .eq("target_type", "SERVICE")
                .eq("target_id", parentServiceId)
                .eq("status", "PENDING"));
        if (existing != null) {
            throw duplicate(existing.getId());
        }
    }

    // ---- approval application (CAS + revalidation + atomic) ------------------

    @Transactional
    public ChangeRequestApproveResponse approve(long id, String comment, Principal actor) {
        requireReviewer(actor);
        String trimmed = trimToNull(comment);
        if (trimmed != null && trimmed.length() > 500) {
            throw validation("comment", "comment 不能超过 500 个字符");
        }
        ChangeRequestEntity request = requireRequest(id);
        if (!"PENDING".equals(request.getStatus())) {
            throw terminal();
        }
        Instant now = clock.instant();
        int rows = mapper.casApprove(id, actor.tenantId(), actor.userId(), now, trimmed, now,
                "D:" + id, now, actor.userId());
        if (rows == 0) {
            throw new BizException(ErrorCode.CONFLICT, "申请已被处理，请刷新后重试");
        }
        Applied applied = apply(request, actor);
        ChangeRequestEntity patch = new ChangeRequestEntity();
        patch.setId(id);
        patch.setAppliedObjectId(applied.objectId());
        patch.setUpdatedAt(now);
        patch.setUpdatedBy(actor.userId());
        mapper.updateById(patch);
        auditRequest(actor, "REQUEST_APPROVE", request, "APPROVED", applied.targetName());
        notificationPublisher.publish(NotificationEvent.builder(
                        NotificationEvent.REQUEST_APPROVED, actor.tenantId())
                .actor(actor.userId(), displayName(actor))
                .target(request.getTargetType(), applied.objectId(), applied.targetName())
                .request(id, request.getAction())
                .requester(request.getRequesterUserId(), request.getRequesterName())
                .comment(trimmed)
                .createdAt(now)
                .build());
        notificationPublisher.publish(NotificationEvent.builder(
                        objectEventType(request.getAction()), actor.tenantId())
                .actor(actor.userId(), displayName(actor))
                .target(request.getTargetType(), applied.objectId(), applied.targetName())
                .request(id, request.getAction())
                .cascadeToolCount(applied.cascadeToolCount())
                .createdAt(now)
                .build());
        return new ChangeRequestApproveResponse(id, "APPROVED", applied.objectId(), now);
    }

    private record Applied(Long objectId, String targetName, Integer cascadeToolCount) {
    }

    private Applied apply(ChangeRequestEntity request, Principal actor) {
        String type = request.getTargetType();
        String action = request.getAction();
        try {
            if ("SERVICE".equals(type)) {
                if ("CREATE".equals(action)) {
                    ServiceInput input = withServiceVersion(
                            parseDraftText(request.getDraftJson(), ServiceInput.class, "ServiceInput"), null);
                    ServiceDetail created = serviceService.create(input, actor);
                    return new Applied(created.id(), created.name(), null);
                }
                ServiceDetail current = currentService(request.getTargetId());
                if (request.getBaseVersion() == null
                        || request.getBaseVersion().intValue() != current.version()) {
                    throw conflict(current);
                }
                if ("UPDATE".equals(action)) {
                    ServiceInput input = withServiceVersion(
                            parseDraftText(request.getDraftJson(), ServiceInput.class, "ServiceInput"),
                            request.getBaseVersion());
                    ServiceDetail updated = serviceService.update(request.getTargetId(), input, actor);
                    return new Applied(updated.id(), updated.name(), null);
                }
                int cascade = serviceService.countActiveTools(request.getTargetId());
                String name = current.name();
                serviceService.delete(request.getTargetId(), request.getBaseVersion(), actor);
                return new Applied(request.getTargetId(), name, cascade);
            }
            if ("CREATE".equals(action)) {
                ToolInput input = withToolVersion(
                        parseDraftText(request.getDraftJson(), ToolInput.class, "ToolInput"), null);
                ToolDetail created = toolService.create(input, actor);
                return new Applied(created.id(), created.name(), null);
            }
            ToolDetail current = currentTool(request.getTargetId());
            if (request.getBaseVersion() == null
                    || request.getBaseVersion().intValue() != current.version()) {
                throw conflict(current);
            }
            if ("UPDATE".equals(action)) {
                ToolInput input = withToolVersion(
                        parseDraftText(request.getDraftJson(), ToolInput.class, "ToolInput"),
                        request.getBaseVersion());
                ToolDetail updated = toolService.update(request.getTargetId(), input, actor);
                return new Applied(updated.id(), updated.name(), null);
            }
            String name = current.name();
            toolService.delete(request.getTargetId(), request.getBaseVersion(), actor);
            return new Applied(request.getTargetId(), name, null);
        } catch (BizException ex) {
            // 004/005 direct create reports a duplicate name as 40901; approval CREATE requires 40002.
            if ("CREATE".equals(action) && ex.errorCode() == ErrorCode.CONFLICT) {
                throw new BizException(ErrorCode.DUPLICATE, "名称已存在");
            }
            throw ex;
        }
    }

    private ServiceDetail currentService(long id) {
        try {
            return serviceService.get(id);
        } catch (BizException ex) {
            if (ex.errorCode() == ErrorCode.NOT_FOUND) {
                throw conflict(null);
            }
            throw ex;
        }
    }

    private ToolDetail currentTool(long id) {
        try {
            return toolService.get(id);
        } catch (BizException ex) {
            if (ex.errorCode() == ErrorCode.NOT_FOUND) {
                throw conflict(null);
            }
            throw ex;
        }
    }

    // ---- reject / withdraw ---------------------------------------------------

    @Transactional
    public ChangeRequestStatusResponse reject(long id, String comment, Principal actor) {
        requireReviewer(actor);
        String trimmed = trimToNull(comment);
        if (trimmed == null) {
            throw validation("comment", "驳回必须填写原因");
        }
        if (trimmed.length() > 500) {
            throw validation("comment", "comment 不能超过 500 个字符");
        }
        ChangeRequestEntity request = requireRequest(id);
        if (!"PENDING".equals(request.getStatus())) {
            throw terminal();
        }
        Instant now = clock.instant();
        int rows = mapper.casReject(id, actor.tenantId(), actor.userId(), now, trimmed,
                "D:" + id, now, actor.userId());
        if (rows == 0) {
            throw new BizException(ErrorCode.CONFLICT, "申请已被处理，请刷新后重试");
        }
        auditRequest(actor, "REQUEST_REJECT", request, "REJECTED", displayName(request));
        notificationPublisher.publish(NotificationEvent.builder(
                        NotificationEvent.REQUEST_REJECTED, actor.tenantId())
                .actor(actor.userId(), displayName(actor))
                .target(request.getTargetType(), request.getTargetId(), displayName(request))
                .request(id, request.getAction())
                .requester(request.getRequesterUserId(), request.getRequesterName())
                .comment(trimmed)
                .createdAt(now)
                .build());
        return new ChangeRequestStatusResponse(id, "REJECTED");
    }

    @Transactional
    public ChangeRequestStatusResponse withdraw(long id, Principal actor) {
        requireApprovalAccess(actor);
        ChangeRequestEntity request = requireRequest(id);
        if (!request.getRequesterUserId().equals(actor.userId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有申请人可以撤回");
        }
        if (!"PENDING".equals(request.getStatus())) {
            throw terminal();
        }
        Instant now = clock.instant();
        int rows = mapper.casWithdraw(id, actor.tenantId(), "D:" + id, now, actor.userId());
        if (rows == 0) {
            throw new BizException(ErrorCode.CONFLICT, "申请已被处理，请刷新后重试");
        }
        auditRequest(actor, "REQUEST_WITHDRAW", request, "WITHDRAWN", displayName(request));
        return new ChangeRequestStatusResponse(id, "WITHDRAWN");
    }

    // ---- list / mine / detail ------------------------------------------------

    public PageResult<ChangeRequestSummary> list(
            String status, String targetType, String action, String requesterId,
            PageParams params, Principal actor) {
        requireReviewer(actor);
        String resolvedStatus = status == null || status.isBlank() ? "PENDING" : validateStatus(status.trim());
        String resolvedType = validateOptionalTargetType(targetType);
        String resolvedAction = validateOptionalAction(action);
        Long requester = requesterId == null || requesterId.isBlank() ? null
                : parseNonNegativeId(requesterId, "requesterId");
        QueryWrapper<ChangeRequestEntity> query = new QueryWrapper<>();
        query.eq("status", resolvedStatus);
        if (resolvedType != null) {
            query.eq("target_type", resolvedType);
        }
        if (resolvedAction != null) {
            query.eq("action", resolvedAction);
        }
        if (requester != null) {
            query.eq("requester_user_id", requester);
        }
        query.orderByDesc("created_at", "id");
        Page<ChangeRequestEntity> page = mapper.selectPage(
                new Page<>(params.page(), params.pageSize()), query);
        return PageResult.of(toSummaries(page.getRecords()), page.getTotal(), params);
    }

    public PageResult<ChangeRequestSummary> mine(String status, PageParams params, Principal actor) {
        requireApprovalAccess(actor);
        QueryWrapper<ChangeRequestEntity> query = new QueryWrapper<>();
        query.eq("requester_user_id", actor.userId());
        if (status != null && !status.isBlank()) {
            query.eq("status", validateStatus(status.trim()));
        }
        query.orderByDesc("created_at", "id");
        Page<ChangeRequestEntity> page = mapper.selectPage(
                new Page<>(params.page(), params.pageSize()), query);
        return PageResult.of(toSummaries(page.getRecords()), page.getTotal(), params);
    }

    public ChangeRequestDetail detail(long id, Principal actor) {
        ChangeRequestEntity request = requireRequest(id);
        boolean reviewer = permissionService.can(actor, PermissionService.Action.CHANGE_REQUEST_REVIEW,
                new PermissionService.Target(actor.tenantId()));
        if (!reviewer) {
            if (!request.getRequesterUserId().equals(actor.userId())) {
                throw new BizException(ErrorCode.FORBIDDEN, "无权限查看该申请");
            }
            requireApprovalAccess(actor);
        }
        JsonNode targetCurrent = null;
        boolean targetMissing = false;
        if (!"CREATE".equals(request.getAction())) {
            try {
                Object target = "SERVICE".equals(request.getTargetType())
                        ? serviceService.get(request.getTargetId())
                        : toolService.get(request.getTargetId());
                targetCurrent = toNode(target);
            } catch (BizException ex) {
                if (ex.errorCode() == ErrorCode.NOT_FOUND) {
                    targetMissing = true;
                } else {
                    throw ex;
                }
            }
        }
        return new ChangeRequestDetail(
                request.getId(), request.getTargetType(), request.getAction(), request.getTargetId(),
                request.getParentServiceId(), displayName(request), request.getBaseVersion(),
                request.getStatus(), request.getRequesterUserId(), request.getRequesterName(),
                request.getCreatedAt(), request.getReviewedAt(), request.getReviewerUserId(),
                userName(request.getReviewerUserId()), maskedDraft(request), targetCurrent, targetMissing);
    }

    private ChangeRequestEntity requireRequest(long id) {
        ChangeRequestEntity request = mapper.selectById(id);
        if (request == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "申请不存在");
        }
        return request;
    }

    private ChangeRequestEntity findOne(QueryWrapper<ChangeRequestEntity> query) {
        List<ChangeRequestEntity> rows = mapper.selectList(query);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<ChangeRequestSummary> toSummaries(List<ChangeRequestEntity> rows) {
        Set<Long> reviewerIds = new HashSet<>();
        for (ChangeRequestEntity row : rows) {
            if (row.getReviewerUserId() != null && row.getReviewerUserId() > 0) {
                reviewerIds.add(row.getReviewerUserId());
            }
        }
        Map<Long, String> names = new HashMap<>();
        if (!reviewerIds.isEmpty()) {
            for (UserEntity user : userMapper.selectBatchIds(reviewerIds)) {
                names.put(user.getId(), userNameOf(user));
            }
        }
        List<ChangeRequestSummary> summaries = new ArrayList<>();
        for (ChangeRequestEntity row : rows) {
            summaries.add(new ChangeRequestSummary(
                    row.getId(), row.getTargetType(), row.getAction(), row.getTargetId(),
                    row.getParentServiceId(), displayName(row), row.getBaseVersion(), row.getStatus(),
                    row.getRequesterUserId(), row.getRequesterName(), row.getCreatedAt(),
                    row.getReviewedAt(), row.getReviewerUserId(), names.get(row.getReviewerUserId())));
        }
        return summaries;
    }

    // ---- masking / display helpers -------------------------------------------

    private JsonNode maskedDraft(ChangeRequestEntity request) {
        if ("DELETE".equals(request.getAction())) {
            return null;
        }
        JsonNode draft;
        try {
            draft = JSON.readTree(request.getDraftJson());
        } catch (RuntimeException ex) {
            return null;
        }
        if (draft == null || !draft.isObject()) {
            return draft;
        }
        ObjectNode copy = (ObjectNode) draft.deepCopy();
        if ("SERVICE".equals(request.getTargetType())) {
            maskParams(copy.get("authParams"));
        } else {
            maskParams(copy.get("pathParams"));
            maskParams(copy.get("headers"));
            maskParams(copy.get("cookies"));
            maskParams(copy.get("queryParams"));
            JsonNode body = copy.get("requestBody");
            if (body != null && body.isObject()) {
                maskParams(body.get("params"));
            }
        }
        return copy;
    }

    private static void maskParams(JsonNode array) {
        if (array == null || !array.isArray()) {
            return;
        }
        for (JsonNode item : array) {
            if (!item.isObject()) {
                continue;
            }
            ObjectNode object = (ObjectNode) item;
            JsonNode sensitiveNode = object.get("sensitive");
            boolean sensitive = sensitiveNode == null || sensitiveNode.isNull() || sensitiveNode.asBoolean();
            JsonNode value = object.get("value");
            if (sensitive && value != null && !value.isNull()) {
                object.put("value", SensitiveValues.MASK);
            }
        }
    }

    private String displayName(ChangeRequestEntity request) {
        if (!"DELETE".equals(request.getAction())) {
            try {
                JsonNode draft = JSON.readTree(request.getDraftJson());
                JsonNode name = draft == null ? null : draft.get("name");
                if (name != null && name.isString() && !name.asString().isBlank()) {
                    return name.asString();
                }
            } catch (RuntimeException ignored) {
                // fall through to stored normalized name
            }
        }
        return request.getTargetNameNorm();
    }

    private String userName(Long userId) {
        if (userId == null || userId <= 0) {
            return null;
        }
        try {
            UserEntity user = userMapper.selectById(userId);
            return userNameOf(user);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String userNameOf(UserEntity user) {
        if (user == null) {
            return null;
        }
        return user.getDisplayName() == null || user.getDisplayName().isBlank()
                ? user.getUsername() : user.getDisplayName();
    }

    private String objectEventType(String action) {
        return switch (action) {
            case "CREATE" -> NotificationEvent.OBJECT_CREATED;
            case "UPDATE" -> NotificationEvent.OBJECT_UPDATED;
            default -> NotificationEvent.OBJECT_DELETED;
        };
    }

    // ---- permissions ---------------------------------------------------------

    private void requireReviewer(Principal actor) {
        permissionService.require(actor, PermissionService.Action.CHANGE_REQUEST_REVIEW,
                new PermissionService.Target(actor.tenantId()));
    }

    /**
     * USER may use the approval flow only in APPROVAL mode; ADMIN+ may always
     * use it (and can still edit directly in both modes).
     */
    private void requireApprovalAccess(Principal actor) {
        PermissionService.Target target = new PermissionService.Target(actor.tenantId());
        if (permissionService.can(actor, PermissionService.Action.CHANGE_REQUEST_REVIEW, target)) {
            return;
        }
        permissionService.require(actor, PermissionService.Action.CHANGE_REQUEST_SUBMIT, target);
        if (!"APPROVAL".equals(configService.changeMode(actor.tenantId()))) {
            throw new BizException(ErrorCode.FORBIDDEN, "当前租户未开启审批模式");
        }
    }

    // ---- audit ---------------------------------------------------------------

    private void auditRequest(
            Principal actor, String action, ChangeRequestEntity request,
            String status, String targetName) {
        LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
        detail.put("targetType", request.getTargetType());
        detail.put("action", request.getAction());
        if (request.getTargetId() != null) {
            detail.put("targetId", request.getTargetId());
        }
        detail.put("status", status);
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                .userId(actor.userId())
                .userName(actor.username())
                .targetType("CHANGE_REQUEST")
                .targetId(request.getId())
                .targetName(targetName)
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
    }

    // ---- validation / parse helpers -----------------------------------------

    private static String normalizeTargetType(String raw) {
        String value = raw == null ? "" : raw.trim();
        if ("PROMPT".equals(value) || "RESOURCE".equals(value)) {
            throw validation("targetType", "目标类型暂不支持");
        }
        if (!TARGET_TYPES.contains(value)) {
            throw validation("targetType", "targetType 仅支持 SERVICE|TOOL");
        }
        return value;
    }

    private static String normalizeAction(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (!ACTIONS.contains(value)) {
            throw validation("action", "action 仅支持 CREATE|UPDATE|DELETE");
        }
        return value;
    }

    private static String validateStatus(String raw) {
        if (!STATUSES.contains(raw)) {
            throw validation("status", "status 非法");
        }
        return raw;
    }

    private static String validateOptionalTargetType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (!TARGET_TYPES.contains(value)) {
            throw validation("targetType", "targetType 仅支持 SERVICE|TOOL");
        }
        return value;
    }

    private static String validateOptionalAction(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (!ACTIONS.contains(value)) {
            throw validation("action", "action 仅支持 CREATE|UPDATE|DELETE");
        }
        return value;
    }

    private static void checkBaseVersion(Integer baseVersion, int currentVersion, Object currentDetail) {
        if (baseVersion == null || baseVersion.intValue() != currentVersion) {
            throw conflict(currentDetail);
        }
    }

    private static BizException conflict(Object current) {
        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
        data.put("current", current);
        return new BizException(ErrorCode.CONFLICT, ErrorCode.CONFLICT.defaultMessage(), data);
    }

    private static BizException duplicate(Long existingRequestId) {
        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
        if (existingRequestId != null) {
            data.put("existingRequestId", existingRequestId);
        }
        return new BizException(ErrorCode.DUPLICATE, "存在进行中的变更申请", data);
    }

    private static BizException terminal() {
        return new BizException(ErrorCode.STATE_NOT_ALLOWED, "申请已处理");
    }

    private static BizException validation(String field, String message) {
        return new BizException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }

    private static long parseId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw validation(field, "不能为空");
        }
        try {
            long value = Long.parseLong(raw.trim());
            if (value <= 0) {
                throw validation(field, "id 非法");
            }
            return value;
        } catch (NumberFormatException ex) {
            throw validation(field, "id 非法");
        }
    }

    private static Long optionalId(String raw, String field) {
        return raw == null || raw.isBlank() ? null : parseId(raw, field);
    }

    private static long parseNonNegativeId(String raw, String field) {
        try {
            long value = Long.parseLong(raw.trim());
            if (value < 0) {
                throw validation(field, "id 非法");
            }
            return value;
        } catch (NumberFormatException ex) {
            throw validation(field, "id 非法");
        }
    }

    private static String requireText(String raw, String field) {
        String value = trimToNull(raw);
        if (value == null) {
            throw validation(field, "不能为空");
        }
        return value;
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return value.isEmpty() ? null : value;
    }

    private static String normalizeName(String name) {
        String normalized = TextNormalizer.normalize(name);
        if (normalized == null || normalized.isBlank()) {
            throw validation("draft.name", "name 不能为空");
        }
        return normalized.length() > MAX_NAME_NORM ? normalized.substring(0, MAX_NAME_NORM) : normalized;
    }

    private static String displayName(Principal actor) {
        return actor.displayName() == null || actor.displayName().isBlank()
                ? actor.username() : actor.displayName();
    }

    private static <T> T parseDraft(JsonNode node, Class<T> type, String expected) {
        try {
            return JSON.readValue(node.toString(), type);
        } catch (RuntimeException ex) {
            throw validation("draft", "draft 格式不符合 " + expected);
        }
    }

    private static <T> T parseDraftText(String json, Class<T> type, String expected) {
        try {
            return JSON.readValue(json, type);
        } catch (RuntimeException ex) {
            throw validation("draft", "draft 格式不符合 " + expected);
        }
    }

    private static ServiceInput withServiceVersion(ServiceInput input, Integer version) {
        return new ServiceInput(input.name(), input.shortName(), input.urlPrefix(), input.description(),
                input.enabled(), input.tagIds(), input.authParams(), version);
    }

    private static ToolInput withToolVersion(ToolInput input, Integer version) {
        return new ToolInput(input.name(), input.description(), input.httpMethod(), input.serviceId(),
                input.originPath(), input.mcpPath(), input.request(), input.response(), version);
    }

    private static ToolInput withServiceId(ToolInput input, String serviceId) {
        return new ToolInput(input.name(), input.description(), input.httpMethod(), serviceId,
                input.originPath(), input.mcpPath(), input.request(), input.response(), input.version());
    }

    private static JsonNode toNode(Object value) {
        return JSON.readTree(JSON.writeValueAsString(value));
    }
}
