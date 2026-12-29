package com.veronicadavichi.mcprestbridge.modules.tool.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.SensitiveValues;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceAuthParamMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.BlobConfigInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ParamInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.RequestBodyInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ResponseSpecInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolResponseInput;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.mapper.ToolMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validates and canonicalizes ToolInput. It produces the unmasked canonical
 * request/response forms that are stored as JSON; output masking happens only
 * in ToolViews.
 */
@Component
public class ToolValidator {

    private static final Set<String> METHODS =
            Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");
    private static final Set<String> PARAM_TYPES = Set.of(
            "string", "string[]", "number", "boolean", "object", "BLOB_URL", "BLOB_BASE64");
    private static final Set<String> BODY_TYPES = Set.of("none", "formData", "json");
    private static final Set<String> RESPONSE_TYPES = Set.of("json", "xml", "html", "plainText", "blob");
    private static final Set<String> BLOB_MODES = Set.of("base64", "uri");
    private static final Set<String> SUBMIT_AS = Set.of("multipart", "octet-stream");
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_\\-.]+$");
    private static final Pattern MCP_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private final ServiceMapper serviceMapper;
    private final ServiceAuthParamMapper authParamMapper;
    private final ToolMapper toolMapper;

    public ToolValidator(
            ServiceMapper serviceMapper,
            ServiceAuthParamMapper authParamMapper,
            ToolMapper toolMapper) {
        this.serviceMapper = serviceMapper;
        this.authParamMapper = authParamMapper;
        this.toolMapper = toolMapper;
    }

    public record ValidatedTool(
            String name,
            String nameNorm,
            String description,
            String httpMethod,
            long serviceId,
            String serviceName,
            String originPath,
            String mcpPath,
            int paramCount,
            ToolRequestInput request,
            ToolResponseInput response) {
    }

    private record PathInfo(String path, List<String> placeholders, Set<String> placeholderSet) {
    }

    private record DynamicRef(String field, String name) {
    }

    private record BlobRef(String field, String submitAs) {
    }

    public ValidatedTool validate(ToolInput input, Long currentToolId, String oldRequestJson) {
        if (input == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        List<ValidationError> errors = new ArrayList<>();
        boolean update = currentToolId != null;
        if (!update && input.version() != null) {
            errors.add(new ValidationError("version", "新建工具时不允许传 version"));
        }
        String name = trimToNull(input.name());
        String nameNorm = null;
        if (name == null || name.length() > 128 || !NAME.matcher(name).matches()) {
            errors.add(new ValidationError("name", "工具名必须为 1..128 且只含字母/数字/_-. "));
        } else {
            nameNorm = TextNormalizer.normalize(name);
        }
        String description = trimToNull(input.description());
        if (description != null && length(description) > 1000) {
            errors.add(new ValidationError("description", "描述不能超过 1000 个字符"));
        }
        String httpMethod = trimToNull(input.httpMethod());
        if (httpMethod == null || !METHODS.contains(httpMethod)) {
            errors.add(new ValidationError("httpMethod", "httpMethod 非法"));
            httpMethod = null;
        }
        ServiceEntity service = resolveService(input.serviceId(), errors);
        long serviceId = service == null ? 0L : service.getId();

        PathInfo origin = validatePath(input.originPath(), "originPath", errors);
        String originPath = origin == null ? null : origin.path();
        String mcpPath = originPath;
        if (input.mcpPath() != null) {
            PathInfo mcpInfo = validatePath(input.mcpPath(), "mcpPath", errors);
            if (mcpInfo != null) {
                mcpPath = mcpInfo.path();
                if (origin != null && !origin.placeholderSet().equals(mcpInfo.placeholderSet())) {
                    errors.add(new ValidationError(
                            "mcpPath", "mcpPath 的占位符集合必须与 originPath 相同"));
                }
            }
        }

        ToolRequestInput request = validateRequest(
                input.request(), update, oldRequestJson, origin, serviceId, errors);
        ToolResponseInput response = validateResponse(input.response(), errors);

        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        QueryWrapper<ToolEntity> duplicateQuery = new QueryWrapper<ToolEntity>().eq("name_norm", nameNorm);
        if (currentToolId != null) {
            duplicateQuery.ne("id", currentToolId);
        }
        if (toolMapper.selectCount(duplicateQuery) > 0) {
            throw new BizException(ErrorCode.DUPLICATE, "工具名已存在");
        }
        int paramCount = request.pathParams().size() + request.headers().size()
                + request.cookies().size() + request.queryParams().size()
                + request.requestBody().params().size();
        return new ValidatedTool(
                name, nameNorm, description, httpMethod, serviceId,
                service == null ? null : service.getName(), originPath, mcpPath,
                paramCount, request, response);
    }

    private ServiceEntity resolveService(String raw, List<ValidationError> errors) {
        Long id = parseId(raw);
        if (id == null) {
            errors.add(new ValidationError("serviceId", "serviceId 必填且必须为合法 ID"));
            return null;
        }
        ServiceEntity service = serviceMapper.selectById(id);
        if (service == null) {
            errors.add(new ValidationError("serviceId", "服务不存在"));
        }
        return service;
    }

    private PathInfo validatePath(String raw, String field, List<ValidationError> errors) {
        String path = trimToNull(raw);
        if (path == null || path.length() > 1000 || !path.startsWith("/")
                || path.indexOf('?') >= 0 || path.indexOf('#') >= 0
                || path.codePoints().anyMatch(cp -> Character.isWhitespace(cp) || Character.isISOControl(cp))) {
            errors.add(new ValidationError(field, field + " 必须以 / 开头、无空白/query/fragment 且不超过 1000 字符"));
            return null;
        }
        List<String> names = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        boolean bad = false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '{') {
                int end = path.indexOf('}', i + 1);
                if (end < 0) {
                    errors.add(new ValidationError(field, field + " 占位符未闭合"));
                    bad = true;
                    break;
                }
                String name = path.substring(i + 1, end);
                if (!MCP_NAME.matcher(name).matches()) {
                    errors.add(new ValidationError(field, field + " 占位符名称非法"));
                    bad = true;
                } else if (!seen.add(name)) {
                    errors.add(new ValidationError(field, field + " 占位符名称重复"));
                    bad = true;
                } else {
                    names.add(name);
                }
                i = end;
            } else if (c == '}') {
                errors.add(new ValidationError(field, field + " 占位符花括号不匹配"));
                bad = true;
                break;
            }
        }
        return new PathInfo(path, List.copyOf(names), Set.copyOf(seen));
    }

    private ToolRequestInput validateRequest(
            ToolRequestInput request,
            boolean update,
            String oldRequestJson,
            PathInfo origin,
            long serviceId,
            List<ValidationError> errors) {
        List<ParamInput> pathParams = new ArrayList<>();
        if (origin != null) {
            for (String name : origin.placeholders()) {
                pathParams.add(new ParamInput(name, name, "string", true, true, null, null, false, null));
            }
        }
        if (request == null) {
            errors.add(new ValidationError("request", "request 必填"));
            return new ToolRequestInput(
                    List.copyOf(pathParams), List.of(), List.of(), List.of(),
                    new RequestBodyInput("none", List.of(), null));
        }
        ToolRequestInput old = update && oldRequestJson != null ? ToolViews.parseRequest(oldRequestJson) : null;
        Map<String, ParamInput> oldHeaders = oldParams(old == null ? null : old.headers());
        Map<String, ParamInput> oldCookies = oldParams(old == null ? null : old.cookies());
        Map<String, ParamInput> oldQuery = oldParams(old == null ? null : old.queryParams());
        Map<String, ParamInput> oldBody = oldParams(
                old == null || old.requestBody() == null ? null : old.requestBody().params());
        Set<String> authDynamicNames = new HashSet<>();
        if (serviceId > 0) {
            for (ServiceAuthParamEntity auth : authParamMapper.selectList(
                    new QueryWrapper<ServiceAuthParamEntity>()
                            .eq("service_id", serviceId)
                            .isNull("value"))) {
                authDynamicNames.add(auth.getMcpName());
            }
        }

        List<ValidationError> before = errors;
        List<DynamicRef> dynamicRefs = new ArrayList<>();
        for (int i = 0; i < pathParams.size(); i++) {
            dynamicRefs.add(new DynamicRef("request.pathParams[" + i + "].mcpName", pathParams.get(i).mcpName()));
        }
        List<ParamInput> headers = processSection(
                "request.headers", request.headers(), oldHeaders, update, null,
                false, false, errors, dynamicRefs);
        List<ParamInput> cookies = processSection(
                "request.cookies", request.cookies(), oldCookies, update, null,
                false, false, errors, dynamicRefs);
        List<ParamInput> query = processSection(
                "request.queryParams", request.queryParams(), oldQuery, update, null,
                false, false, errors, dynamicRefs);

        RequestBodyInput body = request.requestBody();
        List<ParamInput> bodyParams = List.of();
        RequestBodyInput canonicalBody;
        if (body == null) {
            errors.add(new ValidationError("request.requestBody", "requestBody 必填"));
            canonicalBody = new RequestBodyInput("none", List.of(), null);
        } else {
            String bodyType = trimToNull(body.type());
            boolean validBodyType = bodyType != null && BODY_TYPES.contains(bodyType);
            if (!validBodyType) {
                errors.add(new ValidationError(
                        "request.requestBody.type", "请求体类型只支持 none/formData/json"));
            }
            List<ParamInput> rawBodyParams = body.params() == null ? List.of() : body.params();
            if ("none".equals(bodyType) && !rawBodyParams.isEmpty()) {
                errors.add(new ValidationError("request.requestBody.params", "type=none 时 params 必须为空"));
            }
            bodyParams = processSection(
                    "request.requestBody.params", rawBodyParams, oldBody, update,
                    validBodyType ? bodyType : null,
                    "formData".equals(bodyType), "json".equals(bodyType), errors, dynamicRefs);
            if ("json".equals(bodyType) && body.example() != null && !body.example().isBlank()) {
                validateJson(body.example(), "request.requestBody.example", errors);
            }
            canonicalBody = new RequestBodyInput(
                    validBodyType ? bodyType : "none", List.copyOf(bodyParams),
                    body.example() == null || body.example().isBlank() ? null : body.example());
        }

        // Global dynamic uniqueness (path params + request params) and service-auth collision.
        Map<String, DynamicRef> seenDynamic = new HashMap<>();
        for (DynamicRef ref : dynamicRefs) {
            if (ref.name() == null) {
                continue;
            }
            if (authDynamicNames.contains(ref.name())) {
                errors.add(new ValidationError(ref.field(), "与服务级动态鉴权参数重名"));
            }
            DynamicRef previous = seenDynamic.putIfAbsent(ref.name(), ref);
            if (previous != null) {
                errors.add(new ValidationError(ref.field(), "动态参数 mcpName 重复"));
            }
        }
        return new ToolRequestInput(
                List.copyOf(pathParams), List.copyOf(headers), List.copyOf(cookies),
                List.copyOf(query), canonicalBody);
    }

    private List<ParamInput> processSection(
            String prefix,
            List<ParamInput> rows,
            Map<String, ParamInput> oldSection,
            boolean update,
            String requestBodyType,
            boolean allowBlob,
            boolean allowObject,
            List<ValidationError> errors,
            List<DynamicRef> dynamicRefs) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<ParamInput> canonical = new ArrayList<>();
        Set<String> originNames = new HashSet<>();
        Set<String> mcpNames = new HashSet<>();
        List<BlobRef> octetStreamRefs = new ArrayList<>();
        int blobCount = 0;
        for (int i = 0; i < rows.size(); i++) {
            ParamInput row = rows.get(i);
            String field = prefix + "[" + i + "]";
            if (row == null) {
                errors.add(new ValidationError(field, "参数不能为空"));
                continue;
            }
            int before = errors.size();
            String originName = trimToNull(row.originName());
            if (originName == null || length(originName) > 100) {
                errors.add(new ValidationError(field + ".originName", "originName 长度必须为 1..100"));
            } else if (!originNames.add(originName)) {
                errors.add(new ValidationError(field + ".originName", "同数组 originName 重复"));
            }
            String mcpName = trimToNull(row.mcpName());
            boolean validMcpName = mcpName != null && mcpName.length() <= 64
                    && MCP_NAME.matcher(mcpName).matches();
            if (!validMcpName) {
                errors.add(new ValidationError(field + ".mcpName", "mcpName 格式非法"));
            } else if (!mcpNames.add(mcpName)) {
                errors.add(new ValidationError(field + ".mcpName", "同数组 mcpName 重复"));
            }
            String type = trimToNull(row.type());
            if (type == null || !PARAM_TYPES.contains(type)) {
                errors.add(new ValidationError(field + ".type", "type 非法"));
                type = null;
            }
            String value = row.value();
            if (value != null && SensitiveValues.isMasked(value)) {
                ParamInput oldParam = update && mcpName != null ? oldSection.get(mcpName) : null;
                if (oldParam == null) {
                    errors.add(new ValidationError(field + ".value", "*** 无法写回不存在的参数"));
                } else {
                    value = oldParam.value();
                }
            } else if (value != null && length(value) > 1000) {
                errors.add(new ValidationError(field + ".value", "value 不能超过 1000 个字符"));
            }
            String description = trimToNull(row.description());
            if (description != null && length(description) > 500) {
                errors.add(new ValidationError(field + ".description", "description 不能超过 500 个字符"));
            }
            boolean dynamic = value == null;
            if (dynamic && description == null) {
                errors.add(new ValidationError(field + ".description", "动态参数必须填写 description"));
            }
            boolean required = Boolean.TRUE.equals(row.required());
            boolean nonEmpty = Boolean.TRUE.equals(row.nonEmpty());
            boolean sensitive = row.sensitive() == null || row.sensitive();
            if (required && !dynamic) {
                errors.add(new ValidationError(field + ".required", "固定值参数不能 required=true"));
            }
            if (nonEmpty && type != null && !type.equals("string") && !type.equals("string[]")) {
                errors.add(new ValidationError(field + ".nonEmpty", "nonEmpty 仅适用于 string/string[]"));
            }
            boolean blobType = type != null && type.startsWith("BLOB_");
            BlobConfigInput blob = row.blobConfig();
            BlobConfigInput canonicalBlob = null;
            if (blobType) {
                blobCount++;
                if (!allowBlob) {
                    errors.add(new ValidationError(field + ".type", "BLOB 参数仅允许出现在 formData 请求体"));
                }
                if (blob != null) {
                    String submitAs = trimToNull(blob.submitAs());
                    if (submitAs == null) {
                        submitAs = "multipart";
                    } else if (!SUBMIT_AS.contains(submitAs)) {
                        errors.add(new ValidationError(field + ".blobConfig.submitAs", "submitAs 非法"));
                    }
                    String fieldName = trimToNull(blob.fieldName());
                    if (fieldName == null) {
                        fieldName = originName;
                    }
                    String fileName = trimToNull(blob.fileName());
                    if (fileName == null) {
                        fileName = "upload.bin";
                    }
                    String contentType = trimToNull(blob.contentType());
                    if (contentType == null) {
                        contentType = "application/octet-stream";
                    }
                    canonicalBlob = new BlobConfigInput(submitAs, fieldName, fileName, contentType);
                    if ("octet-stream".equals(submitAs)) {
                        octetStreamRefs.add(new BlobRef(field + ".blobConfig.submitAs", submitAs));
                    }
                } else {
                    canonicalBlob = new BlobConfigInput(
                            "multipart", originName, "upload.bin", "application/octet-stream");
                }
            } else if (blob != null) {
                errors.add(new ValidationError(field + ".blobConfig", "blobConfig 仅允许用于 BLOB 参数"));
            }
            if ("object".equals(type) && !allowObject) {
                errors.add(new ValidationError(field + ".type", "object 仅允许出现在 json 请求体"));
            }
            if (validMcpName && dynamic) {
                dynamicRefs.add(new DynamicRef(field + ".mcpName", mcpName));
            }
            if (errors.size() == before) {
                canonical.add(new ParamInput(
                        originName, mcpName, type, required, nonEmpty, value, description,
                        sensitive, canonicalBlob));
            }
        }
        if (octetStreamRefs.size() > 0 && (blobCount != 1 || !allowBlob)) {
            for (BlobRef ref : octetStreamRefs) {
                errors.add(new ValidationError(ref.field(), "submitAs=octet-stream 仅允许唯一 BLOB 的 formData"));
            }
        }
        return canonical;
    }

    private ToolResponseInput validateResponse(ToolResponseInput response, List<ValidationError> errors) {
        if (response == null) {
            errors.add(new ValidationError("response", "response 必填"));
            return ToolViews.emptyResponse();
        }
        ResponseSpecInput success = validateResponseSpec(response.success(), "response.success", true, errors);
        ResponseSpecInput failure = response.failure() == null ? null
                : validateResponseSpec(response.failure(), "response.failure", false, errors);
        return new ToolResponseInput(success, failure);
    }

    private ResponseSpecInput validateResponseSpec(
            ResponseSpecInput spec, String field, boolean required, List<ValidationError> errors) {
        if (spec == null) {
            if (required) {
                errors.add(new ValidationError(field, "响应定义必填"));
            }
            return null;
        }
        String type = trimToNull(spec.type());
        if (type == null || !RESPONSE_TYPES.contains(type)) {
            errors.add(new ValidationError(field + ".type", "响应类型非法"));
            type = "json";
        }
        String mode = trimToNull(spec.mode());
        if ("blob".equals(type)) {
            if (mode == null) {
                mode = "base64";
            } else if (!BLOB_MODES.contains(mode)) {
                errors.add(new ValidationError(field + ".mode", "mode 必须为 base64 或 uri"));
            }
        } else if (mode != null) {
            errors.add(new ValidationError(field + ".mode", "mode 仅允许用于 blob 响应"));
            mode = null;
        }
        if ("json".equals(type) && spec.example() != null && !spec.example().isBlank()) {
            validateJson(spec.example(), field + ".example", errors);
        }
        String example = spec.example() == null || spec.example().isBlank() ? null : spec.example();
        return new ResponseSpecInput(type, example, mode);
    }

    private static void validateJson(String raw, String field, List<ValidationError> errors) {
        try {
            JSON.readTree(raw);
        } catch (RuntimeException ex) {
            errors.add(new ValidationError(field, "example 必须是合法 JSON"));
        }
    }

    private static Map<String, ParamInput> oldParams(List<ParamInput> params) {
        Map<String, ParamInput> map = new LinkedHashMap<>();
        if (params != null) {
            for (ParamInput param : params) {
                if (param != null && param.mcpName() != null) {
                    map.put(param.mcpName(), param);
                }
            }
        }
        return map;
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

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static int length(String value) {
        return value.codePointCount(0, value.length());
    }

    private static BizException validationErrors(List<ValidationError> errors) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }
}
