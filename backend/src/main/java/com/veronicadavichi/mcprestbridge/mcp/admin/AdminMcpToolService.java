package com.veronicadavichi.mcprestbridge.mcp.admin;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.artifacts.security.SsrfException;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.common.SensitiveValues;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.BatchFailure;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.BatchResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.DeleteResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ServiceItem;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ServicePage;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ToolDeleteResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ToolItem;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ToolPage;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ToolRef;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ToolTestResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ToolUpsertResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.UpsertResult;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpToolCatalogService;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpToolEntry;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpToolRuntimeService;
import com.veronicadavichi.mcprestbridge.mcp.runtime.ToolCallException;
import com.veronicadavichi.mcprestbridge.mcp.runtime.UpstreamUnavailableException;
import com.veronicadavichi.mcprestbridge.modules.service.dto.AuthParamInput;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceDetail;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceInput;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceListItem;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceAuthParamMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceService;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolDetail;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolListItem;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.mapper.ToolMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The ten admin-MCP tools (AD5~AD14). Domain validation is delegated to the
 * 004/005 services and 007 runtime; this class only adds the agent-side hard
 * rules (drafts only, no credentials, delete drafts only, SSRF, versions).
 */
@Service
public class AdminMcpToolService {

    private static final Logger log = LoggerFactory.getLogger(AdminMcpToolService.class);
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final int MAX_BATCH = 50;

    private final ServiceService serviceService;
    private final ToolService toolService;
    private final ServiceMapper serviceMapper;
    private final ToolMapper toolMapper;
    private final ServiceAuthParamMapper authParamMapper;
    private final McpToolRuntimeService runtimeService;
    private final AdminMcpUrlGuard urlGuard;
    private final AuditBatchWriter auditBatchWriter;
    private final PlatformTransactionManager transactionManager;

    public AdminMcpToolService(
            ServiceService serviceService,
            ToolService toolService,
            ServiceMapper serviceMapper,
            ToolMapper toolMapper,
            ServiceAuthParamMapper authParamMapper,
            McpToolRuntimeService runtimeService,
            AdminMcpUrlGuard urlGuard,
            AuditBatchWriter auditBatchWriter,
            PlatformTransactionManager transactionManager) {
        this.serviceService = serviceService;
        this.toolService = toolService;
        this.serviceMapper = serviceMapper;
        this.toolMapper = toolMapper;
        this.authParamMapper = authParamMapper;
        this.runtimeService = runtimeService;
        this.urlGuard = urlGuard;
        this.auditBatchWriter = auditBatchWriter;
        this.transactionManager = transactionManager;
    }

    public Object dispatch(String tool, JsonNode arguments, Principal actor) {
        return switch (tool) {
            case AdminMcpTools.SERVICE_LIST -> serviceList(arguments);
            case AdminMcpTools.SERVICE_GET -> serviceGet(arguments);
            case AdminMcpTools.SERVICE_UPSERT -> serviceUpsert(arguments, actor);
            case AdminMcpTools.SERVICE_DELETE -> serviceDelete(arguments, actor);
            case AdminMcpTools.TOOL_LIST -> toolList(arguments);
            case AdminMcpTools.TOOL_UPSERT -> toolUpsert(arguments, actor);
            case AdminMcpTools.TOOL_BATCH_UPSERT -> toolBatchUpsert(arguments, actor);
            case AdminMcpTools.TOOL_DELETE -> toolDelete(arguments, actor);
            case AdminMcpTools.TOOL_TEST -> toolTest(arguments, actor);
            case AdminMcpTools.SCHEMA_DESCRIBE -> schemaDescribe(arguments);
            default -> throw new IllegalArgumentException("unknown admin tool");
        };
    }

    // ---- service tools (AD7~AD10) --------------------------------------------

