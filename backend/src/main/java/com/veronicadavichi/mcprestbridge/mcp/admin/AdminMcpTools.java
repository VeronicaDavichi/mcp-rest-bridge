package com.veronicadavichi.mcprestbridge.mcp.admin;

import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The fixed ten-tool contract of {@code POST /admin/mcp} (AD2/AD3, AD7~AD14).
 * Definitions are static: the admin capability never changes with tenant data.
 */
public final class AdminMcpTools {

    public static final String SERVICE_LIST = "service.list";
    public static final String SERVICE_GET = "service.get";
    public static final String SERVICE_UPSERT = "service.upsert";
    public static final String SERVICE_DELETE = "service.delete";
    public static final String TOOL_LIST = "tool.list";
    public static final String TOOL_UPSERT = "tool.upsert";
    public static final String TOOL_BATCH_UPSERT = "tool.batchUpsert";
    public static final String TOOL_DELETE = "tool.delete";
    public static final String TOOL_TEST = "tool.test";
    public static final String SCHEMA_DESCRIBE = "schema.describe";

    public static final String VERSION = McpProtocol.FORM3_VERSION;
    public static final String INSTRUCTIONS =
            "Admin MCP for coding agents. Services and tools are managed as drafts: new objects are "
                    + "created disabled and updates keep the existing enabled flag. Service authParams and "
                    + "tool fixed values are off-limits (40003), and only disabled objects can be deleted. "
                    + "Call schema.describe first to inspect every required field and hard rule.";

    private static final List<String> NAMES = List.of(
            SERVICE_LIST, SERVICE_GET, SERVICE_UPSERT, SERVICE_DELETE,
            TOOL_LIST, TOOL_UPSERT, TOOL_BATCH_UPSERT, TOOL_DELETE, TOOL_TEST, SCHEMA_DESCRIBE);

    private static final Map<String, Map<String, Object>> DEFINITIONS = buildDefinitions();

    private AdminMcpTools() {
    }

    public static List<String> names() {
        return NAMES;
    }

