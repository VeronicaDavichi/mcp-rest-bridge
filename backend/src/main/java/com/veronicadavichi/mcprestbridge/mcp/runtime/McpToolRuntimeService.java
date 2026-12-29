package com.veronicadavichi.mcprestbridge.mcp.runtime;

import com.veronicadavichi.mcprestbridge.artifacts.service.ArtifactService;
import com.veronicadavichi.mcprestbridge.artifacts.dto.BlobFetchContext;
import com.veronicadavichi.mcprestbridge.artifacts.service.BlobResolver;
import com.veronicadavichi.mcprestbridge.artifacts.dto.FetchedBlob;
import com.veronicadavichi.mcprestbridge.artifacts.security.SsrfGuard;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.TokenCodec;
import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpCancellationRegistry;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol.Era;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.BlobConfigInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ParamInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.RequestBodyInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ResponseSpecInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolResponseInput;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolViews;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Real {@code tools/call} runtime (007): argument validation, upstream HTTP
 * construction, service-auth injection, timeout/redirect/cancel handling,
 * content mapping for the effective version and tools/call auditing.
 */
@Service
public class McpToolRuntimeService implements McpToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(McpToolRuntimeService.class);
    /** Plain mapper: upstream JSON numbers must stay numbers (no API Long-to-string modifier). */
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_RESPONSE_BYTES = 64 * 1024 * 1024;
    private static final int TEST_TIMEOUT_MS = 5000;
    private static final int MAX_TEST_PREVIEW_BYTES = 4096;
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private final ConfigService configService;
    private final AuditBatchWriter auditBatchWriter;
    private final McpCancellationRegistry cancellationRegistry;
    private final ArtifactService artifactService;
    private final BlobResolver blobResolver;

    public McpToolRuntimeService(
            ConfigService configService,
            AuditBatchWriter auditBatchWriter,
            McpCancellationRegistry cancellationRegistry,
            ArtifactService artifactService,
            BlobResolver blobResolver) {
        this.configService = configService;
        this.auditBatchWriter = auditBatchWriter;
        this.cancellationRegistry = cancellationRegistry;
        this.artifactService = artifactService;
        this.blobResolver = blobResolver;
    }

    @Override
    public Map<String, Object> call(
            Principal principal,
            TenantMcpBundle bundle,
            McpToolEntry entry,
            JsonNode arguments,
            JsonNode requestId,
            String effectiveVersion,
            Era era) {
        long startNanos = System.nanoTime();
        Long httpStatus = null;
        boolean isError = false;
        boolean cancelSupported = era != Era.FORM3;
        boolean inFlight = false;
        try {
            if (cancelSupported) {
                cancellationRegistry.begin(principal.tokenId(), requestId);
                inFlight = true;
                if (cancellationRegistry.isCancelled(principal.tokenId(), requestId)) {
                    throw new McpCancelledException();
                }
            }
            Map<String, JsonNode> provided = validateArguments(entry, arguments);
            UpstreamRequest request = buildUpstream(entry, provided, principal);
            HttpResponse<InputStream> response = sendUpstream(
                    request, principal.tenantId(), cancelSupported, principal.tokenId(), requestId);
            int status = response.statusCode();
            httpStatus = (long) status;
            byte[] bodyBytes;
            try (InputStream body = response.body()) {
                bodyBytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
            } catch (IOException ex) {
                throw new ToolCallException("读取上游响应失败");
            }
            if (bodyBytes.length > MAX_RESPONSE_BYTES) {
                isError = true;
                return errorResult("上游响应过大（超过 64MB）");
            }
            boolean success = status >= 200 && status < 300;
            isError = !success;
            ToolResponseInput responseInput = ToolViews.parseResponse(entry.tool().getResponseJson());
            ResponseSpecInput successSpec = responseInput.success() == null
                    ? new ResponseSpecInput("json", null, null) : responseInput.success();
            ResponseSpecInput spec = success ? successSpec
                    : (responseInput.failure() != null ? responseInput.failure() : successSpec);
            String contentType = response.headers().firstValue("Content-Type").orElse(null);
            String contentDisposition = response.headers().firstValue("Content-Disposition").orElse(null);
            String specType = spec.type() == null ? "json" : spec.type();
            List<Map<String, Object>> content;
            if ("blob".equals(specType) && "uri".equals(spec.mode())) {
                ArtifactService.CreatedArtifact artifact = artifactService.create(
                        new ArtifactService.CreateCommand(
                                principal.tenantId(),
                                principal.userId(),
                                principal.tokenId(),
                                entry.tool().getId(),
                                entry.serviceId(),
                                entry.name(),
                                bodyBytes,
                                contentType,
                                contentDisposition,
                                requestHost()));
                content = McpContentMapper.mapUri(
                        artifact, effectiveVersion, configService.fileInterfaceEnabled(principal.tenantId()));
            } else {
                content = McpContentMapper.map(
                        spec, contentType, bodyBytes, effectiveVersion,
                        configService.artifactSizeWarnMb(principal.tenantId()));
            }
            if (!success) {
                content = readableFailure(content, status);
            }
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            result.put("content", content);
            result.put("isError", isError);
            return result;
        } catch (McpCancelledException ex) {
            isError = true;
            throw ex;
        } catch (ToolCallException ex) {
            isError = true;
            return errorResult(ex.getMessage());
        } catch (RuntimeException ex) {
            isError = true;
            log.error("tools/call failed unexpectedly (tool={}, tokenId={}): {}",
                    entry.name(), principal.tokenId(), LogSanitizer.sanitize(ex.getClass().getSimpleName()));
            return errorResult("工具调用失败：内部错误");
        } finally {
            if (inFlight) {
                cancellationRegistry.end(principal.tokenId(), requestId);
            }
            submitAudit(principal, entry, requestId, httpStatus, isError, startNanos);
        }
    }

    /** 011 admin tool.test: raw outcome of one real 5s upstream attempt. */
    public record TestCallResult(int statusCode, long durationMs, String bodyPreview) {
    }

    /**
     * One real attempt with the 007 argument validation, URL construction and
     * credential injection. It never creates artifacts or a TOOLS_CALL audit;
     * the caller performs the SSRF check and writes ADMIN_TOOL_TEST itself.
     */
    public TestCallResult testCall(
            Principal principal, McpToolEntry entry, JsonNode arguments, SsrfGuard guard) {
        long start = System.nanoTime();
        Map<String, JsonNode> provided = validateArguments(entry, arguments);
        UpstreamRequest upstream = buildUpstream(entry, provided, principal);
        guard.validate(upstream.uri().toString());
        HttpResponse<InputStream> response = sendUpstream(
                upstream, principal.tenantId(), false, null, null, TEST_TIMEOUT_MS);
        int status = response.statusCode();
        byte[] bytes;
        try (InputStream body = response.body()) {
            bytes = body.readNBytes(MAX_TEST_PREVIEW_BYTES);
        } catch (IOException ex) {
            throw new UpstreamUnavailableException("读取上游响应失败");
        }
        long durationMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
        return new TestCallResult(status, durationMs, new String(bytes, StandardCharsets.UTF_8));
    }

    // ---- argument validation (RT9) -----------------------------------------

    private Map<String, JsonNode> validateArguments(McpToolEntry entry, JsonNode arguments) {
        if (arguments != null && !arguments.isNull() && !arguments.isObject()) {
            throw new ToolCallException("arguments 必须为对象");
        }
        ObjectNode input = arguments == null || arguments.isNull()
                ? NODES.objectNode() : (ObjectNode) arguments;
        @SuppressWarnings("unchecked")
        Map<String, Object> schema = (Map<String, Object>) entry.definition().get("inputSchema");
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> properties =
                (Map<String, Map<String, Object>>) schema.get("properties");
        @SuppressWarnings("unchecked")
        List<String> required = (List<String>) schema.get("required");
        Set<String> fixedNames = fixedArgumentNames(entry);
        LinkedHashMap<String, JsonNode> provided = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> field : input.properties()) {
            String name = field.getKey();
            if (fixedNames.contains(name)) {
                continue; // fixed credentials are server-side only; same-named arguments are ignored
            }
            Map<String, Object> property = properties.get(name);
            if (property == null) {
                throw new ToolCallException("未知参数: " + name);
            }
            validateType(name, property, field.getValue());
            provided.put(name, field.getValue());
        }
        for (String name : required) {
            JsonNode value = input.get(name);
            if (value == null || value.isNull()) {
                throw new ToolCallException("缺少必填参数: " + name);
            }
        }
        // OR service-auth group: at least one parameter must have a final value.
        if (!entry.authParams().isEmpty()
                && "OR".equalsIgnoreCase(entry.authParams().get(0).getRelation())) {
            boolean any = false;
            for (ServiceAuthParamEntity auth : entry.authParams()) {
                if (auth.getValue() != null) {
                    any = true;
                    break;
                }
                JsonNode value = input.get(auth.getMcpName());
                if (value != null && !value.isNull()) {
                    any = true;
                    break;
                }
            }
            if (!any) {
                throw new ToolCallException("OR 鉴权参数至少提供一个");
            }
        }
        return provided;
    }

    private static void validateType(String name, Map<String, Object> property, JsonNode value) {
        String type = String.valueOf(property.get("type"));
        if (value == null || value.isNull()) {
            throw new ToolCallException("参数类型错误: " + name + "（期望 " + type + "）");
        }
        switch (type) {
            case "string" -> {
                if (!value.isString()) {
                    throw new ToolCallException("参数类型错误: " + name + "（期望 string）");
                }
                Object minLength = property.get("minLength");
                if (minLength instanceof Number number && value.asString().length() < number.intValue()) {
                    throw new ToolCallException("参数不能为空: " + name);
                }
            }
            case "array" -> {
                if (!value.isArray()) {
                    throw new ToolCallException("参数类型错误: " + name + "（期望 string[]）");
                }
                for (JsonNode element : value) {
                    if (!element.isString()) {
                        throw new ToolCallException("参数类型错误: " + name + "（期望 string[]）");
                    }
                }
                Object minItems = property.get("minItems");
                if (minItems instanceof Number number && value.size() < number.intValue()) {
                    throw new ToolCallException("参数不能为空: " + name);
                }
            }
            case "number" -> {
                if (!value.isNumber()) {
                    throw new ToolCallException("参数类型错误: " + name + "（期望 number）");
                }
            }
            case "boolean" -> {
                if (!value.isBoolean()) {
                    throw new ToolCallException("参数类型错误: " + name + "（期望 boolean）");
                }
            }
            case "object" -> {
                if (!value.isObject()) {
                    throw new ToolCallException("参数类型错误: " + name + "（期望 object）");
                }
            }
            default -> throw new ToolCallException("参数类型错误: " + name + "（期望 " + type + "）");
        }
    }

    private static Set<String> fixedArgumentNames(McpToolEntry entry) {
        Set<String> names = new LinkedHashSet<>();
        ToolRequestInput request = ToolViews.parseRequest(entry.tool().getRequestJson());
        List<List<ParamInput>> sections = new ArrayList<>();
        sections.add(request.headers());
        sections.add(request.cookies());
        sections.add(request.queryParams());
        if (request.requestBody() != null) {
            sections.add(request.requestBody().params());
        }
        for (List<ParamInput> list : sections) {
            for (ParamInput param : list) {
                if (param.value() != null) {
                    names.add(param.mcpName());
                }
            }
        }
        for (ServiceAuthParamEntity auth : entry.authParams()) {
            if (auth.getValue() != null) {
                names.add(auth.getMcpName());
            }
        }
        return names;
    }

    // ---- upstream request construction (RT10/RT11) --------------------------

    private record UpstreamRequest(URI uri, String method, Map<String, String> headers, byte[] body) {
    }

    private record ResolvedAuth(String location, String originName, String value) {
    }

    private record BuiltBody(byte[] bytes, String contentType) {
    }

    private UpstreamRequest buildUpstream(
            McpToolEntry entry, Map<String, JsonNode> provided, Principal principal) {
        ToolRequestInput request = ToolViews.parseRequest(entry.tool().getRequestJson());
        List<ResolvedAuth> auth = resolveAuth(entry, provided);
        String path = expandPath(entry.tool().getMcpPath(), request.pathParams(), provided);
        String base = entry.service().getUrlPrefix();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        StringBuilder url = new StringBuilder(base).append(path);
        List<String> query = new ArrayList<>();
        addQuery(query, request.queryParams(), provided);
        for (ResolvedAuth row : auth) {
            if ("QUERY".equals(row.location())) {
                query.add(encode(row.originName()) + "=" + encode(row.value()));
            }
        }
        if (!query.isEmpty()) {
            url.append(url.indexOf("?") >= 0 ? "&" : "?").append(String.join("&", query));
        }

        LinkedHashMap<String, String> headerNames = new LinkedHashMap<>();
        LinkedHashMap<String, String> headerValues = new LinkedHashMap<>();
        for (ParamInput param : request.headers()) {
            String value = headerValue(param, provided);
            if (value != null) {
                putHeader(headerNames, headerValues, param.originName(), value);
            }
        }
        LinkedHashMap<String, String> cookies = new LinkedHashMap<>();
        for (ParamInput param : request.cookies()) {
            String value = headerValue(param, provided);
            if (value != null) {
                checkNoNewline(value);
                cookies.put(param.originName(), value);
            }
        }
        for (ResolvedAuth row : auth) {
            switch (row.location()) {
                case "HEADER" -> putHeader(headerNames, headerValues, row.originName(), row.value());
                case "COOKIE" -> {
                    checkNoNewline(row.value());
                    cookies.put(row.originName(), row.value());
                }
                default -> {
                }
            }
        }
        if (!cookies.isEmpty()) {
            StringBuilder cookieHeader = new StringBuilder();
            for (Map.Entry<String, String> cookie : cookies.entrySet()) {
                if (cookieHeader.length() > 0) {
                    cookieHeader.append("; ");
                }
                cookieHeader.append(cookie.getKey()).append('=').append(cookie.getValue());
            }
            putHeader(headerNames, headerValues, "Cookie", cookieHeader.toString());
        }

        BuiltBody body = buildBody(entry, request, provided, auth, principal);
        if (body != null && body.contentType() != null) {
            putHeader(headerNames, headerValues, "Content-Type", body.contentType());
        }
        putHeader(headerNames, headerValues, "Accept", "*/*");

        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        for (Map.Entry<String, String> entryHeader : headerValues.entrySet()) {
            headers.put(headerNames.get(entryHeader.getKey()), entryHeader.getValue());
        }
        URI uri;
        try {
            uri = URI.create(url.toString());
        } catch (IllegalArgumentException ex) {
            throw new ToolCallException("上游 URL 非法");
        }
        return new UpstreamRequest(uri, entry.tool().getHttpMethod(), headers,
                body == null ? null : body.bytes());
    }

    private static void putHeader(
            LinkedHashMap<String, String> names,
            LinkedHashMap<String, String> values,
            String name,
            String value) {
        checkNoNewline(name);
        checkNoNewline(value);
        String key = name.toLowerCase(Locale.ROOT);
        names.put(key, name);
        values.put(key, value);
    }

    private static void checkNoNewline(String value) {
        if (value != null && (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0)) {
            throw new ToolCallException("参数值不能包含换行");
        }
    }

    private static List<ResolvedAuth> resolveAuth(McpToolEntry entry, Map<String, JsonNode> provided) {
        List<ResolvedAuth> resolved = new ArrayList<>();
        for (ServiceAuthParamEntity row : entry.authParams()) {
            String value;
            if (row.getValue() != null) {
                value = row.getValue();
            } else {
                JsonNode node = provided.get(row.getMcpName());
                value = node == null || node.isNull() ? null : scalarString(node);
            }
            if (value != null) {
                resolved.add(new ResolvedAuth(row.getLocation(), row.getOriginName(), value));
            }
        }
        return resolved;
    }

    private static String expandPath(
            String mcpPath, List<ParamInput> pathParams, Map<String, JsonNode> provided) {
        String path = mcpPath == null ? "" : mcpPath;
        for (ParamInput param : pathParams) {
            JsonNode node = param.value() != null ? null : provided.get(param.mcpName());
            String value = param.value() != null ? param.value()
                    : (node == null || node.isNull() ? null : scalarString(node));
            if (value == null) {
                throw new ToolCallException("缺少路径参数: " + param.mcpName());
            }
            String encoded = encode(value);
            path = path.replace("{" + param.originName() + "}", encoded)
                    .replace("{" + param.mcpName() + "}", encoded);
        }
        if (path.contains("{") && path.contains("}")) {
            throw new ToolCallException("路径参数未完全解析");
        }
        return path;
    }

    private static void addQuery(
            List<String> query, List<ParamInput> params, Map<String, JsonNode> provided) {
        for (ParamInput param : params) {
            if (param.value() != null) {
                query.add(encode(param.originName()) + "=" + encode(param.value()));
                continue;
            }
            JsonNode node = provided.get(param.mcpName());
            if (node == null || node.isNull()) {
                continue;
            }
            if (node.isArray()) {
                for (JsonNode element : node) {
                    query.add(encode(param.originName()) + "=" + encode(scalarString(element)));
                }
            } else {
                query.add(encode(param.originName()) + "=" + encode(scalarString(node)));
            }
        }
    }

    private static String headerValue(ParamInput param, Map<String, JsonNode> provided) {
        if (param.value() != null) {
            return param.value();
        }
        JsonNode node = provided.get(param.mcpName());
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonNode element : node) {
                parts.add(scalarString(element));
            }
            return String.join(",", parts);
        }
        return scalarString(node);
    }

    private BuiltBody buildBody(
            McpToolEntry entry,
            ToolRequestInput request,
            Map<String, JsonNode> provided,
            List<ResolvedAuth> auth,
            Principal principal) {
        RequestBodyInput requestBody = request.requestBody();
        String type = requestBody == null || requestBody.type() == null ? "none" : requestBody.type();
        List<ResolvedAuth> bodyJson = auth.stream().filter(a -> "BODY_JSON".equals(a.location())).toList();
        List<ResolvedAuth> bodyRaw = auth.stream().filter(a -> "BODY_RAW".equals(a.location())).toList();
        List<ResolvedAuth> formDataAuth = auth.stream()
                .filter(a -> "FORM_DATA".equals(a.location())).toList();
        switch (type) {
            case "json": {
                if (!bodyRaw.isEmpty() || !formDataAuth.isEmpty()) {
                    throw new ToolCallException("鉴权参数位置与请求体类型不兼容");
                }
                ObjectNode body = NODES.objectNode();
                for (ParamInput param : requestBody.params()) {
                    JsonNode value = bodyParamNode(param, provided);
                    if (value != null) {
                        body.set(param.originName(), value);
                    }
                }
                for (ResolvedAuth row : bodyJson) {
                    body.put(row.originName(), row.value());
                }
                return new BuiltBody(JSON.writeValueAsBytes(body), "application/json");
            }
            case "formData": {
                if (!bodyJson.isEmpty() || !bodyRaw.isEmpty()) {
                    throw new ToolCallException("鉴权参数位置与请求体类型不兼容");
                }
                return buildFormData(entry, requestBody, provided, formDataAuth, principal);
            }
            case "none": {
                if (!formDataAuth.isEmpty()) {
                    throw new ToolCallException("鉴权参数位置与请求体类型不兼容");
                }
                if (!bodyJson.isEmpty() && !bodyRaw.isEmpty()) {
                    throw new ToolCallException("BODY_RAW 与 BODY_JSON 不能同时使用");
                }
                if (!bodyJson.isEmpty()) {
                    ObjectNode body = NODES.objectNode();
                    for (ResolvedAuth row : bodyJson) {
                        body.put(row.originName(), row.value());
                    }
                    return new BuiltBody(JSON.writeValueAsBytes(body), "application/json");
                }
                if (!bodyRaw.isEmpty()) {
                    return new BuiltBody(
                            bodyRaw.get(0).value().getBytes(StandardCharsets.UTF_8),
                            "text/plain; charset=utf-8");
                }
                return null;
            }
            default:
                throw new ToolCallException("不支持的请求体类型: " + type);
        }
    }

    private static JsonNode bodyParamNode(ParamInput param, Map<String, JsonNode> provided) {
        if (param.value() != null) {
            return fixedNode(param.type(), param.value());
        }
        return provided.get(param.mcpName());
    }

    private static JsonNode fixedNode(String type, String value) {
        String kind = type == null ? "string" : type;
        try {
            return switch (kind) {
                case "number" -> {
                    JsonNode node = JSON.readTree(value);
                    if (!node.isNumber()) {
                        throw new ToolCallException("固定值不是合法数字");
                    }
                    yield node;
                }
                case "boolean" -> {
                    if ("true".equals(value) || "false".equals(value)) {
                        yield NODES.booleanNode(Boolean.parseBoolean(value));
                    }
                    throw new ToolCallException("固定值不是合法布尔值");
                }
                case "object" -> {
                    JsonNode node = JSON.readTree(value);
                    if (!node.isObject()) {
                        throw new ToolCallException("固定值不是合法 JSON 对象");
                    }
                    yield node;
                }
                case "string[]" -> {
                    JsonNode node = JSON.readTree(value);
                    if (!node.isArray()) {
                        throw new ToolCallException("固定值不是合法字符串数组");
                    }
                    yield node;
                }
                default -> NODES.textNode(value);
            };
        } catch (ToolCallException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new ToolCallException("固定值无法解析为 " + kind);
        }
    }

    private BuiltBody buildFormData(
            McpToolEntry entry,
            RequestBodyInput requestBody,
            Map<String, JsonNode> provided,
            List<ResolvedAuth> authParts,
            Principal principal) {
        List<Map<String, Object>> parts = new ArrayList<>();
        Map<String, Object> octetStreamPart = null;
        for (ParamInput param : requestBody.params()) {
            String type = param.type() == null ? "string" : param.type();
            String value;
            if (param.value() != null) {
                value = param.value();
            } else {
                JsonNode node = provided.get(param.mcpName());
                if (node == null || node.isNull()) {
                    continue;
                }
                if (type.startsWith("BLOB_") && !node.isString()) {
                    throw new ToolCallException("BLOB 参数必须为字符串: " + param.mcpName());
                }
                value = node.isArray() ? joinArray(node) : scalarString(node);
            }
            if (type.startsWith("BLOB_")) {
                byte[] bytes;
                if ("BLOB_URL".equals(type)) {
                    FetchedBlob fetched = blobResolver.fetchUrl(value, new BlobFetchContext(
                            principal.tenantId(), principal.tokenId(),
                            entry.tool().getId(), entry.serviceId()));
                    bytes = fetched.bytes();
                } else {
                    bytes = blobResolver.decodeBase64(value, principal.tenantId());
                }
                BlobConfigInput blob = param.blobConfig() == null
                        ? new BlobConfigInput("multipart", param.originName(), "upload.bin",
                        "application/octet-stream")
                        : param.blobConfig();
                String submitAs = blob.submitAs() == null ? "multipart" : blob.submitAs();
                Map<String, Object> part = new LinkedHashMap<>();
                part.put("blob", bytes);
                part.put("fieldName", blob.fieldName() == null ? param.originName() : blob.fieldName());
                part.put("fileName", blob.fileName() == null ? "upload.bin" : blob.fileName());
                part.put("contentType", blob.contentType() == null
                        ? "application/octet-stream" : blob.contentType());
                if ("octet-stream".equals(submitAs)) {
                    octetStreamPart = part;
                } else {
                    parts.add(part);
                }
            } else {
                Map<String, Object> part = new LinkedHashMap<>();
                part.put("text", value);
                part.put("fieldName", param.originName());
                parts.add(part);
            }
        }
        for (ResolvedAuth row : authParts) {
            Map<String, Object> part = new LinkedHashMap<>();
            part.put("text", row.value());
            part.put("fieldName", row.originName());
            parts.add(part);
        }
        if (octetStreamPart != null) {
            return new BuiltBody((byte[]) octetStreamPart.get("blob"),
                    String.valueOf(octetStreamPart.get("contentType")));
        }
        String boundary = "----mcp" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map<String, Object> part : parts) {
            writeAscii(out, "--" + boundary + "\r\n");
            String fieldName = String.valueOf(part.get("fieldName"));
            if (part.containsKey("blob")) {
                String fileName = String.valueOf(part.get("fileName"));
                String contentType = String.valueOf(part.get("contentType"));
                writeAscii(out, "Content-Disposition: form-data; name=\"" + fieldName
                        + "\"; filename=\"" + fileName + "\"\r\n");
                writeAscii(out, "Content-Type: " + contentType + "\r\n\r\n");
                out.writeBytes((byte[]) part.get("blob"));
            } else {
                writeAscii(out, "Content-Disposition: form-data; name=\"" + fieldName + "\"\r\n\r\n");
                out.writeBytes(String.valueOf(part.get("text")).getBytes(StandardCharsets.UTF_8));
            }
            writeAscii(out, "\r\n");
        }
        writeAscii(out, "--" + boundary + "--\r\n");
        return new BuiltBody(out.toByteArray(), "multipart/form-data; boundary=" + boundary);
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    // ---- HTTP execution (RT12/RT17) ----------------------------------------

    private HttpResponse<InputStream> sendUpstream(
            UpstreamRequest upstream,
            long tenantId,
            boolean cancelSupported,
            Long tokenId,
            JsonNode requestId) {
        return sendUpstream(upstream, tenantId, cancelSupported, tokenId, requestId,
                configService.upstreamTimeoutMs(tenantId));
    }

    private HttpResponse<InputStream> sendUpstream(
            UpstreamRequest upstream,
            long tenantId,
            boolean cancelSupported,
            Long tokenId,
            JsonNode requestId,
            int timeoutMs) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(3000, timeoutMs)))
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        HttpRequest request;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(upstream.uri())
                    .timeout(Duration.ofMillis(timeoutMs));
            for (Map.Entry<String, String> header : upstream.headers().entrySet()) {
                String name = header.getKey();
                if ("content-length".equalsIgnoreCase(name) || "host".equalsIgnoreCase(name)
                        || "connection".equalsIgnoreCase(name)) {
                    continue;
                }
                builder.header(name, header.getValue());
            }
            builder.method(upstream.method(), upstream.body() == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(upstream.body()));
            request = builder.build();
        } catch (IllegalArgumentException ex) {
            throw new ToolCallException("上游请求构造失败：请求头或方法非法");
        }
        CompletableFuture<HttpResponse<InputStream>> future =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs + 500L);
        while (true) {
            if (cancelSupported && cancellationRegistry.isCancelled(tokenId, requestId)) {
                future.cancel(true);
                throw new McpCancelledException();
            }
            try {
                return future.get(50, TimeUnit.MILLISECONDS);
            } catch (TimeoutException stillWaiting) {
                if (System.nanoTime() > deadline) {
                    future.cancel(true);
                    throw new UpstreamUnavailableException("上游请求超时（" + timeoutMs + "ms）");
                }
            } catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                for (Throwable current = cause; current != null; current = current.getCause()) {
                    if (current instanceof HttpTimeoutException) {
                        throw new UpstreamUnavailableException("上游请求超时（" + timeoutMs + "ms）");
                    }
                }
                if (cause instanceof ConnectException) {
                    throw new UpstreamUnavailableException("上游接口不存在或不可达（连接失败）");
                }
                throw new UpstreamUnavailableException("上游接口不存在或不可达（连接失败）");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                throw new UpstreamUnavailableException("上游请求被中断");
            }
        }
    }

    // ---- results & audit ---------------------------------------------------

    private static Map<String, Object> errorResult(String message) {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(Map.of("type", "text", "text", message)));
        result.put("isError", true);
        return result;
    }

    private static List<Map<String, Object>> readableFailure(
            List<Map<String, Object>> content, int status) {
        if (content.size() == 1
                && "text".equals(content.get(0).get("type"))
                && String.valueOf(content.get(0).get("text")).isEmpty()) {
            String message = status == 404
                    ? "上游接口不存在或不可达（HTTP 404）"
                    : "上游请求失败（HTTP " + status + "）";
            return List.of(Map.of("type", "text", "text", message));
        }
        return content;
    }

    private void submitAudit(
            Principal principal,
            McpToolEntry entry,
            JsonNode requestId,
            Long httpStatus,
            boolean isError,
            long startNanos) {
        try {
            int durationMs = (int) Math.min(Integer.MAX_VALUE,
                    (System.nanoTime() - startNanos) / 1_000_000L);
            LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
            if (httpStatus != null) {
                detail.put("httpStatus", httpStatus);
            }
            detail.put("isError", isError);
            AuditEvent.Builder builder = AuditEvent.builder(principal.tenantId(), "MCP", "TOOLS_CALL")
                    .userId(principal.userId())
                    .userName(principal.username())
                    .tokenId(principal.tokenId())
                    .targetType("TOOL")
                    .targetId(entry.tool().getId())
                    .targetName(entry.name())
                    .serviceId(entry.serviceId())
                    .toolId(entry.tool().getId())
                    .method("tools/call")
                    .result(isError ? "FAIL" : "SUCCESS")
                    .durationMs(durationMs)
                    .requestId(TraceIdFilter.currentOrCreate())
                    .detail(detail);
            var attributes = RequestContextHolder.getRequestAttributes();
            if (attributes instanceof ServletRequestAttributes servletAttributes) {
                HttpServletRequest request = servletAttributes.getRequest();
                builder.clientIp(clientIp(request));
                String userAgent = request.getHeader("User-Agent");
                if (userAgent != null) {
                    builder.userAgent(userAgent.length() > 300 ? userAgent.substring(0, 300) : userAgent);
                }
            }
            auditBatchWriter.submit(builder.build());
        } catch (RuntimeException ex) {
            log.warn("Failed to enqueue tools/call audit (tool={}): {}",
                    entry.name(), LogSanitizer.sanitize(ex.getClass().getSimpleName()));
        }
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip;
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            ip = (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
        } else {
            ip = request.getRemoteAddr();
        }
        return ip == null ? null : (ip.length() > 45 ? ip.substring(0, 45) : ip);
    }

    /** Request Host for artifact URLs; validated so a hostile header cannot alter the URL shape. */
    private static String requestHost() {
        var attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            HttpServletRequest request = servletAttributes.getRequest();
            String host = request.getHeader("Host");
            if (host != null && host.matches("[A-Za-z0-9.\\-:\\[\\]]+")) {
                return host;
            }
            String name = request.getServerName();
            if (name == null || name.isBlank()) {
                return "localhost";
            }
            int port = request.getServerPort();
            boolean secure = "https".equalsIgnoreCase(request.getScheme());
            if (port <= 0 || (secure && port == 443) || (!secure && port == 80)) {
                return name;
            }
            return name + ":" + port;
        }
        return "localhost";
    }

    // ---- helpers -----------------------------------------------------------

    private static String scalarString(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return node.isString() ? node.asString() : node.toString();
    }

    private static String joinArray(JsonNode node) {
        List<String> parts = new ArrayList<>();
        for (JsonNode element : node) {
            parts.add(scalarString(element));
        }
        return String.join(",", parts);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                .replace("+", "%20");
    }
}
