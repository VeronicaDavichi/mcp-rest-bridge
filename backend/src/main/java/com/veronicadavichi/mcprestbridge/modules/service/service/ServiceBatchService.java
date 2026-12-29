package com.veronicadavichi.mcprestbridge.modules.service.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.modules.service.dto.BatchDeleteItem;
import com.veronicadavichi.mcprestbridge.modules.service.dto.BatchFailure;
import com.veronicadavichi.mcprestbridge.modules.service.dto.BatchResult;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceBatchDeleteRequest;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceBatchTagsRequest;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceDetail;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceIdsRequest;
import com.veronicadavichi.mcprestbridge.modules.tag.entity.TagEntity;
import com.veronicadavichi.mcprestbridge.modules.tag.mapper.TagMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ServiceBatchService {

    private static final int MAX_BATCH_SIZE = 200;

    private final ServiceService serviceService;
    private final ServiceValidator validator;
    private final TagMapper tagMapper;
    private final AuditService auditService;
    private final TransactionTemplate transactionTemplate;

    public ServiceBatchService(
            ServiceService serviceService,
            ServiceValidator validator,
            TagMapper tagMapper,
            AuditService auditService,
            PlatformTransactionManager transactionManager) {
        this.serviceService = serviceService;
        this.validator = validator;
        this.tagMapper = tagMapper;
        this.auditService = auditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public BatchResult setEnabled(ServiceIdsRequest request, boolean enabled, Principal actor) {
        List<Long> ids = validateIds(request == null ? null : request.ids());
        BatchResult result = runEach(ids.stream().map(String::valueOf).toList(), id -> {
            serviceService.setStatusWithoutAudit(Long.parseLong(id), enabled, actor);
            return null;
        });
        recordSummaryAudit(
                actor, enabled ? "SERVICE_BATCH_ENABLE" : "SERVICE_BATCH_DISABLE",
                ids.size(), result.successIds().size(), result.failed().size());
        return result;
    }

    public BatchResult delete(ServiceBatchDeleteRequest request, Principal actor) {
        List<BatchDeleteItem> items = validateDeleteItems(request == null ? null : request.items());
        BatchResult result = runEach(
                items.stream().map(item -> String.valueOf(parseId(item.id()))).toList(),
                id -> {
                    BatchDeleteItem item = items.stream()
                            .filter(candidate -> String.valueOf(parseId(candidate.id())).equals(id))
                            .findFirst().orElseThrow();
                    serviceService.deleteWithoutAudit(Long.parseLong(id), item.version(), actor);
                    return null;
                });
        recordSummaryAudit(
                actor, "SERVICE_BATCH_DELETE",
                items.size(), result.successIds().size(), result.failed().size());
        return result;
    }

    public BatchResult tags(ServiceBatchTagsRequest request, Principal actor) {
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        List<ValidationError> errors = new ArrayList<>();
        String mode = request.mode();
        if (!"add".equals(mode) && !"remove".equals(mode)) {
            errors.add(new ValidationError("mode", "mode 必须为 add 或 remove"));
        }
        List<Long> ids = parseBatchIds(request.ids(), "ids", errors);
        List<Long> tagIds = validator.parseIds(request.tagIds(), "tagIds");
        if (!tagIds.isEmpty()) {
            Set<Long> found = new HashSet<>();
            for (TagEntity tag : tagMapper.selectList(new QueryWrapper<TagEntity>().in("id", tagIds))) {
                found.add(tag.getId());
            }
            for (Long tagId : tagIds) {
                if (!found.contains(tagId)) {
                    errors.add(new ValidationError("tagIds", "标签不存在: " + tagId));
                }
            }
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        boolean add = "add".equals(mode);
        BatchResult result = runEach(ids.stream().map(String::valueOf).toList(), id -> {
            if (add) {
                serviceService.addTagsToService(Long.parseLong(id), tagIds, actor);
            } else {
                serviceService.removeTagsFromService(Long.parseLong(id), tagIds, actor);
            }
            return null;
        });
        recordSummaryAudit(
                actor, "SERVICE_BATCH_TAGS",
                ids.size(), result.successIds().size(), result.failed().size());
        return result;
    }

    @FunctionalInterface
    private interface ItemAction {
        Void run(String id);
    }

    private BatchResult runEach(List<String> ids, ItemAction action) {
        List<String> successIds = new ArrayList<>();
        List<BatchFailure> failed = new ArrayList<>();
        for (String id : ids) {
            try {
                action.run(id);
                successIds.add(id);
            } catch (BizException ex) {
                failed.add(new BatchFailure(
                        id, ex.errorCode().code(), ex.getMessage(), currentVersion(ex)));
            }
        }
        return new BatchResult(List.copyOf(successIds), List.copyOf(failed));
    }

    private List<Long> validateIds(List<String> raw) {
        List<ValidationError> errors = new ArrayList<>();
        List<Long> ids = parseBatchIds(raw, "ids", errors);
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        return ids;
    }

    private List<BatchDeleteItem> validateDeleteItems(List<BatchDeleteItem> raw) {
        List<ValidationError> errors = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            errors.add(new ValidationError("items", "items 不能为空"));
        } else {
            Set<Long> seen = new LinkedHashSet<>();
            List<BatchDeleteItem> items = new ArrayList<>();
            for (int i = 0; i < raw.size(); i++) {
                BatchDeleteItem item = raw.get(i);
                String prefix = "items[" + i + "]";
                if (item == null) {
                    errors.add(new ValidationError(prefix, "item 不能为空"));
                    continue;
                }
                Long id = parseId(item.id());
                if (id == null) {
                    errors.add(new ValidationError(prefix + ".id", "ID 非法"));
                }
                if (item.version() == null) {
                    errors.add(new ValidationError(prefix + ".version", "version 不能为空"));
                }
                if (id != null && seen.add(id)) {
                    items.add(item);
                }
            }
            if (items.isEmpty() && errors.isEmpty()) {
                errors.add(new ValidationError("items", "items 不能为空"));
            }
            if (items.size() > MAX_BATCH_SIZE) {
                errors.add(new ValidationError("items", "items 不能超过 200"));
            }
            if (errors.isEmpty()) {
                return items;
            }
        }
        throw validationErrors(errors);
    }

    private List<Long> parseBatchIds(List<String> raw, String field, List<ValidationError> errors) {
        if (raw == null || raw.isEmpty()) {
            errors.add(new ValidationError(field, field + " 不能为空"));
            return List.of();
        }
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (String item : raw) {
            Long id = parseId(item);
            if (id == null) {
                errors.add(new ValidationError(field, "ID 非法"));
            } else {
                ids.add(id);
            }
        }
        if (ids.isEmpty() && errors.isEmpty()) {
            errors.add(new ValidationError(field, field + " 不能为空"));
        }
        if (ids.size() > MAX_BATCH_SIZE) {
            errors.add(new ValidationError(field, field + " 不能超过 200"));
        }
        return new ArrayList<>(ids);
    }

    private static Long parseId(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            long id = Long.parseLong(raw.trim());
            return id > 0 ? id : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Integer currentVersion(BizException ex) {
        if (ex.data() instanceof Map<?, ?> data) {
            Object current = data.get("current");
            if (current instanceof ServiceDetail detail) {
                return detail.version();
            }
            Object currentVersion = data.get("currentVersion");
            if (currentVersion instanceof Number number) {
                return number.intValue();
            }
        }
        return null;
    }

    private void recordSummaryAudit(
            Principal actor, String action, int requested, int successCount, int failedCount) {
        transactionTemplate.executeWithoutResult(status -> auditService.record(
                AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                        .userId(actor.userId())
                        .userName(actor.username())
                        .targetType("SERVICE_BATCH")
                        .requestId(TraceIdFilter.currentOrCreate())
                        .detail(Map.of(
                                "requested", requested,
                                "successCount", successCount,
                                "failedCount", failedCount))
                        .build()));
    }

    private static BizException validationErrors(List<ValidationError> errors) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }
}