    public static List<Map<String, Object>> definitions() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (String name : NAMES) {
            list.add(DEFINITIONS.get(name));
        }
        return List.copyOf(list);
    }

    public static Map<String, Object> definition(String name) {
        return DEFINITIONS.get(name);
    }

    /** Rate-limit class of a tool, or null when the call is not rate-limited. */
    public static String rateClass(String tool) {
        if (tool == null) {
            return null;
        }
        return switch (tool) {
            case SERVICE_UPSERT, SERVICE_DELETE, TOOL_UPSERT, TOOL_BATCH_UPSERT, TOOL_DELETE -> "write";
            case TOOL_TEST -> "test";
            case SERVICE_LIST, SERVICE_GET, TOOL_LIST, SCHEMA_DESCRIBE -> "read";
            default -> null;
        };
    }

    public static String defaultAction(String tool) {
        if (tool == null) {
            return "READ";
        }
        return switch (tool) {
            case SERVICE_UPSERT, TOOL_UPSERT, TOOL_BATCH_UPSERT -> "UPDATE";
            case SERVICE_DELETE, TOOL_DELETE -> "DELETE";
            case TOOL_TEST -> "TEST";
            default -> "READ";
        };
    }

    public static Map<String, Object> notes() {
        LinkedHashMap<String, Object> notes = new LinkedHashMap<>();
        notes.put("version", VERSION);
        notes.put("drafts", "新建对象 enabled=false；更新保留原 enabled；入参带 enabled 一律 40001");
        notes.put("credentials", "service.upsert 传 authParams、工具参数带非空 value 均 40003；"
                + "所有读出都不返回 authParams / 固定值");
        notes.put("delete", "仅 enabled=false 可删；不存在/已删返回 deleted=false；"
                + "服务下存在 enabled=true 工具时 service.delete 返回 40003");
        notes.put("expectedVersion", "可选；不匹配返回 40901 与 current；不传则后写覆盖");
        notes.put("ids", "ID 返回字符串，入参可传字符串或整数；翻页 pageSize 1..100 默认 20");
        notes.put("batch", "tool.batchUpsert 单次最多 50 条，逐项独立事务；响应 failed[] 非空时 isError=true");
        notes.put("rateLimit", "写 60/min、读 300/min、tool.test 20/min（按 agent token）；"
                + "超限 42901 并带 retryAfterMs");
        notes.put("errors", "业务错误 isError=true，content[0].text 为 {code,message,data?} 的 JSON 字符串；"
                + "协议错误走 JSON-RPC error");
        return notes;
    }

    private static Map<String, Map<String, Object>> buildDefinitions() {
        LinkedHashMap<String, Map<String, Object>> defs = new LinkedHashMap<>();
        defs.put(SERVICE_LIST, definition(SERVICE_LIST,
                "列出租户内服务（支持名称/描述模糊搜索，分页）。",
                object(props(
                        "keyword", string("名称或描述关键字"),
                        "page", integer("页码，从 1 开始，默认 1"),
                        "pageSize", integer("每页条数 1..100，默认 20")), List.of())));
        defs.put(SERVICE_GET, definition(SERVICE_GET,
                "读取单个服务及其全部工具引用（不含 authParams / 固定值）。",
                object(props("serviceId", id("服务 ID")), List.of("serviceId"))));
        defs.put(SERVICE_UPSERT, definition(SERVICE_UPSERT,
                "按服务名幂等建/改服务（草稿）。新建 enabled=false；更新保留 enabled 与 authParams。",
                object(props(
                        "name", string("服务名（1..100）"),
                        "shortName", string("简称（最多 8 个半角单位）"),
                        "urlPrefix", string("上游 URL 前缀（http/https，须通过 SSRF 校验）"),
                        "description", string("描述（最多 500）"),
                        "tagIds", array(string("标签 ID"), "标签 ID 数组"),
                        "expectedVersion", integer("可选乐观锁版本；不匹配 40901")),
                        List.of("name", "shortName", "urlPrefix"))));
        defs.put(SERVICE_DELETE, definition(SERVICE_DELETE,
                "软删草稿服务及其下全部工具；服务下存在已上架工具时 40003。不存在/已删返回 deleted=false。",
                object(props(
                        "serviceId", id("服务 ID"),
                        "expectedVersion", integer("可选乐观锁版本")), List.of("serviceId"))));
        defs.put(TOOL_LIST, definition(TOOL_LIST,
                "列出工具（可按服务过滤，分页）。",
                object(props(
                        "serviceId", id("可选服务 ID"),
                        "page", integer("页码，从 1 开始，默认 1"),
                        "pageSize", integer("每页条数 1..100，默认 20")), List.of())));
        defs.put(TOOL_UPSERT, definition(TOOL_UPSERT,
                "按工具名幂等建/改工具（草稿）。入参为 005 ToolInput + expectedVersion；"
                        + "新建 enabled=false，更新保留 enabled；不得传 enabled 或参数固定值 value。",
                object(props(
                        "name", string("工具名（1..128，字母/数字/_-.）"),
                        "description", string("描述（最多 1000）"),
                        "httpMethod", enumString(List.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS"),
                                "HTTP 方法"),
                        "serviceId", id("所属服务 ID（必填）"),
                        "originPath", string("上游路径，以 / 开头，可含 {param} 占位符"),
                        "mcpPath", string("MCP 暴露路径；省略时等于 originPath，占位符集合须一致"),
                        "request", requestSchema(),
                        "response", responseSchema(),
                        "expectedVersion", integer("可选乐观锁版本；不匹配 40901")),
                        List.of("name", "httpMethod", "serviceId", "originPath", "request", "response"))));
        defs.put(TOOL_BATCH_UPSERT, definition(TOOL_BATCH_UPSERT,
                "批量 upsert 工具（1..50 条），逐项独立事务；某项失败不影响其它项，failed[] 非空时 isError=true。",
                object(props(
                        "serviceId", id("所属服务 ID（必填，所有工具同一服务）"),
                        "tools", array(toolDefinitionSchema(), "工具定义数组，最多 50 条")),
                        List.of("serviceId", "tools"))));
        defs.put(TOOL_DELETE, definition(TOOL_DELETE,
                "软删草稿工具；enabled=true 时 40003；不存在/已删返回 deleted=false。",
                object(props(
                        "toolId", id("工具 ID"),
                        "expectedVersion", integer("可选乐观锁版本")), List.of("toolId"))));
        defs.put(TOOL_TEST, definition(TOOL_TEST,
                "向工具上游发起一次真实请求（5s 超时，SSRF 复验，不生成产物），返回 "
                        + "{statusCode,durationMs,bodyPreview}；HTTP 4xx/5xx 仍 isError=false。",
                object(props(
                        "toolId", id("工具 ID"),
                        "arguments", freeObject("工具动态参数（与 tools/call 的 arguments 相同）")),
                        List.of("toolId"))));
        defs.put(SCHEMA_DESCRIBE, definition(SCHEMA_DESCRIBE,
                "返回本端点的 10 个工具定义（name/description/inputSchema）与硬规则说明，供 agent 发现字段。",
                object(props(), List.of())));
        return defs;
    }

    private static Map<String, Object> toolDefinitionSchema() {
        return object(props(
                "name", string("工具名（1..128，字母/数字/_-.）"),
                "description", string("描述"),
                "httpMethod", enumString(List.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS"),
                        "HTTP 方法"),
                "serviceId", id("所属服务 ID；可省略（使用顶层 serviceId），若提供必须一致"),
                "originPath", string("上游路径，以 / 开头，可含 {param} 占位符"),
                "mcpPath", string("MCP 暴露路径；省略时等于 originPath"),
                "request", requestSchema(),
                "response", responseSchema(),
                "expectedVersion", integer("可选乐观锁版本")),
                List.of("name", "httpMethod", "originPath", "request", "response"));
    }

    private static Map<String, Object> requestSchema() {
        Map<String, Object> blobConfig = object(props(
                "submitAs", enumString(List.of("multipart", "octet-stream"), "仅 BLOB 参数：提交方式，默认 multipart"),
                "fieldName", string("multipart 字段名（默认 originName）"),
                "fileName", string("文件名（默认 upload.bin）"),
                "contentType", string("内容类型")), List.of());
        Map<String, Object> param = object(props(
                "originName", string("上游参数名"),
                "mcpName", string("暴露给 MCP 的参数名"),
                "type", enumString(List.of("string", "string[]", "number", "boolean", "object",
                        "BLOB_URL", "BLOB_BASE64"), "参数类型"),
                "required", bool("是否必填（默认 false）"),
                "nonEmpty", bool("是否要求非空（仅 string/string[]）"),
                "description", string("参数说明（动态参数必填）"),
                "sensitive", bool("是否敏感（默认 true）"),
                "blobConfig", blobConfig), List.of("originName", "mcpName", "type"));
        Map<String, Object> requestBody = object(props(
                "type", enumString(List.of("none", "formData", "json"), "请求体类型"),
                "params", array(param, "请求体参数数组"),
                "example", string("JSON 示例（仅 type=json）")), List.of("type"));
        return object(props(
                "headers", array(param, "Header 参数数组"),
                "cookies", array(param, "Cookie 参数数组"),
                "queryParams", array(param, "Query 参数数组"),
                "requestBody", requestBody), List.of("requestBody"));
    }

    private static Map<String, Object> responseSchema() {
        Map<String, Object> spec = object(props(
                "type", enumString(List.of("json", "xml", "html", "plainText", "blob"), "响应内容类型"),
                "example", string("响应示例"),
                "mode", enumString(List.of("base64", "uri"), "仅 blob 类型：base64 或 uri")),
                List.of("type"));
        return object(props(
                "success", spec,
                "failure", spec), List.of("success"));
    }

    private static Map<String, Object> definition(String name, String description, Map<String, Object> schema) {
        LinkedHashMap<String, Object> def = new LinkedHashMap<>();
        def.put("name", name);
        def.put("description", description);
        def.put("inputSchema", schema);
        return def;
    }

    private static Map<String, Object> object(Map<String, Object> properties, List<String> required) {
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    private static Map<String, Object> freeObject(String description) {
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("description", description);
        schema.put("additionalProperties", true);
        return schema;
    }

    private static Map<String, Object> props(Object... pairs) {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private static Map<String, Object> array(Map<String, Object> items, String description) {
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "array");
        schema.put("description", description);
        schema.put("items", items);
        return schema;
    }

    private static Map<String, Object> string(String description) {
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "string");
        schema.put("description", description);
        return schema;
    }

    private static Map<String, Object> id(String description) {
        return string(description + "（返回为字符串，可传字符串或整数）");
    }

    private static Map<String, Object> integer(String description) {
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "integer");
        schema.put("description", description);
        return schema;
    }

    private static Map<String, Object> bool(String description) {
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "boolean");
        schema.put("description", description);
        return schema;
    }

    private static Map<String, Object> enumString(List<String> values, String description) {
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "string");
        schema.put("enum", values);
        schema.put("description", description);
        return schema;
    }
}
