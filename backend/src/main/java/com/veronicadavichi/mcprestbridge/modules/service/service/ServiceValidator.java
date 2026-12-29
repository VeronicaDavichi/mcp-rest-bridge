package com.veronicadavichi.mcprestbridge.modules.service.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.SensitiveValues;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.modules.service.dto.AuthParamInput;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceInput;
import com.veronicadavichi.mcprestbridge.modules.service.dto.TestConnectionRequest;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.service.model.ToolParamSource;
import com.veronicadavichi.mcprestbridge.modules.tag.entity.TagEntity;
import com.veronicadavichi.mcprestbridge.modules.tag.mapper.TagMapper;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Field-level validation for 004. All 40001 errors are collected before
 * throwing; uniqueness checks run only after field validation succeeds.
 */
@Component
public class ServiceValidator {

    private static final Set<String> LOCATIONS = Set.of(
            "COOKIE", "HEADER", "QUERY", "BODY_RAW", "BODY_JSON", "FORM_DATA");
    private static final Set<String> RELATIONS = Set.of("AND", "OR");
    private static final Pattern MCP_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Pattern PATH_PARAM = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private final TagMapper tagMapper;
    private final ServiceMapper serviceMapper;

    public ServiceValidator(TagMapper tagMapper, ServiceMapper serviceMapper) {
        this.tagMapper = tagMapper;
        this.serviceMapper = serviceMapper;
    }

    public record ValidatedAuthParam(
            Long id,
            String location,
            String originName,
            String mcpName,
            String description,
            String relation,
            int seq,
            String value,
            boolean sensitive) {
    }

    public record ValidatedService(
            String name,
            String nameNorm,
            String shortName,
            String urlPrefix,
            String description,
            boolean enabled,
            List<Long> tagIds,
            List<ValidatedAuthParam> authParams) {
    }

    public record ValidatedTestAuthParam(String location, String originName, String value) {
    }

    public record ValidatedTestConnection(
            String urlPrefix, String testPath, List<ValidatedTestAuthParam> authParams) {
    }

