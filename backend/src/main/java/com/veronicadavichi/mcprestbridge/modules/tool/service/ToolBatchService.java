package com.veronicadavichi.mcprestbridge.modules.tool.service;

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
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolBatchDeleteRequest;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolDetail;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ToolBatchService {

    private static final int MAX_BATCH_SIZE = 200;

    private final ToolService toolService;
    private final AuditService auditService;
    private final TransactionTemplate transactionTemplate;

    public ToolBatchService(
            ToolService toolService,
            AuditService auditService,
            PlatformTransactionManager transactionManager) {
        this.toolService = toolService;
        this.auditService = auditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public BatchResult delete(ToolBatchDeleteRequest request, Principal actor) {
        List<BatchDeleteItem> items = validateItems(request == null ? null : request.items());
        List<String> successIds = new ArrayList<>();
        List<BatchFailure> failed = new ArrayList<>();
        for (BatchDeleteItem item : items) {
            String id = String.valueOf(parseId(item.id()));
            try {
                toolService.deleteWithoutAudit(Long.parseLong(id), item.version(), actor);
                successIds.add(id);
            } catch (BizException ex) {
                failed.add(new BatchFailure(id, ex.errorCode().code(), ex.getMessage(), currentVersion(ex)));
            }
        }
        BatchResult result = new BatchResult(List.copyOf(successIds), List.copyOf(failed));
        transactionTemplate.executeWithoutResult(status -> auditService.record(
                AuditEvent.builder(actor.tenantId(), "CONSOLE", "TOOL_BATCH_DELETE")
                        .userId(actor.userId())
                        .userName(actor.username())
                        .targetType("TOOL_BATCH")
                        .requestId(TraceIdFilter.currentOrCreate())
                        .detail(Map.of(
                                "requested", items.size(),
                                "successCount", successIds.size(),
                                "failedCount", failed.size()))
                        .build()));
        return result;
    }

    private List<BatchDeleteItem> validateItems(List<BatchDeleteItem> raw) {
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
        throw new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }

    private static Long parseId(String raw) {
        try {
            long id = Long.parseLong(raw.trim());
            return id > 0 ? id : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Integer currentVersion(BizException ex) {
        if (ex.data() instanceof Map<?, ?> data) {
            Object current = data.get("current");
            if (current instanceof ToolDetail detail) {
                return detail.version();
            }
            Object currentVersion = data.get("currentVersion");
            if (currentVersion instanceof Number number) {
                return number.intValue();
            }
        }
        return null;
    }
}