    private ServicePage serviceList(JsonNode arguments) {
        ObjectNode args = argsObject(arguments);
        rejectUnknown(args, Set.of("keyword", "page", "pageSize"));
        String keyword = optString(args, "keyword", 200);
        PageParams params = pageParams(args);
        PageResult<ServiceListItem> page = serviceService.list(keyword, null, null, params);
        List<ServiceItem> services = new ArrayList<>();
        for (ServiceListItem item : page.list()) {
            services.add(new ServiceItem(item.id(), item.name(), item.shortName(), item.urlPrefix(),
                    item.description(), item.enabled(), serviceService.countActiveTools(item.id()),
                    item.version()));
        }
        return new ServicePage(services, page.total(), page.page(), page.pageSize());
    }

    private AdminMcpViews.ServiceDetail serviceGet(JsonNode arguments) {
        ObjectNode args = argsObject(arguments);
        rejectUnknown(args, Set.of("serviceId"));
        long id = reqId(args, "serviceId");
        ServiceDetail detail = serviceService.get(id);
        List<ToolEntity> tools = toolMapper.selectList(new QueryWrapper<ToolEntity>()
                .eq("service_id", id).orderByAsc("name_norm", "id"));
        List<ToolRef> refs = new ArrayList<>();
        for (ToolEntity tool : tools) {
            refs.add(new ToolRef(tool.getId(), tool.getName(), tool.getHttpMethod(),
                    Boolean.TRUE.equals(tool.getEnabled()), tool.getOriginPath(), tool.getMcpPath(),
                    tool.getVersion()));
        }
        ServiceItem service = new ServiceItem(detail.id(), detail.name(), detail.shortName(),
                detail.urlPrefix(), detail.description(), detail.enabled(), tools.size(), detail.version());
        return new AdminMcpViews.ServiceDetail(service, refs);
    }

