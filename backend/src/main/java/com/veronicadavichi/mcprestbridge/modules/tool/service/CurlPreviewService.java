package com.veronicadavichi.mcprestbridge.modules.tool.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceAuthParamMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.CurlPreviewRequest;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.CurlPreviewResponse;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.CurlWarning;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ParamInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.RequestBodyInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestInput;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pure curl preview. It reads service/auth data but never writes or audits.
 */
@Service
public class CurlPreviewService {

    private static final Set<String> METHODS =
            Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");
    private static final Pattern PATH_PARAM = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private final ServiceMapper serviceMapper;
    private final ServiceAuthParamMapper authParamMapper;

    public CurlPreviewService(ServiceMapper serviceMapper, ServiceAuthParamMapper authParamMapper) {
        this.serviceMapper = serviceMapper;
        this.authParamMapper = authParamMapper;
    }

    public CurlPreviewResponse preview(CurlPreviewRequest request) {
        if (request == null) {
            throw validation("body", "请求体不能为空");
        }
        List<ValidationError> errors = new ArrayList<>();
        if (request.seq() == null) {
            errors.add(new ValidationError("seq", "seq 必填"));
        }
        String method = request.httpMethod() == null ? null : request.httpMethod().trim();
        if (method == null || !METHODS.contains(method)) {
            errors.add(new ValidationError("httpMethod", "httpMethod 非法"));
        }
        String path = request.path() == null ? null : request.path().trim();
        if (path == null || path.length() > 1000 || !path.startsWith("/")
                || path.indexOf('?') >= 0 || path.indexOf('#') >= 0
                || path.codePoints().anyMatch(cp -> Character.isWhitespace(cp) || Character.isISOControl(cp))) {
            errors.add(new ValidationError("path", "path 必须以 / 开头且不超过 1000 字符"));
        }
        if (!errors.isEmpty()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    ValidationErrors.data(errors));
        }

        List<CurlWarning> warnings = new ArrayList<>();
        boolean masked = false;
        String prefix = null;
        ServiceEntity service = null;
        if (request.serviceId() == null || request.serviceId().isBlank()) {
            warnings.add(new CurlWarning("SERVICE_NOT_SELECTED", "未选择服务"));
        } else {
            Long serviceId = parseId(request.serviceId());
            service = serviceId == null ? null : serviceMapper.selectById(serviceId);
            if (service == null) {
                warnings.add(new CurlWarning("SERVICE_NOT_FOUND", "服务不存在"));
            } else {
                prefix = service.getUrlPrefix();
            }
        }

        List<String> headers = new ArrayList<>();
        List<String> cookies = new ArrayList<>();
        List<String> query = new ArrayList<>();
        ToolRequestInput draft = request.request() == null
                ? new ToolRequestInput(List.of(), List.of(), List.of(), List.of(),
                        new RequestBodyInput("none", List.of(), null))
                : request.request();
        List<ParamInput> toolHeaders = draft.headers() == null ? List.of() : draft.headers();
        List<ParamInput> toolCookies = draft.cookies() == null ? List.of() : draft.cookies();
        List<ParamInput> toolQuery = draft.queryParams() == null ? List.of() : draft.queryParams();
        for (ParamInput param : toolHeaders) {
            if (param == null) {
                continue;
            }
            String visible = visibleToolValue(param);
            if (isMasked(param)) {
                masked = true;
            }
            headers.add(param.originName() + ": " + visible);
        }
        for (ParamInput param : toolCookies) {
            if (param == null) {
                continue;
            }
            String visible = visibleToolValue(param);
            if (isMasked(param)) {
                masked = true;
            }
            cookies.add(param.originName() + "=" + visible);
        }
        for (ParamInput param : toolQuery) {
            if (param == null) {
                continue;
            }
            String visible = visibleToolValue(param);
            if (isMasked(param)) {
                masked = true;
            }
            query.add(param.originName() + "=" + visible);
        }

        if (service != null) {
            for (ServiceAuthParamEntity auth : authParamMapper.selectList(
                    new QueryWrapper<ServiceAuthParamEntity>()
                            .eq("service_id", service.getId())
                            .orderByAsc("seq", "id"))) {
                String visible;
                if (auth.getValue() == null) {
                    visible = "<" + auth.getMcpName() + ">";
                } else if (Boolean.TRUE.equals(auth.getIsSensitive())) {
                    visible = "***";
                    masked = true;
                } else {
                    visible = auth.getValue();
                }
                switch (auth.getLocation()) {
                    case "HEADER" -> headers.add(auth.getOriginName() + ": " + visible);
                    case "COOKIE" -> cookies.add(auth.getOriginName() + "=" + visible);
                    case "QUERY" -> query.add(auth.getOriginName() + "=" + visible);
                    default -> {
                        // BODY_*/FORM_DATA auth values are injected by the runtime, not added to URL/header curl flags here.
                    }
                }
            }
        }

