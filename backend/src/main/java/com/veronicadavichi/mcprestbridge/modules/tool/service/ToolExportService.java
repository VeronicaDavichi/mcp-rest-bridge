package com.veronicadavichi.mcprestbridge.modules.tool.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ParamView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.RequestBodyView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ResponseSpecView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolBatchExportRequest;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolExportFilters;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolResponseInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolResponseView;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.mapper.ToolMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ToolExportService {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final DateTimeFormatter FILE_TS =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);
    private static final Set<String> METHODS =
            Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");
    private static final Set<String> RESPONSE_TYPES = Set.of("json", "xml", "html", "plainText", "blob");

    private final ToolMapper toolMapper;
    private final ServiceMapper serviceMapper;
    private final Clock clock;

    public ToolExportService(ToolMapper toolMapper, ServiceMapper serviceMapper, Clock clock) {
        this.toolMapper = toolMapper;
        this.serviceMapper = serviceMapper;
        this.clock = clock;
    }

    public record ExportFile(String filename, byte[] content) {
    }

    public ExportFile export(ToolBatchExportRequest request) {
        String format = request == null || request.format() == null ? "json" : request.format().trim();
        if (!"json".equals(format)) {
            throw validationError("format", "format 仅支持 json");
        }
        List<ToolEntity> tools = selectTools(request);
        if (tools.isEmpty()) {
            throw validationError("request", "没有可导出的工具");
        }
        Map<Long, String> names = new HashMap<>();
        Set<Long> serviceIds = new LinkedHashSet<>();
        for (ToolEntity tool : tools) {
            serviceIds.add(tool.getServiceId());
        }
        for (ServiceEntity service : serviceMapper.selectBatchIds(serviceIds)) {
            names.put(service.getId(), service.getName());
        }
        Map<String, Object> document = openApi(tools, names);
        byte[] content = JSON.writeValueAsString(document).getBytes(StandardCharsets.UTF_8);
        return new ExportFile("mcp-tools-" + FILE_TS.format(clock.instant()) + ".json", content);
    }

    private List<ToolEntity> selectTools(ToolBatchExportRequest request) {
        if (request != null && request.ids() != null && !request.ids().isEmpty()) {
            if (request.ids().size() > 500) {
                throw validationError("ids", "ids 不能超过 500 个");
            }
            List<Long> ids = new ArrayList<>();
            for (String raw : request.ids()) {
                Long id = parseId(raw);
                if (id == null) {
                    throw validationError("ids", "ID 非法");
                }
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            }
            Map<Long, ToolEntity> byId = new HashMap<>();
            for (ToolEntity tool : toolMapper.selectBatchIds(ids)) {
                byId.put(tool.getId(), tool);
            }
            List<ToolEntity> ordered = new ArrayList<>();
            for (Long id : ids) {
                ToolEntity tool = byId.get(id);
                if (tool != null) {
                    ordered.add(tool);
                }
            }
            return ordered;
        }
        List<ValidationError> errors = new ArrayList<>();
        QueryWrapper<ToolEntity> query = new QueryWrapper<>();
        ToolExportFilters filters = request == null ? null : request.filters();
        if (filters != null) {
            if (filters.keyword() != null && !filters.keyword().isBlank()) {
                String escaped = TextNormalizer.escapeLike(TextNormalizer.normalize(filters.keyword()));
                query.and(wrapper -> wrapper.like("name_norm", escaped)
                        .or()
                        .apply("LOWER(description) LIKE {0}", "%" + escaped + "%"));
            }
            if (filters.httpMethod() != null && !filters.httpMethod().isBlank()) {
                String method = filters.httpMethod().trim();
                if (!METHODS.contains(method)) {
                    errors.add(new ValidationError("filters.httpMethod", "httpMethod 非法"));
                } else {
                    query.eq("http_method", method);
                }
            }
            if (filters.serviceId() != null && !filters.serviceId().isBlank()) {
                Long serviceId = parseId(filters.serviceId());
                if (serviceId == null) {
                    errors.add(new ValidationError("filters.serviceId", "serviceId 非法"));
                } else {
                    query.eq("service_id", serviceId);
                }
            }
            if (filters.path() != null && !filters.path().isBlank()) {
                query.like("origin_path", TextNormalizer.escapeLike(filters.path().trim()));
            }
            if (filters.enabled() != null) {
                query.eq("enabled", filters.enabled());
            }
        }
        if (!errors.isEmpty()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    ValidationErrors.data(errors));
        }
        query.orderByAsc("id");
        return toolMapper.selectList(query);
    }

    private Map<String, Object> openApi(List<ToolEntity> tools, Map<Long, String> names) {
        Map<String, Object> paths = new LinkedHashMap<>();
        Set<String> usedOperations = new LinkedHashSet<>();
        for (ToolEntity tool : tools) {
            ToolRequestInput request = ToolViews.parseRequest(tool.getRequestJson());
            ToolResponseInput response = ToolViews.parseResponse(tool.getResponseJson());
            ToolRequestView requestView = ToolViews.requestView(request, ToolViews.MaskMode.EXPORT);
            ToolResponseView responseView = ToolViews.responseView(response);
            String method = tool.getHttpMethod().toLowerCase(java.util.Locale.ROOT);
            String path = tool.getMcpPath();
            String operationKey = path + "\n" + method;
            if (usedOperations.contains(operationKey)) {
                path = syntheticPath(tool.getMcpPath(), tool.getName());
                operationKey = path + "\n" + method;
            }
            usedOperations.add(operationKey);
            String displayPath = path;
            @SuppressWarnings("unchecked")
            Map<String, Object> pathItem = (Map<String, Object>) paths.computeIfAbsent(
                    displayPath, key -> new LinkedHashMap<String, Object>());
            Map<String, Object> operation = new LinkedHashMap<>();
            operation.put("operationId", tool.getName());
            operation.put("summary", tool.getName());
            if (tool.getDescription() != null) {
                operation.put("description", tool.getDescription());
            }
            List<Object> parameters = openApiParameters(requestView);
            if (!parameters.isEmpty()) {
                operation.put("parameters", parameters);
            }
            Map<String, Object> requestBody = openApiRequestBody(requestView);
            if (requestBody != null) {
                operation.put("requestBody", requestBody);
            }
            operation.put("responses", openApiResponses(responseView));
            operation.put("x-mcp-kind", "tool");
            operation.put("x-mcp-tool", toolDefinition(
                    tool, names.get(tool.getServiceId()), requestView, responseView));
            pathItem.put(method, operation);
        }
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("openapi", "3.1.0");
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("title", "mcp-rest-bridge exported tools");
        info.put("version", "1.0.0");
        document.put("info", info);
        document.put("paths", paths);
        return document;
    }

    private static String syntheticPath(String mcpPath, String name) {
        String base = mcpPath;
        while (base.length() > 1 && base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/__mcp_tool__/" + name;
    }

    private static List<Object> openApiParameters(ToolRequestView request) {
        List<Object> parameters = new ArrayList<>();
        addParameters(parameters, request.pathParams(), "path", true);
        addParameters(parameters, request.headers(), "header", false);
        addParameters(parameters, request.cookies(), "cookie", false);
        addParameters(parameters, request.queryParams(), "query", false);
        return parameters;
    }

    private static void addParameters(
            List<Object> target, List<ParamView> params, String in, boolean forceRequired) {
        if (params == null) {
            return;
        }
        for (ParamView param : params) {
            Map<String, Object> object = new LinkedHashMap<>();
            object.put("name", param.originName());
            object.put("in", in);
            object.put("required", forceRequired || param.required());
            object.put("schema", schema(param.type()));
            if (param.description() != null) {
                object.put("description", param.description());
            }
            target.add(object);
        }
    }

    private static Map<String, Object> openApiRequestBody(ToolRequestView request) {
        RequestBodyView body = request.requestBody();
        if (body == null || "none".equals(body.type())) {
            return null;
        }
        String mediaType = "json".equals(body.type()) ? "application/json" : "multipart/form-data";
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        if (body.params() != null) {
            for (ParamView param : body.params()) {
                properties.put(param.originName(), schema(param.type()));
                if (param.required()) {
                    required.add(param.originName());
                }
            }
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        Map<String, Object> media = new LinkedHashMap<>();
        media.put("schema", schema);
        Map<String, Object> content = new LinkedHashMap<>();
        content.put(mediaType, media);
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("required", true);
        requestBody.put("content", content);
        return requestBody;
    }

    private static Map<String, Object> openApiResponses(ToolResponseView response) {
        Map<String, Object> responses = new LinkedHashMap<>();
        if (response != null && response.success() != null) {
            responses.put("200", responseObject(response.success(), "Success"));
        }
        if (response != null && response.failure() != null) {
            responses.put("default", responseObject(response.failure(), "Failure"));
        }
        if (responses.isEmpty()) {
            responses.put("200", responseObject(new ResponseSpecView("json", null, null), "Success"));
        }
        return responses;
    }

    private static Map<String, Object> responseObject(ResponseSpecView spec, String description) {
        String type = RESPONSE_TYPES.contains(spec.type()) ? spec.type() : "json";
        String mediaType = switch (type) {
            case "xml" -> "application/xml";
            case "html" -> "text/html";
            case "plainText" -> "text/plain";
            case "blob" -> "application/octet-stream";
            default -> "application/json";
        };
        Map<String, Object> schema;
        if ("blob".equals(type)) {
            schema = new LinkedHashMap<>();
            schema.put("type", "string");
            schema.put("format", "binary");
        } else if ("json".equals(type)) {
            schema = new LinkedHashMap<>();
            schema.put("type", "object");
        } else {
            schema = new LinkedHashMap<>();
            schema.put("type", "string");
        }
        Map<String, Object> media = new LinkedHashMap<>();
        media.put("schema", schema);
        if (spec.example() != null && !"blob".equals(type)) {
            if ("json".equals(type)) {
                try {
                    media.put("example", JSON.readTree(spec.example()));
                } catch (RuntimeException ignored) {
                    // Stored JSON examples are validated on save; ignore a malformed legacy row.
                }
            } else {
                media.put("example", spec.example());
            }
        }
        Map<String, Object> content = new LinkedHashMap<>();
        content.put(mediaType, media);
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("description", description);
        object.put("content", content);
        return object;
    }

    private static Map<String, Object> schema(String type) {
        Map<String, Object> schema = new LinkedHashMap<>();
        String actual = type == null ? "string" : type;
        switch (actual) {
            case "string[]" -> {
                schema.put("type", "array");
                schema.put("items", Map.of("type", "string"));
            }
            case "number" -> schema.put("type", "number");
            case "boolean" -> schema.put("type", "boolean");
            case "object" -> schema.put("type", "object");
            case "BLOB_URL", "BLOB_BASE64" -> {
                schema.put("type", "string");
                schema.put("format", "binary");
            }
            default -> schema.put("type", "string");
        }
        return schema;
    }

    private static Map<String, Object> toolDefinition(
            ToolEntity tool, String serviceName, ToolRequestView request, ToolResponseView response) {
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("name", tool.getName());
        definition.put("description", tool.getDescription());
        definition.put("enabled", Boolean.TRUE.equals(tool.getEnabled()));
        definition.put("serviceId", String.valueOf(tool.getServiceId()));
        definition.put("serviceName", serviceName);
        definition.put("originPath", tool.getOriginPath());
        definition.put("mcpPath", tool.getMcpPath());
        definition.put("httpMethod", tool.getHttpMethod());
        definition.put("request", request);
        definition.put("response", response);
        return definition;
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

    private static BizException validationError(String field, String message) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }
}