    public ValidatedService validateService(
            ServiceInput input,
            Long currentServiceId,
            Map<Long, ServiceAuthParamEntity> existingAuth) {
        if (input == null) {
            throw validation("body", "请求体不能为空");
        }
        List<ValidationError> errors = new ArrayList<>();
        String name = trimToNull(input.name());
        String nameNorm = null;
        if (name == null) {
            errors.add(new ValidationError("name", "服务名不能为空"));
        } else if (length(name) > 100) {
            errors.add(new ValidationError("name", "服务名不能超过 100 个字符"));
        } else {
            nameNorm = TextNormalizer.normalize(name);
        }

        String shortName = trimToNull(input.shortName());
        if (shortName == null) {
            errors.add(new ValidationError("shortName", "简称不能为空"));
        } else {
            String shortError = validateShortName(shortName);
            if (shortError != null) {
                errors.add(new ValidationError("shortName", shortError));
            }
        }

        String urlPrefix = normalizeUrlPrefix(input.urlPrefix(), "urlPrefix", errors);

        String description = trimToNull(input.description());
        if (description != null && length(description) > 500) {
            errors.add(new ValidationError("description", "描述不能超过 500 个字符"));
        }
        boolean enabled = input.enabled() == null || input.enabled();
        List<Long> tagIds = parseIdList(input.tagIds(), "tagIds", errors);
        validateTagsExist(tagIds, errors);

        boolean update = currentServiceId != null;
        Map<Long, ServiceAuthParamEntity> existing = existingAuth == null ? Map.of() : existingAuth;
        List<ValidatedAuthParam> authParams = new ArrayList<>();
        List<DynamicName> dynamicNames = new ArrayList<>();
        List<AuthParamInput> inputs = input.authParams() == null ? List.of() : input.authParams();
        if (inputs.size() > 100) {
            errors.add(new ValidationError("authParams", "鉴权参数不能超过 100 个"));
        }
        Set<String> seenMcpNames = new HashSet<>();
        Set<Long> usedIds = new HashSet<>();
        String relation = null;
        for (int i = 0; i < inputs.size(); i++) {
            AuthParamInput row = inputs.get(i);
            String prefix = "authParams[" + i + "]";
            if (row == null) {
                errors.add(new ValidationError(prefix, "鉴权参数不能为空"));
                continue;
            }
            int before = errors.size();
            Long id = null;
            if (row.id() != null && !row.id().isBlank()) {
                id = parseId(row.id());
                if (id == null) {
                    errors.add(new ValidationError(prefix + ".id", "参数 id 非法"));
                } else if (!update) {
                    errors.add(new ValidationError(prefix + ".id", "新建服务时不允许传 id"));
                    id = null;
                } else if (!existing.containsKey(id)) {
                    errors.add(new ValidationError(prefix + ".id", "鉴权参数不存在或不属于当前服务"));
                    id = null;
                } else if (!usedIds.add(id)) {
                    errors.add(new ValidationError(prefix + ".id", "鉴权参数 id 重复"));
                }
            }
            String location = trimToNull(row.location());
            if (location == null || !LOCATIONS.contains(location)) {
                errors.add(new ValidationError(prefix + ".location", "location 非法"));
            }
            String originName = trimToNull(row.originName());
            if (originName == null || length(originName) > 100) {
                errors.add(new ValidationError(prefix + ".originName", "originName 长度必须为 1..100"));
            }
            String mcpName = trimToNull(row.mcpName());
            if (mcpName == null || length(mcpName) > 64 || !MCP_NAME.matcher(mcpName).matches()) {
                errors.add(new ValidationError(prefix + ".mcpName", "mcpName 格式非法"));
                mcpName = null;
            } else if (!seenMcpNames.add(mcpName)) {
                errors.add(new ValidationError(prefix + ".mcpName", "mcpName 在服务内重复"));
            }
            String rowRelation = trimToNull(row.relation());
            if (rowRelation == null || !RELATIONS.contains(rowRelation)) {
                errors.add(new ValidationError(prefix + ".relation", "relation 非法"));
            } else if (relation == null) {
                relation = rowRelation;
            } else if (!relation.equals(rowRelation)) {
                errors.add(new ValidationError(prefix + ".relation", "同一服务所有鉴权参数的 relation 必须一致"));
            }

            String value = row.value();
            boolean masked = value != null && SensitiveValues.isMasked(value);
            if (masked) {
                if (!update || row.id() == null || row.id().isBlank()) {
                    errors.add(new ValidationError(prefix + ".value", "*** 必须带已有参数 id"));
                } else if (id != null) {
                    value = existing.get(id).getValue();
                }
            } else if (value != null && length(value) > 1000) {
                errors.add(new ValidationError(prefix + ".value", "value 不能超过 1000 个字符"));
            }
            if (value == null && id != null && masked) {
                // A masked dynamic value stays dynamic; the original value was null.
                value = null;
            }
            String rowDescription = trimToNull(row.description());
            if (rowDescription != null && length(rowDescription) > 500) {
                errors.add(new ValidationError(prefix + ".description", "description 不能超过 500 个字符"));
            }
            if (value == null && rowDescription == null) {
                errors.add(new ValidationError(prefix + ".description", "动态鉴权参数必须填写 description"));
            }
            boolean sensitive = row.sensitive() == null || row.sensitive();
            if (errors.size() == before && mcpName != null && value == null) {
                dynamicNames.add(new DynamicName(i, mcpName));
            }
            if (errors.size() == before) {
                authParams.add(new ValidatedAuthParam(
                        id, location, originName, mcpName, rowDescription, relation,
                        i + 1, value, sensitive));
            }
        }

        if (update && !dynamicNames.isEmpty()) {
            Set<String> toolNames = toolDynamicNames(currentServiceId);
            for (DynamicName dynamic : dynamicNames) {
                if (toolNames.contains(dynamic.name())) {
                    errors.add(new ValidationError(
                            "authParams[" + dynamic.index() + "].mcpName",
                            "与工具动态参数重名"));
                }
            }
        }

        if (!errors.isEmpty()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    ValidationErrors.data(errors));
        }
        if (currentServiceId == null || nameNorm != null) {
            QueryWrapper<ServiceEntity> query = new QueryWrapper<ServiceEntity>().eq("name_norm", nameNorm);
            if (currentServiceId != null) {
                query.ne("id", currentServiceId);
            }
            if (serviceMapper.selectCount(query) > 0) {
                throw new BizException(ErrorCode.DUPLICATE, "服务名已存在");
            }
        }
        return new ValidatedService(
                name, nameNorm, shortName, urlPrefix, description, enabled,
                List.copyOf(tagIds), List.copyOf(authParams));
    }

    public ValidatedTestConnection validateTestConnection(
            TestConnectionRequest input, Map<Long, ServiceAuthParamEntity> existingAuth) {
        if (input == null) {
            throw validation("body", "请求体不能为空");
        }
        List<ValidationError> errors = new ArrayList<>();
        String urlPrefix = normalizeUrlPrefix(input.urlPrefix(), "urlPrefix", errors);
        String testPath = input.testPath() == null ? "" : input.testPath();
        if (testPath.isEmpty() || testPath.length() > 1000 || !testPath.startsWith("/")
                || hasWhitespaceOrControl(testPath) || testPath.contains("#")) {
            errors.add(new ValidationError("testPath", "testPath 必须以 / 开头、无空白且不超过 1000 字符"));
        }
        List<AuthParamInput> rows = input.authParams() == null ? List.of() : input.authParams();
        if (rows.size() > 100) {
            errors.add(new ValidationError("authParams", "鉴权参数不能超过 100 个"));
        }
        Map<Long, ServiceAuthParamEntity> existing = existingAuth == null ? Map.of() : existingAuth;
        List<ValidatedTestAuthParam> resolved = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            AuthParamInput row = rows.get(i);
            String prefix = "authParams[" + i + "]";
            if (row == null) {
                errors.add(new ValidationError(prefix, "鉴权参数不能为空"));
                continue;
            }
            int before = errors.size();
            String location = trimToNull(row.location());
            if (location == null || !LOCATIONS.contains(location)) {
                errors.add(new ValidationError(prefix + ".location", "location 非法"));
            }
            String originName = trimToNull(row.originName());
            if (originName == null || length(originName) > 100) {
                errors.add(new ValidationError(prefix + ".originName", "originName 长度必须为 1..100"));
            }
            String mcpName = trimToNull(row.mcpName());
            if (mcpName != null && (length(mcpName) > 64 || !MCP_NAME.matcher(mcpName).matches())) {
                errors.add(new ValidationError(prefix + ".mcpName", "mcpName 格式非法"));
                mcpName = null;
            }
            Long id = null;
            if (row.id() != null && !row.id().isBlank()) {
                id = parseId(row.id());
                if (id == null) {
                    errors.add(new ValidationError(prefix + ".id", "参数 id 非法"));
                }
            }
            String value = row.value();
            if (value != null && SensitiveValues.isMasked(value)) {
                ServiceAuthParamEntity match = id != null ? existing.get(id) : null;
                if (match == null && mcpName != null) {
                    String lookupName = mcpName;
                    match = existing.values().stream()
                            .filter(entity -> lookupName.equals(entity.getMcpName()))
                            .findFirst().orElse(null);
                }
                if (match == null) {
                    errors.add(new ValidationError(prefix + ".value", "*** 无法解析到已有参数"));
                } else {
                    value = match.getValue();
                }
            } else if (value != null && length(value) > 1000) {
                errors.add(new ValidationError(prefix + ".value", "value 不能超过 1000 个字符"));
            }
            if (errors.size() == before) {
                resolved.add(new ValidatedTestAuthParam(location, originName, value));
            }
        }
        if (!errors.isEmpty()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    ValidationErrors.data(errors));
        }
        return new ValidatedTestConnection(urlPrefix, testPath, List.copyOf(resolved));
    }

    public List<Long> parseIds(List<String> raw, String field) {
        List<ValidationError> errors = new ArrayList<>();
        List<Long> ids = parseIdList(raw, field, errors);
        if (!errors.isEmpty()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    ValidationErrors.data(errors));
        }
        return ids;
    }

    public static String normalizeUrlPrefix(String raw, String field, List<ValidationError> errors) {
        String value = trimToNull(raw);
        if (value == null) {
            errors.add(new ValidationError(field, "URL 前缀不能为空"));
            return null;
        }
        if (length(value) > 500 || hasWhitespaceOrControl(value)) {
            errors.add(new ValidationError(field, "URL 前缀必须是不超过 500 字符的绝对 http(s) URL"));
            return null;
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                errors.add(new ValidationError(field, "URL 前缀必须是无凭据、无 query/fragment 的 http(s) URL"));
                return null;
            }
            String normalized = value;
            int schemeEnd = normalized.indexOf("://") + 3;
            while (normalized.endsWith("/") && normalized.length() > schemeEnd) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            return normalized;
        } catch (IllegalArgumentException ex) {
            errors.add(new ValidationError(field, "URL 前缀格式非法"));
            return null;
        }
    }

    private void validateTagsExist(List<Long> tagIds, List<ValidationError> errors) {
        if (tagIds.isEmpty()) {
            return;
        }
        List<TagEntity> found = tagMapper.selectList(
                new QueryWrapper<TagEntity>().in("id", tagIds));
        Set<Long> foundIds = new HashSet<>();
        for (TagEntity tag : found) {
            foundIds.add(tag.getId());
        }
        for (Long tagId : tagIds) {
            if (!foundIds.contains(tagId)) {
                errors.add(new ValidationError("tagIds", "标签不存在: " + tagId));
            }
        }
    }

    private List<Long> parseIdList(List<String> raw, String field, List<ValidationError> errors) {
        if (raw == null || raw.isEmpty()) {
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
        return new ArrayList<>(ids);
    }

    private Set<String> toolDynamicNames(long serviceId) {
        Set<String> names = new HashSet<>();
        for (ToolParamSource source : serviceMapper.selectToolParamSourcesByServiceId(serviceId)) {
            if (source.getOriginPath() != null) {
                Matcher matcher = PATH_PARAM.matcher(source.getOriginPath());
                while (matcher.find()) {
                    names.add(matcher.group(1));
                }
            }
            if (source.getRequestJson() != null && !source.getRequestJson().isBlank()) {
                try {
                    JsonNode root = JSON.readTree(source.getRequestJson());
                    collectDynamic(root.get("pathParams"), names);
                    collectDynamic(root.get("headers"), names);
                    collectDynamic(root.get("cookies"), names);
                    collectDynamic(root.get("queryParams"), names);
                    JsonNode body = root.get("requestBody");
                    if (body != null) {
                        collectDynamic(body.get("params"), names);
                    }
                } catch (RuntimeException ignored) {
                    // A malformed stored tool definition is reported by 005 validation.
                }
            }
        }
        return names;
    }

    private static void collectDynamic(JsonNode array, Set<String> names) {
        if (array == null || !array.isArray()) {
            return;
        }
        for (JsonNode param : array) {
            JsonNode value = param.get("value");
            if ((value == null || value.isNull()) && param.hasNonNull("mcpName")) {
                names.add(param.get("mcpName").asString());
            }
        }
    }

    private static String validateShortName(String value) {
        int units = 0;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isISOControl(cp)) {
                return "简称不能包含空白或控制字符";
            }
            units += cp <= 0x7F ? 1 : 2;
        }
        if (units < 1 || units > 8) {
            return "简称最多 8 个半角单位";
        }
        return null;
    }

    private static BizException validation(String field, String message) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean hasWhitespaceOrControl(String value) {
        return value.codePoints().anyMatch(cp -> Character.isWhitespace(cp) || Character.isISOControl(cp));
    }

    private static int length(String value) {
        return value.codePointCount(0, value.length());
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

    private record DynamicName(int index, String name) {
    }
}