        String url = (prefix == null ? "" : prefix) + replacePath(path);
        if (!query.isEmpty()) {
            url += "?" + String.join("&", query);
        }
        StringBuilder curl = new StringBuilder("curl -X ").append(method).append(' ').append(quote(url));
        for (String header : headers) {
            curl.append(" -H ").append(quote(header));
        }
        for (String cookie : cookies) {
            curl.append(" -b ").append(quote(cookie));
        }
        String body = body(draft.requestBody(), masked);
        if (body != null) {
            if (isMultipart(draft.requestBody())) {
                for (String form : multipart(draft.requestBody())) {
                    curl.append(" -F ").append(quote(form));
                }
            } else if (!body.isEmpty()) {
                curl.append(" --data-raw ").append(quote(body));
            }
        }
        if (masked) {
            warnings.add(new CurlWarning("SENSITIVE_MASKED", "敏感固定值已掩码为 ***"));
        }
        return new CurlPreviewResponse(request.seq(), curl.toString(), List.copyOf(warnings));
    }

    private static boolean isMasked(ParamInput param) {
        boolean sensitive = param.sensitive() == null || param.sensitive();
        return param.value() != null && sensitive;
    }

    private static String visibleToolValue(ParamInput param) {
        if (param.type() != null && param.type().startsWith("BLOB_")) {
            return "<" + param.mcpName() + ">";
        }
        if (param.value() == null) {
            return "<" + param.mcpName() + ">";
        }
        boolean sensitive = param.sensitive() == null || param.sensitive();
        return sensitive ? "***" : param.value();
    }

    private static String replacePath(String path) {
        Matcher matcher = PATH_PARAM.matcher(path);
        StringBuffer buffer = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(buffer, java.util.regex.Matcher.quoteReplacement("<" + matcher.group(1) + ">"));
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }

    private static boolean isMultipart(RequestBodyInput body) {
        return body != null && "formData".equals(body.type());
    }

    private static List<String> multipart(RequestBodyInput body) {
        List<String> forms = new ArrayList<>();
        if (body == null || body.params() == null) {
            return forms;
        }
        for (ParamInput param : body.params()) {
            if (param == null) {
                continue;
            }
            String key = param.originName();
            String visible = param.type() != null && param.type().startsWith("BLOB_")
                    ? "<" + param.mcpName() + ">"
                    : visibleToolValue(param);
            forms.add(key + "=" + visible);
        }
        return forms;
    }

    private static String body(RequestBodyInput body, boolean noMask) {
        if (body == null || body.type() == null || "none".equals(body.type())) {
            return null;
        }
        if ("formData".equals(body.type())) {
            return "form"; // signal to caller; multi-part flags are emitted separately
        }
        if (!"json".equals(body.type())) {
            return null;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        if (body.params() != null) {
            for (ParamInput param : body.params()) {
                if (param == null || param.originName() == null) {
                    continue;
                }
                Object value;
                if (param.value() == null || (param.sensitive() == null || param.sensitive())) {
                    value = param.value() == null ? "<" + param.mcpName() + ">" : "***";
                } else {
                    value = jsonValue(param.type(), param.value());
                }
                root.put(param.originName(), value);
            }
        }
        return JSON.writeValueAsString(root);
    }

    private static Object jsonValue(String type, String raw) {
        try {
            if ("number".equals(type)) {
                return new BigDecimal(raw);
            }
            if ("boolean".equals(type)) {
                if ("true".equals(raw) || "false".equals(raw)) {
                    return Boolean.parseBoolean(raw);
                }
            }
            if ("object".equals(type)) {
                return JSON.readTree(raw);
            }
        } catch (RuntimeException ignored) {
            // Fall back to a string when a draft value is not yet syntactically valid.
        }
        return raw;
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static Long parseId(String raw) {
        try {
            long id = Long.parseLong(raw.trim());
            return id > 0 ? id : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static BizException validation(String field, String message) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }
}
