package com.veronicadavichi.mcprestbridge.modules.imports.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportCandidate;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportConflict;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ParsedImport;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.BlobConfigInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ParamInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.RequestBodyInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ResponseSpecInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolResponseInput;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.mapper.ToolMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Content-driven OpenAPI/Swagger importer. Supported versions are Swagger 2.0,
 * OpenAPI 3.0.x and 3.1.x, in JSON or YAML. The parser only reads; sessions and
 * commit handling live in ImportService.
 */
@Component
public class ImportParser {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final Set<String> METHODS =
            Set.of("get", "post", "put", "delete", "patch", "head", "options");
    private static final Set<String> STRUCTURAL_KEYS = Set.of(
            "parameters", "summary", "description", "servers", "$ref");
    private static final Pattern PATH_PARAM = Pattern.compile("\\{([^{}]+)}");

    private final ToolMapper toolMapper;

    public ImportParser(ToolMapper toolMapper) {
        this.toolMapper = toolMapper;
    }

    private record Extraction(
            ToolRequestInput request,
            ToolResponseInput response,
            boolean hasRequestBody,
            boolean hasResponseBody) {
    }

    public ParsedImport parse(byte[] bytes, long serviceId) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.isBlank()) {
            throw validation("file", "文件内容为空");
        }
        Map<String, Object> root = null;
        String fileFormat = null;
        RuntimeException jsonError = null;
        if (text.stripLeading().startsWith("{")) {
            try {
                root = castMap(JSON.readValue(text, Map.class));
                fileFormat = "json";
            } catch (RuntimeException ex) {
                jsonError = ex;
            }
        }
        if (root == null) {
            try {
                LoaderOptions options = new LoaderOptions();
                options.setAllowDuplicateKeys(false);
                Object loaded = new Yaml(new SafeConstructor(options)).load(text);
                if (!(loaded instanceof Map<?, ?> map)) {
                    throw new IllegalArgumentException("document root is not a mapping");
                }
                root = castMap(map);
                fileFormat = "yaml";
            } catch (RuntimeException ex) {
                if (jsonError != null) {
                    throw validation("file", "文件无法解析为 JSON 或 YAML");
                }
                throw validation("file", "文件不是合法的 YAML/JSON");
            }
        }
        if (root == null) {
            throw validation("file", "文件无法解析为 JSON 或 YAML");
        }
        String specVersion = detectVersion(root);
        Map<String, Object> paths = asMap(root.get("paths"));
        List<ImportCandidate> candidates = new ArrayList<>();
        Map<String, ToolInput> definitions = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        Set<String> usedNames = new LinkedHashSet<>();
        if (paths != null) {
            for (Map.Entry<String, Object> pathEntry : paths.entrySet()) {
                String path = pathEntry.getKey();
                Map<String, Object> pathItem = asMap(pathEntry.getValue());
                if (path == null || !path.startsWith("/") || pathItem == null) {
                    warnings.add("跳过无法识别的 path: " + path);
                    continue;
                }
                for (Map.Entry<String, Object> entry : pathItem.entrySet()) {
                    String key = entry.getKey();
                    String lower = key.toLowerCase(Locale.ROOT);
                    if (METHODS.contains(lower)) {
                        Map<String, Object> operation = asMap(entry.getValue());
                        if (operation == null) {
                            warnings.add("跳过空操作: " + key.toUpperCase(Locale.ROOT) + " " + path);
                            continue;
                        }
                        addCandidate(
                                path, pathItem, lower.toUpperCase(Locale.ROOT), operation,
                                serviceId, usedNames, candidates, definitions);
                    } else if (!STRUCTURAL_KEYS.contains(key) && !key.startsWith("x-")
                            && key.matches("[A-Za-z]+") && !key.matches("servers|security")) {
                        warnings.add("跳过不支持的 HTTP 方法: " + key.toUpperCase(Locale.ROOT) + " " + path);
                    }
                }
            }
        }
        return new ParsedImport(
                fileFormat, specVersion, List.copyOf(candidates), definitions,
                List.copyOf(warnings), null);
    }

    private void addCandidate(
            String path,
            Map<String, Object> pathItem,
            String method,
            Map<String, Object> operation,
            long serviceId,
            Set<String> usedNames,
            List<ImportCandidate> candidates,
            Map<String, ToolInput> definitions) {
        String candidateId = sha256(method + "\n" + path).substring(0, 16);
        Map<String, Object> extension = asMap(operation.get("x-mcp-tool"));
        Extraction extraction;
        String originPath = path;
        String mcpPath = path;
        String baseName;
        String description;
        if (extension != null && extension.get("name") instanceof String extName
                && asMap(extension.get("request")) != null && asMap(extension.get("response")) != null) {
            originPath = str(extension.get("originPath")) == null ? path : str(extension.get("originPath"));
            mcpPath = str(extension.get("mcpPath")) == null ? originPath : str(extension.get("mcpPath"));
            baseName = extName;
            description = str(extension.get("description"));
            extraction = extractionFromExtension(extension);
        } else {
            baseName = str(operation.get("operationId"));
            description = textOrNull(operation.get("description"));
            if (description == null) {
                description = textOrNull(operation.get("summary"));
            }
            extraction = extractNormal(pathItem, operation, path, method);
        }
        String name = uniqueName(baseName, candidateId, usedNames);
        if (description != null && description.length() > 1000) {
            description = description.substring(0, 1000);
        }
        ToolInput definition = new ToolInput(
                name, description, method, String.valueOf(serviceId), originPath, mcpPath,
                extraction.request(), extraction.response(), null);
        ImportConflict conflict = null;
        ToolEntity existing = toolMapper.selectOne(new QueryWrapper<ToolEntity>()
                .eq("name_norm", TextNormalizer.normalize(name)));
        if (existing != null) {
            conflict = new ImportConflict("NAME", String.valueOf(existing.getId()));
        }
        boolean duplicatePathMethod = toolMapper.selectCount(new QueryWrapper<ToolEntity>()
                .eq("service_id", serviceId)
                .eq("mcp_path", mcpPath)
                .eq("http_method", method)) > 0;
        String summary = textOrNull(operation.get("summary"));
        ImportCandidate candidate = new ImportCandidate(
                candidateId, name, summary, method, originPath, mcpPath,
                extraction.hasRequestBody(), extraction.hasResponseBody(), conflict,
                duplicatePathMethod, "TOOL");
        candidates.add(candidate);
        definitions.put(candidateId, definition);
    }

    private Extraction extractionFromExtension(Map<String, Object> extension) {
        Map<String, Object> requestMap = asMap(extension.get("request"));
        Map<String, Object> responseMap = asMap(extension.get("response"));
        ToolRequestInput request = convertExtensionRequest(requestMap);
        ToolResponseInput response = convertExtensionResponse(responseMap);
        boolean hasBody = request.requestBody() != null && !"none".equals(request.requestBody().type());
        boolean hasResponseBody = response.success() != null || response.failure() != null;
        return new Extraction(request, response, hasBody, hasResponseBody);
    }

    private ToolRequestInput convertExtensionRequest(Map<String, Object> requestMap) {
        List<ParamInput> headers = extensionParams(asList(requestMap.get("headers")));
        List<ParamInput> cookies = extensionParams(asList(requestMap.get("cookies")));
        List<ParamInput> query = extensionParams(asList(requestMap.get("queryParams")));
        Map<String, Object> bodyMap = asMap(requestMap.get("requestBody"));
        RequestBodyInput body;
        if (bodyMap == null) {
            body = new RequestBodyInput("none", List.of(), null);
        } else {
            String type = str(bodyMap.get("type"));
            body = new RequestBodyInput(
                    type == null ? "none" : type,
                    extensionParams(asList(bodyMap.get("params"))),
                    textOrNull(bodyMap.get("example")));
        }
        return new ToolRequestInput(List.of(), headers, cookies, query, body);
    }

    private List<ParamInput> extensionParams(List<Object> raw) {
        List<ParamInput> params = new ArrayList<>();
        if (raw == null) {
            return params;
        }
        for (Object item : raw) {
            Map<String, Object> map = asMap(item);
            if (map == null) {
                continue;
            }
            String originName = str(map.get("originName"));
            String mcpName = str(map.get("mcpName"));
            String type = str(map.get("type"));
            String value = str(map.get("value"));
            String description = textOrNull(map.get("description"));
            if ("***".equals(value)) {
                value = null;
                if (description == null) {
                    description = "导入时已脱敏的固定值参数";
                }
            }
            if (value == null && description == null) {
                description = "导入参数：" + (originName == null ? mcpName : originName);
            }
            Map<String, Object> blobMap = asMap(map.get("blobConfig"));
            BlobConfigInput blob = blobMap == null ? null : new BlobConfigInput(
                    str(blobMap.get("submitAs")), str(blobMap.get("fieldName")),
                    str(blobMap.get("fileName")), str(blobMap.get("contentType")));
            params.add(new ParamInput(
                    originName, mcpName, type,
                    Boolean.TRUE.equals(map.get("required")),
                    Boolean.TRUE.equals(map.get("nonEmpty")),
                    value, description,
                    map.get("sensitive") == null || Boolean.TRUE.equals(map.get("sensitive")),
                    blob));
        }
        return params;
    }

    private ToolResponseInput convertExtensionResponse(Map<String, Object> responseMap) {
        Map<String, Object> success = asMap(responseMap.get("success"));
        Map<String, Object> failure = asMap(responseMap.get("failure"));
        return new ToolResponseInput(specFromView(success), specFromView(failure));
    }

    private static ResponseSpecInput specFromView(Map<String, Object> map) {
        if (map == null) {
            return null;
        }
        return new ResponseSpecInput(
                str(map.get("type")), textOrNull(map.get("example")), str(map.get("mode")));
    }

    private Extraction extractNormal(
            Map<String, Object> pathItem, Map<String, Object> operation, String path, String method) {
        Set<String> usedMcp = new LinkedHashSet<>();
        Matcher placeholder = PATH_PARAM.matcher(path);
        while (placeholder.find()) {
            usedMcp.add(placeholder.group(1));
        }
        List<Map<String, Object>> parameters = mergeParameters(
                asMapList(pathItem.get("parameters")), asMapList(operation.get("parameters")));
        List<ParamInput> headers = new ArrayList<>();
        List<ParamInput> cookies = new ArrayList<>();
        List<ParamInput> query = new ArrayList<>();
        List<ParamInput> formParams = new ArrayList<>();
        Map<String, Object> swaggerBodySchema = null;
        for (Map<String, Object> param : parameters) {
            if (param == null) {
                continue;
            }
            String in = str(param.get("in"));
            String name = str(param.get("name"));
            if ("body".equals(in)) {
                swaggerBodySchema = asMap(param.get("schema"));
                continue;
            }
            if (name == null) {
                continue;
            }
            if ("formData".equals(in)) {
                formParams.add(swaggerParamToInput(param, usedMcp));
                continue;
            }
            if ("query".equals(in) || "header".equals(in) || "cookie".equals(in)) {
                ParamInput input = normalParam(
                        name, str(param.get("description")), Boolean.TRUE.equals(param.get("required")),
                        typeOfSchema(asMap(param.get("schema")), param, false), usedMcp);
                switch (in) {
                    case "header" -> headers.add(input);
                    case "cookie" -> cookies.add(input);
                    default -> query.add(input);
                }
            }
        }
        RequestBodyInput body = new RequestBodyInput("none", List.of(), null);
        ExtractBody extractedBody = extractOpenApiBody(operation, usedMcp);
        if (extractedBody != null) {
            body = extractedBody.body();
        } else if (swaggerBodySchema != null) {
            body = bodyFromSchema(swaggerBodySchema, "json", exampleJson(swaggerBodySchema.get("example")), usedMcp);
        } else if (!formParams.isEmpty()) {
            body = new RequestBodyInput("formData", List.copyOf(formParams), null);
        }
        ToolRequestInput request = new ToolRequestInput(
                List.of(), List.copyOf(headers), List.copyOf(cookies), List.copyOf(query), body);
        ExtractResponse extractedResponse = extractResponses(operation);
        return new Extraction(
                request, extractedResponse.response(),
                !"none".equals(body.type()), extractedResponse.hasBody());
    }

    private record ExtractBody(RequestBodyInput body) {
    }

    private ExtractBody extractOpenApiBody(Map<String, Object> operation, Set<String> usedMcp) {
        Map<String, Object> requestBody = asMap(operation.get("requestBody"));
        if (requestBody == null) {
            return null;
        }
        Map<String, Object> content = asMap(requestBody.get("content"));
        if (content == null || content.isEmpty()) {
            return null;
        }
        String selectedType = null;
        Map<String, Object> selectedMedia = null;
        for (Map.Entry<String, Object> entry : content.entrySet()) {
            Map<String, Object> media = asMap(entry.getValue());
            if (media == null) {
                continue;
            }
            String mediaType = entry.getKey().toLowerCase(Locale.ROOT);
            int semicolon = mediaType.indexOf(';');
            if (semicolon >= 0) {
                mediaType = mediaType.substring(0, semicolon).trim();
            }
            if ("application/json".equals(mediaType) || mediaType.endsWith("+json")) {
                selectedType = "json";
                selectedMedia = media;
                break;
            }
            if (selectedMedia == null
                    && ("application/x-www-form-urlencoded".equals(mediaType)
                    || "multipart/form-data".equals(mediaType))) {
                selectedType = "formData";
                selectedMedia = media;
            }
        }
        if (selectedMedia == null) {
            return null;
        }
        Map<String, Object> schema = asMap(selectedMedia.get("schema"));
        String example = exampleJson(selectedMedia.get("example"));
        if (example == null && schema != null) {
            example = exampleJson(schema.get("example"));
        }
        return new ExtractBody(bodyFromSchema(schema, selectedType, example, usedMcp));
    }

    private RequestBodyInput bodyFromSchema(
            Map<String, Object> schema, String type, String example, Set<String> usedMcp) {
        if (schema == null) {
            return new RequestBodyInput(type, List.of(), example);
        }
        Map<String, Object> properties = asMap(schema.get("properties"));
        Set<String> required = stringSet(schema.get("required"));
        List<ParamInput> params = new ArrayList<>();
        if (properties != null) {
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                Map<String, Object> prop = asMap(entry.getValue());
                String propType = typeOfSchema(prop, null, "formData".equals(type));
                params.add(normalParam(
                        entry.getKey(), prop == null ? null : textOrNull(prop.get("description")),
                        required.contains(entry.getKey()), propType, usedMcp));
            }
        }
        return new RequestBodyInput(type, List.copyOf(params), example);
    }

    private ParamInput normalParam(
            String originName, String description, boolean required, String type, Set<String> usedMcp) {
        String origin = originName.length() > 100 ? originName.substring(0, 100) : originName;
        String mcpName = uniqueMcpName(originName, usedMcp);
        return new ParamInput(
                origin, mcpName, type, required, false, null,
                description == null || description.isBlank() ? "导入参数：" + origin : description,
                true, null);
    }

    private ParamInput swaggerParamToInput(Map<String, Object> param, Set<String> usedMcp) {
        String name = str(param.get("name"));
        boolean blob = "file".equalsIgnoreCase(str(param.get("type")))
                || "binary".equalsIgnoreCase(str(param.get("format")));
        String type = blob ? "BLOB_BASE64" : typeOfSchema(null, param, true);
        return normalParam(
                name, str(param.get("description")), Boolean.TRUE.equals(param.get("required")),
                type, usedMcp);
    }

    private record ExtractResponse(ToolResponseInput response, boolean hasBody) {
    }

    private ExtractResponse extractResponses(Map<String, Object> operation) {
        Map<String, Object> responses = asMap(operation.get("responses"));
        ResponseSpecInput success = null;
        ResponseSpecInput failure = null;
        boolean hasBody = false;
        if (responses != null) {
            for (Map.Entry<String, Object> entry : responses.entrySet()) {
                String status = entry.getKey();
                Map<String, Object> response = asMap(entry.getValue());
                boolean isSuccess = status.startsWith("2");
                boolean isFailure = status.matches("[45].*");
                if (!isSuccess && !isFailure) {
                    if ("default".equals(status)) {
                        isFailure = true;
                    } else {
                        continue;
                    }
                }
                ResponseBody responseBody = responseBody(response);
                hasBody |= responseBody.hasBody();
                if (isSuccess && success == null) {
                    success = responseBody.spec();
                } else if (isFailure && failure == null) {
                    failure = responseBody.spec();
                }
            }
        }
        if (success == null) {
            success = new ResponseSpecInput("json", null, null);
        }
        return new ExtractResponse(new ToolResponseInput(success, failure), hasBody);
    }

    private record ResponseBody(ResponseSpecInput spec, boolean hasBody) {
    }

    private ResponseBody responseBody(Map<String, Object> response) {
        if (response == null) {
            return new ResponseBody(new ResponseSpecInput("json", null, null), false);
        }
        Map<String, Object> content = asMap(response.get("content"));
        if (content != null && !content.isEmpty()) {
            for (Map.Entry<String, Object> mediaEntry : content.entrySet()) {
                Map<String, Object> media = asMap(mediaEntry.getValue());
                String type = responseType(mediaEntry.getKey());
                String example = media == null ? null : exampleForType(type, media.get("example"));
                if (example == null && media != null) {
                    Map<String, Object> schema = asMap(media.get("schema"));
                    if (schema != null) {
                        example = exampleForType(type, schema.get("example"));
                    }
                }
                return new ResponseBody(
                        new ResponseSpecInput(type, example, "blob".equals(type) ? "base64" : null), true);
            }
        }
        Map<String, Object> schema = asMap(response.get("schema"));
        if (schema != null || response.get("examples") != null) {
            String type = schema != null
                    && ("binary".equalsIgnoreCase(str(schema.get("format")))
                    || "file".equalsIgnoreCase(str(schema.get("type")))) ? "blob" : "json";
            String example = null;
            Map<String, Object> examples = asMap(response.get("examples"));
            if (examples != null && !examples.isEmpty()) {
                example = exampleJson(examples.values().iterator().next());
            }
            if (example == null && schema != null) {
                example = exampleJson(schema.get("example"));
            }
            return new ResponseBody(
                    new ResponseSpecInput(type, example, "blob".equals(type) ? "base64" : null), true);
        }
        return new ResponseBody(new ResponseSpecInput("json", null, null), false);
    }

    private static String responseType(String mediaType) {
        String type = mediaType == null ? "" : mediaType.toLowerCase(Locale.ROOT);
        int semicolon = type.indexOf(';');
        if (semicolon >= 0) {
            type = type.substring(0, semicolon).trim();
        }
        return switch (type) {
            case "application/json", "application/problem+json" -> "json";
            case "application/xml", "text/xml" -> "xml";
            case "text/html" -> "html";
            case "text/plain" -> "plainText";
            default -> type.endsWith("+json") ? "json" : "blob";
        };
    }

    private static String typeOfSchema(
            Map<String, Object> schema, Map<String, Object> swaggerParam, boolean allowBlob) {
        if (swaggerParam != null) {
            String type = str(swaggerParam.get("type"));
            String format = str(swaggerParam.get("format"));
            if (allowBlob && ("file".equalsIgnoreCase(type) || "binary".equalsIgnoreCase(format))) {
                return "BLOB_BASE64";
            }
            return mapPrimitiveType(type);
        }
        if (schema == null) {
            return "string";
        }
        String format = str(schema.get("format"));
        if (allowBlob && "binary".equalsIgnoreCase(format)) {
            return "BLOB_BASE64";
        }
        String type = rawType(schema.get("type"));
        if (type == null && schema.get("$ref") != null) {
            type = "object";
        }
        if (type == null && schema.get("properties") != null) {
            type = "object";
        }
        return mapPrimitiveType(type);
    }

    private static String mapPrimitiveType(String type) {
        if (type == null) {
            return "string";
        }
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "array" -> "string[]";
            case "integer", "number" -> "number";
            case "boolean" -> "boolean";
            case "object" -> "object";
            default -> "string";
        };
    }

    private static String rawType(Object raw) {
        if (raw instanceof String string) {
            return string;
        }
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String string && !"null".equals(string)) {
                    return string;
                }
            }
        }
        return null;
    }

    private static List<Map<String, Object>> mergeParameters(
            List<Map<String, Object>> pathLevel, List<Map<String, Object>> operationLevel) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (List<Map<String, Object>> source : List.of(pathLevel, operationLevel)) {
            for (Map<String, Object> param : source) {
                if (param == null) {
                    continue;
                }
                String key = str(param.get("name")) + "\n" + str(param.get("in"));
                merged.put(key, param);
            }
        }
        return new ArrayList<>(merged.values());
    }

    private static String detectVersion(Map<String, Object> root) {
        Object swagger = root.get("swagger");
        Object openapi = root.get("openapi");
        String detected = swagger != null ? String.valueOf(swagger) : openapi != null ? String.valueOf(openapi) : null;
        if (detected == null) {
            throw validation("file", "无法识别为 OpenAPI 3.x / Swagger 2.0");
        }
        String normalized = detected.trim();
        if (swagger != null && "2.0".equals(normalized)) {
            return "2.0";
        }
        if (openapi != null && (normalized.equals("3.0") || normalized.startsWith("3.0."))) {
            return "3.0";
        }
        if (openapi != null && (normalized.equals("3.1") || normalized.startsWith("3.1."))) {
            return "3.1";
        }
        throw new BizException(
                ErrorCode.VALIDATION_ERROR,
                "不支持的 OpenAPI/Swagger 版本: " + normalized,
                ValidationErrors.data(List.of(new ValidationError("file", "不支持的 OpenAPI/Swagger 版本: " + normalized))));
    }

    private static String uniqueName(String raw, String candidateId, Set<String> used) {
        String base = raw == null ? "" : raw.replaceAll("[^A-Za-z0-9_.-]", "_").replaceAll("^_+|_+$", "");
        if (base.isEmpty()) {
            base = "tool_" + candidateId;
        }
        if (base.length() > 128) {
            base = base.substring(0, 128);
        }
        String candidate = base;
        int suffix = 2;
        while (!used.add(candidate.toLowerCase(Locale.ROOT))) {
            String suffixText = "_" + suffix++;
            int room = Math.max(1, 128 - suffixText.length());
            String prefix = base.length() > room ? base.substring(0, room) : base;
            candidate = prefix + suffixText;
        }
        return candidate;
    }

    private static String uniqueMcpName(String raw, Set<String> used) {
        String base = raw == null ? "" : raw.trim().replaceAll("[^A-Za-z0-9_]", "_");
        if (base.isEmpty()) {
            base = "param";
        }
        if (!(Character.isLetter(base.charAt(0)) || base.charAt(0) == '_')) {
            base = "_" + base;
        }
        if (base.length() > 64) {
            base = base.substring(0, 64);
        }
        String candidate = base;
        int suffix = 2;
        while (!used.add(candidate)) {
            String suffixText = "_" + suffix++;
            int room = Math.max(1, 64 - suffixText.length());
            String prefix = base.length() > room ? base.substring(0, room) : base;
            candidate = prefix + suffixText;
        }
        return candidate;
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String exampleJson(Object example) {
        if (example == null) {
            return null;
        }
        try {
            if (example instanceof String string) {
                JSON.readTree(string);
                return string;
            }
            return JSON.writeValueAsString(example);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String exampleForType(String type, Object example) {
        if ("json".equals(type)) {
            return exampleJson(example);
        }
        if (example == null) {
            return null;
        }
        if (example instanceof String string) {
            return string.isBlank() ? null : string;
        }
        return exampleJson(example);
    }

    private static Set<String> stringSet(Object raw) {
        Set<String> set = new HashSet<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String string) {
                    set.add(string);
                }
            }
        }
        return set;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return null;
    }

    private static Map<String, Object> asMap(Object value) {
        return castMap(value);
    }

    private static List<Map<String, Object>> asMapList(Object value) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> map = asMap(item);
                if (map != null) {
                    result.add(map);
                }
            }
        }
        return result;
    }

    private static List<Object> asList(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        return null;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String textOrNull(Object value) {
        return value instanceof String string && !string.isBlank() ? string : null;
    }

    private static BizException validation(String field, String message) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                message,
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }
}