    @Transactional
    public UpsertResult serviceUpsert(JsonNode arguments, Principal actor) {
        ObjectNode args = argsObject(arguments);
        if (args.has("authParams")) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "authParams 不可由 agent 读写");
        }
        if (args.has("enabled")) {
            throw invalid("enabled", "enabled 不可由 agent 修改");
        }
        rejectUnknown(args, Set.of("name", "shortName", "urlPrefix", "description", "tagIds",
                "expectedVersion", "version"));
        String name = reqString(args, "name", 100);
        String shortName = reqString(args, "shortName", 100);
        String urlPrefix = reqString(args, "urlPrefix", 500);
        String description = optString(args, "description", 500);
        List<String> tagIds = optTagIds(args);
        Integer expected = expectedVersion(args);
        validateOutboundUrl(urlPrefix);
        String nameNorm = TextNormalizer.normalize(name);
        ServiceEntity existing = serviceMapper.selectOne(
                new QueryWrapper<ServiceEntity>().eq("name_norm", nameNorm));
        if (existing == null) {
            if (expected != null) {
                throw conflict(null);
            }
            ServiceInput input = new ServiceInput(name, shortName, urlPrefix, description, false,
                    tagIds, List.of(), null);
            ServiceDetail created = serviceService.create(input, actor);
            return new UpsertResult(created.id(), created.name(), created.enabled(), created.version(), true);
        }
        if (expected != null && !expected.equals(existing.getVersion())) {
            throw conflict(serviceItem(existing));
        }
        ServiceInput input = new ServiceInput(name, shortName, urlPrefix, description,
                Boolean.TRUE.equals(existing.getEnabled()), tagIds, preservedAuth(existing.getId()),
                existing.getVersion());
        ServiceDetail updated = serviceService.update(existing.getId(), input, actor);
        return new UpsertResult(updated.id(), updated.name(), updated.enabled(), updated.version(), false);
    }

    @Transactional
    public DeleteResult serviceDelete(JsonNode arguments, Principal actor) {
        ObjectNode args = argsObject(arguments);
        rejectUnknown(args, Set.of("serviceId", "expectedVersion"));
        long id = reqId(args, "serviceId");
        Integer expected = optInt(args, "expectedVersion", 0, Integer.MAX_VALUE);
        ServiceEntity current = serviceMapper.selectById(id);
        if (current == null) {
            return new DeleteResult(false, id);
        }
        if (expected != null && !expected.equals(current.getVersion())) {
            throw conflict(serviceItem(current));
        }
        Long enabledTools = toolMapper.selectCount(new QueryWrapper<ToolEntity>()
                .eq("service_id", id).eq("enabled", true));
        if (enabledTools != null && enabledTools > 0) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "请先在控制台下架该服务下的工具");
        }
        serviceService.delete(id, current.getVersion(), actor);
        return new DeleteResult(true, id);
    }

    // ---- tool tools (AD11~AD14) ----------------------------------------------

    private ToolPage toolList(JsonNode arguments) {
        ObjectNode args = argsObject(arguments);
        rejectUnknown(args, Set.of("serviceId", "page", "pageSize"));
        Long serviceId = optId(args, "serviceId");
        PageParams params = pageParams(args);
        PageResult<ToolListItem> page = toolService.list(null, null,
                serviceId == null ? null : String.valueOf(serviceId), null, null, params);
        List<ToolItem> tools = new ArrayList<>();
        for (ToolListItem item : page.list()) {
            tools.add(new ToolItem(item.id(), item.name(), item.description(), item.httpMethod(),
                    item.serviceId(), item.originPath(), item.mcpPath(), item.enabled(), item.version()));
        }
        return new ToolPage(tools, page.total(), page.page(), page.pageSize());
    }

    @Transactional
    public ToolUpsertResult toolUpsert(JsonNode arguments, Principal actor) {
        return doToolUpsert(argsObject(arguments), actor);
    }

    public BatchResult toolBatchUpsert(JsonNode arguments, Principal actor) {
        ObjectNode args = argsObject(arguments);
        rejectUnknown(args, Set.of("serviceId", "tools"));
        long serviceId = reqId(args, "serviceId");
        JsonNode tools = args.get("tools");
        if (tools == null || !tools.isArray()) {
            throw invalid("tools", "tools 必填且必须为数组");
        }
        if (tools.size() > MAX_BATCH) {
            throw invalid("tools", "tools 最多 50 条");
        }
        int created = 0;
        int updated = 0;
        List<BatchFailure> failed = new ArrayList<>();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        for (int i = 0; i < tools.size(); i++) {
            JsonNode item = tools.get(i);
            String name = item != null && item.isObject() && item.get("name") != null
                    && item.get("name").isString() ? item.get("name").asString() : null;
            if (item == null || !item.isObject()) {
                failed.add(new BatchFailure(i, name, ErrorCode.VALIDATION_ERROR.code(),
                        "工具定义必须为对象"));
                continue;
            }
            ObjectNode itemNode = ((ObjectNode) item).deepCopy();
            JsonNode sidNode = itemNode.get("serviceId");
            if (sidNode != null && !sidNode.isNull()) {
                long sid;
                try {
                    sid = parseIdNode(sidNode, "serviceId");
                } catch (BizException ex) {
                    failed.add(new BatchFailure(i, name, ex.errorCode().code(), ex.getMessage()));
                    continue;
                }
                if (sid != serviceId) {
                    failed.add(new BatchFailure(i, name, ErrorCode.VALIDATION_ERROR.code(),
                            "tools[" + i + "].serviceId 必须与顶层 serviceId 一致"));
                    continue;
                }
            }
            itemNode.put("serviceId", String.valueOf(serviceId));
            try {
                Object result = tx.execute(status -> doToolUpsert(itemNode, actor));
                if (result instanceof ToolUpsertResult upsert && upsert.created()) {
                    created++;
                } else {
                    updated++;
                }
            } catch (BizException ex) {
                failed.add(new BatchFailure(i, name, ex.errorCode().code(), ex.getMessage()));
            } catch (RuntimeException ex) {
                log.warn("Admin tool.batchUpsert item failed (index={}): {}", i,
                        ex.getClass().getSimpleName());
                failed.add(new BatchFailure(i, name, ErrorCode.INTERNAL_ERROR.code(), "工具保存失败"));
            }
        }
        return new BatchResult(created, updated, failed);
    }

    private ToolUpsertResult doToolUpsert(ObjectNode args, Principal actor) {
        if (args.has("enabled")) {
            throw invalid("enabled", "enabled 不可由 agent 修改");
        }
        rejectUnknown(args, Set.of("name", "description", "httpMethod", "serviceId", "originPath",
                "mcpPath", "request", "response", "expectedVersion", "version"));
        Integer expected = expectedVersion(args);
        long serviceId = reqId(args, "serviceId");
        checkNoFixedValues(args.get("request"));
        ObjectNode toolNode = args.deepCopy();
        toolNode.remove("expectedVersion");
        toolNode.remove("version");
        toolNode.put("serviceId", String.valueOf(serviceId));
        ToolInput parsed;
        try {
            parsed = JSON.readValue(JSON.writeValueAsString(toolNode), ToolInput.class);
        } catch (RuntimeException ex) {
            throw invalid("body", "工具定义格式非法");
        }
        String name = parsed.name();
        if (name == null || name.isBlank()) {
            throw invalid("name", "工具名不能为空");
        }
        String nameNorm = TextNormalizer.normalize(name);
        ToolEntity existing = toolMapper.selectOne(
                new QueryWrapper<ToolEntity>().eq("name_norm", nameNorm));
        if (existing != null) {
            if (existing.getServiceId() == null || existing.getServiceId() != serviceId) {
                ServiceEntity other = existing.getServiceId() == null
                        ? null : serviceMapper.selectById(existing.getServiceId());
                String otherName = other == null ? "其他服务" : other.getName();
                throw new BizException(ErrorCode.DUPLICATE,
                        "工具名 " + name + " 已被服务 " + otherName + " 占用");
            }
            if (expected != null && !expected.equals(existing.getVersion())) {
                throw conflict(toolItem(existing));
            }
            int version = expected != null ? expected : existing.getVersion();
            ToolInput input = new ToolInput(parsed.name(), parsed.description(), parsed.httpMethod(),
                    parsed.serviceId(), parsed.originPath(), parsed.mcpPath(), parsed.request(),
                    parsed.response(), version);
            ToolDetail updated = toolService.update(existing.getId(), input, actor);
            return new ToolUpsertResult(updated.id(), updated.name(), updated.serviceId(),
                    updated.enabled(), updated.version(), false);
        }
        if (expected != null) {
            throw conflict(null);
        }
        ToolInput input = new ToolInput(parsed.name(), parsed.description(), parsed.httpMethod(),
                parsed.serviceId(), parsed.originPath(), parsed.mcpPath(), parsed.request(),
                parsed.response(), null);
        ToolDetail created = toolService.createDraft(input, actor);
        return new ToolUpsertResult(created.id(), created.name(), created.serviceId(),
                created.enabled(), created.version(), true);
    }

    @Transactional
    public ToolDeleteResult toolDelete(JsonNode arguments, Principal actor) {
        ObjectNode args = argsObject(arguments);
        rejectUnknown(args, Set.of("toolId", "expectedVersion"));
        long id = reqId(args, "toolId");
        Integer expected = optInt(args, "expectedVersion", 0, Integer.MAX_VALUE);
        ToolEntity current = toolMapper.selectById(id);
        if (current == null) {
            return new ToolDeleteResult(false, id);
        }
        if (Boolean.TRUE.equals(current.getEnabled())) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "请先在控制台下架该工具");
        }
        if (expected != null && !expected.equals(current.getVersion())) {
            throw conflict(toolItem(current));
        }
        toolService.delete(id, current.getVersion(), actor);
        return new ToolDeleteResult(true, id);
    }

    private ToolTestResult toolTest(JsonNode arguments, Principal actor) {
        ObjectNode args = argsObject(arguments);
        rejectUnknown(args, Set.of("toolId", "arguments"));
        long id = reqId(args, "toolId");
        JsonNode toolArguments = args.get("arguments");
        if (toolArguments != null && !toolArguments.isNull() && !toolArguments.isObject()) {
            throw invalid("arguments", "arguments 必须为对象");
        }
        ToolEntity tool = toolMapper.selectById(id);
        if (tool == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "工具不存在");
        }
        ServiceEntity service = tool.getServiceId() == null ? null : serviceMapper.selectById(tool.getServiceId());
        if (service == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "服务不存在");
        }
        List<ServiceAuthParamEntity> authParams = authParamMapper.selectList(
                new QueryWrapper<ServiceAuthParamEntity>().eq("service_id", service.getId())
                        .orderByAsc("seq", "id"));
        LinkedHashMap<String, Object> definition = new LinkedHashMap<>();
        definition.put("name", tool.getName());
        if (tool.getDescription() != null && !tool.getDescription().isBlank()) {
            definition.put("description", tool.getDescription());
        }
        definition.put("inputSchema", McpToolCatalogService.buildInputSchema(tool, authParams));
        McpToolEntry entry = new McpToolEntry(tool, service, List.copyOf(authParams), definition);
        long start = System.nanoTime();
        try {
            McpToolRuntimeService.TestCallResult result = runtimeService.testCall(
                    actor, entry, toolArguments == null || toolArguments.isNull() ? null : toolArguments,
                    urlGuard.guard());
            auditToolTest(actor, tool, service, "SUCCESS", null, null,
                    result.statusCode(), result.durationMs(), start);
            return new ToolTestResult(result.statusCode(), result.durationMs(), result.bodyPreview());
        } catch (SsrfException ex) {
            auditToolTest(actor, tool, service, "FAIL", ErrorCode.VALIDATION_ERROR.code(), ex.getMessage(),
                    null, elapsedMillis(start), start);
            throw new BizException(ErrorCode.VALIDATION_ERROR, ex.getMessage(),
                    Map.of("reason", ex.reason()));
        } catch (UpstreamUnavailableException ex) {
            auditToolTest(actor, tool, service, "FAIL", ErrorCode.UPSTREAM_UNAVAILABLE.code(),
                    ex.getMessage(), null, elapsedMillis(start), start);
            throw new BizException(ErrorCode.UPSTREAM_UNAVAILABLE, ex.getMessage());
        } catch (ToolCallException ex) {
            auditToolTest(actor, tool, service, "FAIL", ErrorCode.VALIDATION_ERROR.code(),
                    ex.getMessage(), null, elapsedMillis(start), start);
            throw new BizException(ErrorCode.VALIDATION_ERROR, ex.getMessage());
        } catch (RuntimeException ex) {
            log.error("Admin tool.test failed unexpectedly (toolId={}): {}", id,
                    LogSanitizer.sanitize(ex.getClass().getSimpleName()));
            auditToolTest(actor, tool, service, "FAIL", ErrorCode.INTERNAL_ERROR.code(),
                    "工具测试失败", null, elapsedMillis(start), start);
            throw new BizException(ErrorCode.INTERNAL_ERROR, "工具测试失败：内部错误");
        }
    }

    private void auditToolTest(
            Principal actor, ToolEntity tool, ServiceEntity service, String result, Integer errorCode,
            String errorMessage, Integer httpStatus, long durationMs, long startNanos) {
        try {
            LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
            if (httpStatus != null) {
                detail.put("httpStatus", httpStatus);
            }
            detail.put("durationMs", durationMs);
            AuditEvent.Builder builder = AuditEvent.builder(actor.tenantId(), "MCP", "ADMIN_TOOL_TEST")
                    .userId(actor.userId() == 0L ? null : actor.userId())
                    .userName(actor.username())
                    .tokenId(actor.tokenId())
                    .targetType("TOOL")
                    .targetId(tool.getId())
                    .targetName(tool.getName())
                    .serviceId(service.getId())
                    .toolId(tool.getId())
                    .method("tool.test")
                    .result(result)
                    .durationMs((int) Math.min(Integer.MAX_VALUE, durationMs))
                    .requestId(TraceIdFilter.currentOrCreate())
                    .detail(detail);
            if (errorCode != null) {
                builder.errorCode(String.valueOf(errorCode));
            }
            if (errorMessage != null) {
                builder.errorMessage(errorMessage.length() > 500
                        ? errorMessage.substring(0, 500) : errorMessage);
            }
            auditBatchWriter.submit(builder.build());
        } catch (RuntimeException ex) {
            log.warn("Failed to enqueue ADMIN_TOOL_TEST audit: {}", ex.getClass().getSimpleName());
        }
    }

    private Map<String, Object> schemaDescribe(JsonNode arguments) {
        ObjectNode args = argsObject(arguments);
        rejectUnknown(args, Set.of());
        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
        data.put("tools", AdminMcpTools.definitions());
        data.put("notes", AdminMcpTools.notes());
        return data;
    }

    // ---- lookups / hard rules -------------------------------------------------

    private ServiceItem serviceItem(ServiceEntity entity) {
        return new ServiceItem(entity.getId(), entity.getName(), entity.getShortName(),
                entity.getUrlPrefix(), entity.getDescription(), Boolean.TRUE.equals(entity.getEnabled()),
                serviceService.countActiveTools(entity.getId()), entity.getVersion());
    }

    private ToolItem toolItem(ToolEntity entity) {
        return new ToolItem(entity.getId(), entity.getName(), entity.getDescription(),
                entity.getHttpMethod(), entity.getServiceId(), entity.getOriginPath(),
                entity.getMcpPath(), Boolean.TRUE.equals(entity.getEnabled()), entity.getVersion());
    }

    private List<AuthParamInput> preservedAuth(long serviceId) {
        List<AuthParamInput> rows = new ArrayList<>();
        for (ServiceAuthParamEntity entity : authParamMapper.selectList(
                new QueryWrapper<ServiceAuthParamEntity>().eq("service_id", serviceId)
                        .orderByAsc("seq", "id"))) {
            rows.add(new AuthParamInput(
                    String.valueOf(entity.getId()), entity.getLocation(), entity.getOriginName(),
                    entity.getMcpName(), entity.getDescription(),
                    entity.getValue() == null ? null : SensitiveValues.MASK,
                    entity.getIsSensitive(), entity.getRelation()));
        }
        return rows;
    }

    private void validateOutboundUrl(String urlPrefix) {
        try {
            urlGuard.guard().validate(urlPrefix);
        } catch (SsrfException ex) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, ex.getMessage(),
                    Map.of("reason", ex.reason()));
        }
    }

    private static void checkNoFixedValues(JsonNode request) {
        if (request == null || !request.isObject()) {
            return;
        }
        for (String section : List.of("headers", "cookies", "queryParams")) {
            checkNoFixedValuesInArray(request.get(section));
        }
        JsonNode body = request.get("requestBody");
        if (body != null && body.isObject()) {
            checkNoFixedValuesInArray(body.get("params"));
        }
    }

    private static void checkNoFixedValuesInArray(JsonNode array) {
        if (array == null || !array.isArray()) {
            return;
        }
        for (JsonNode param : array) {
            if (param == null || !param.isObject()) {
                continue;
            }
            JsonNode value = param.get("value");
            if (value != null && !value.isNull()
                    && !(value.isString() && value.asString().isBlank())) {
                throw new BizException(ErrorCode.STATE_NOT_ALLOWED,
                        "工具参数固定值不可由 agent 设置");
            }
        }
    }

    // ---- argument helpers -----------------------------------------------------

    private static ObjectNode argsObject(JsonNode arguments) {
        if (arguments == null || arguments.isNull()) {
            return NODES.objectNode();
        }
        if (!arguments.isObject()) {
            throw invalid("body", "arguments 必须为对象");
        }
        return (ObjectNode) arguments;
    }

    private static void rejectUnknown(ObjectNode args, Set<String> allowed) {
        for (Map.Entry<String, JsonNode> field : args.properties()) {
            if (!allowed.contains(field.getKey())) {
                throw invalid(field.getKey(), "未知参数: " + field.getKey());
            }
        }
    }

    private static String reqString(ObjectNode args, String field, int max) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull() || !node.isString() || node.asString().isBlank()) {
            throw invalid(field, field + " 必填且必须为非空字符串");
        }
        String value = node.asString().trim();
        if (max > 0 && value.length() > max) {
            throw invalid(field, field + " 不能超过 " + max + " 个字符");
        }
        return value;
    }

    private static String optString(ObjectNode args, String field, int max) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw invalid(field, field + " 必须为字符串");
        }
        String value = node.asString().trim();
        if (value.isEmpty()) {
            return null;
        }
        if (max > 0 && value.length() > max) {
            throw invalid(field, field + " 不能超过 " + max + " 个字符");
        }
        return value;
    }

    private static long reqId(ObjectNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            throw invalid(field, field + " 必填");
        }
        return parseIdNode(node, field);
    }

    private static Long optId(ObjectNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        return parseIdNode(node, field);
    }

    private static long parseIdNode(JsonNode node, String field) {
        long value;
        if (node.isIntegralNumber()) {
            value = node.asLong();
        } else if (node.isString()) {
            try {
                value = Long.parseLong(node.asString().trim());
            } catch (NumberFormatException ex) {
                throw invalid(field, field + " 必须为正整数");
            }
        } else {
            throw invalid(field, field + " 必须为正整数");
        }
        if (value <= 0) {
            throw invalid(field, field + " 必须为正整数");
        }
        return value;
    }

    private static Integer optInt(ObjectNode args, String field, int min, int max) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        long value;
        if (node.isIntegralNumber()) {
            value = node.asLong();
        } else if (node.isString()) {
            try {
                value = Long.parseLong(node.asString().trim());
            } catch (NumberFormatException ex) {
                throw invalid(field, field + " 必须为整数");
            }
        } else {
            throw invalid(field, field + " 必须为整数");
        }
        if (value < min || value > max) {
            throw invalid(field, field + " 超出允许范围");
        }
        return (int) value;
    }

    private static Integer expectedVersion(ObjectNode args) {
        Integer expected = optInt(args, "expectedVersion", 0, Integer.MAX_VALUE);
        Integer alias = optInt(args, "version", 0, Integer.MAX_VALUE);
        if (expected != null && alias != null && !expected.equals(alias)) {
            throw invalid("expectedVersion", "expectedVersion 与 version 不一致");
        }
        return expected != null ? expected : alias;
    }

    private static List<String> optTagIds(ObjectNode args) {
        JsonNode node = args.get("tagIds");
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw invalid("tagIds", "tagIds 必须为数组");
        }
        List<String> ids = new ArrayList<>();
        for (JsonNode item : node) {
            if (item.isIntegralNumber()) {
                ids.add(String.valueOf(item.asLong()));
            } else if (item.isString() && !item.asString().isBlank()) {
                ids.add(item.asString().trim());
            } else {
                throw invalid("tagIds", "tagIds 元素必须为 ID");
            }
        }
        return ids;
    }

    private static PageParams pageParams(ObjectNode args) {
        Integer page = optInt(args, "page", 0, Integer.MAX_VALUE);
        Integer pageSize = optInt(args, "pageSize", 0, Integer.MAX_VALUE);
        int resolvedPage = page == null ? 1 : page;
        int resolvedSize = pageSize == null ? 20 : pageSize;
        if (resolvedPage < 1) {
            throw invalid("page", "page 必须大于等于 1");
        }
        if (resolvedSize < 1 || resolvedSize > 100) {
            throw invalid("pageSize", "pageSize 必须为 1..100");
        }
        return new PageParams(resolvedPage, resolvedSize);
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.VALIDATION_ERROR, message,
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }

    private static BizException conflict(Object current) {
        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
        data.put("current", current);
        return new BizException(ErrorCode.CONFLICT, "版本不匹配，请重新获取当前对象", data);
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
