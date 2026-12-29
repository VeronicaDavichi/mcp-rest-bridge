package com.veronicadavichi.mcprestbridge.mcp.admin;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.BatchResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.DeleteResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ToolDeleteResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.ToolUpsertResult;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpViews.UpsertResult;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpRpcException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Independent {@code POST /admin/mcp} endpoint (011 AD1/AD2/AD4/AD16).
 * Stateless form-3 only, version {@code 2026-07-28} only, third credential
 * ({@code agt_}) only. Business errors are {@code isError:true} with a JSON
 * text payload; protocol failures are JSON-RPC errors. Shared MCP transport
 * code (data plane) is intentionally not reused.
 */
@RestController
public class AdminMcpController {

    private static final Logger log = LoggerFactory.getLogger(AdminMcpController.class);
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
    private static final Set<String> KNOWN_TOOLS = Set.copyOf(AdminMcpTools.names());
    private static final String EMPTY_DIGEST = sha256Hex("{}");

    private final AdminMcpToolService toolService;
    private final AdminMcpAuditService auditService;
    private final AdminMcpRateLimiter rateLimiter;

    public AdminMcpController(
            AdminMcpToolService toolService,
            AdminMcpAuditService auditService,
            AdminMcpRateLimiter rateLimiter) {
        this.toolService = toolService;
        this.auditService = auditService;
        this.rateLimiter = rateLimiter;
    }

    @RequestMapping("/admin/mcp")
    public void handle(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.setHeader("Allow", "POST");
            response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        JsonNode idForError = null;
        AuditContext ctx = null;
        try {
            Principal principal = AuthContext.current();
            if (principal != null
                    && ("AGENT".equals(principal.source()) || "DEV".equals(principal.source()))) {
                ctx = new AuditContext(principal);
            }
            if (!acceptsBoth(request)) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400,
                        "Accept must include both application/json and text/event-stream");
            }
            JsonNode body = readBody(request);
            idForError = body.has("id") ? body.get("id") : null;
            if (!body.isObject()) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400,
                        "Batch requests are not supported; send a single JSON-RPC message");
            }
            JsonNode methodNode = body.get("method");
            if (methodNode == null || !methodNode.isString() || methodNode.asString().isBlank()) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400,
                        "Invalid Request: method must be a non-empty string");
            }
            String rpcMethod = methodNode.asString();
            if (ctx == null) {
                throw new McpRpcException(McpProtocol.UNAUTHORIZED, 401, "Unauthorized");
            }
            JsonNode meta = resolveMeta(body);
            ctx.clientInfo = clientInfoOf(meta);
            ctx.fillCall(body, rpcMethod);
            validateEnvelope(request, body, rpcMethod, meta);
            JsonNode rawParams = body.get("params");
            if (rawParams != null && !rawParams.isNull() && !rawParams.isObject()) {
                throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                        "Invalid params: expected an object");
            }
            if (!body.has("id")) {
                recordAudit(ctx, "OK", null);
                response.setStatus(HttpServletResponse.SC_ACCEPTED);
                return;
            }
            if (McpProtocol.METHOD_SERVER_DISCOVER.equals(rpcMethod)) {
                recordAudit(ctx, "OK", null);
                writeJson(response, 200, rpcResponse(idForError, discoverResult()));
                return;
            }
            if (McpProtocol.METHOD_TOOLS_LIST.equals(rpcMethod)) {
                recordAudit(ctx, "OK", null);
                writeJson(response, 200, rpcResponse(idForError, toolsListResult()));
                return;
            }
            if (!McpProtocol.METHOD_TOOLS_CALL.equals(rpcMethod)) {
                throw new McpRpcException(McpProtocol.METHOD_NOT_FOUND, 404,
                        "Method not found: " + LogSanitizer.sanitize(rpcMethod));
            }
            JsonNode params = body.get("params");
            if (params == null || !params.isObject()) {
                throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                        "Invalid params: expected an object");
            }
            JsonNode nameNode = params.get("name");
            if (nameNode == null || !nameNode.isString() || nameNode.asString().isBlank()) {
                throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                        "Invalid params: name must be a non-empty string");
            }
            String name = nameNode.asString();
            JsonNode arguments = params.get("arguments");
            if (arguments != null && !arguments.isNull() && !arguments.isObject()) {
                throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                        "Invalid params: arguments must be an object");
            }
            if (!KNOWN_TOOLS.contains(name)) {
                throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                        "Unknown tool: " + LogSanitizer.sanitize(name));
            }
            if (ctx.tokenId > 0) {
                AdminMcpRateLimiter.Decision decision = rateLimiter.check(ctx.tokenId, name);
                if (decision.limited()) {
                    LinkedHashMap<String, Object> error = new LinkedHashMap<>();
                    error.put("code", ErrorCode.TOO_MANY_REQUESTS.code());
                    error.put("message", "rate limited");
                    error.put("retryAfterMs", decision.retryAfterMs());
                    error.put("data", Map.of("retryAfterMs", decision.retryAfterMs()));
                    recordAudit(ctx, "REJECTED", ErrorCode.TOO_MANY_REQUESTS.code());
                    writeJson(response, 200, rpcResponse(idForError, toolResult(error, true)));
                    return;
                }
            }
            try {
                Object data = toolService.dispatch(name, arguments, principal);
                boolean isError = data instanceof BatchResult batch && !batch.failed().isEmpty();
                ctx.applySuccess(name, data);
                recordAudit(ctx, isError ? "REJECTED" : "OK",
                        isError ? firstFailureCode(data) : null);
                writeJson(response, 200, rpcResponse(idForError, toolResult(data, isError)));
            } catch (BizException ex) {
                recordAudit(ctx, "REJECTED", ex.errorCode().code());
                writeJson(response, 200,
                        rpcResponse(idForError, toolResult(businessError(ex), true)));
            }
        } catch (McpRpcException ex) {
            if (ctx != null) {
                recordAudit(ctx, "REJECTED", null);
            }
            writeError(response, idForError, ex);
        } catch (RuntimeException ex) {
            log.error("Unexpected admin MCP failure", ex);
            if (ctx != null) {
                recordAudit(ctx, "ERROR", ErrorCode.INTERNAL_ERROR.code());
            }
            writeError(response, idForError, new McpRpcException(
                    McpProtocol.INTERNAL_ERROR, 500, "Internal error"));
        }
    }

    // ---- envelope validation (same as 006 M12/M14) ---------------------------

    private static JsonNode resolveMeta(JsonNode body) {
        JsonNode meta = body.get("_meta");
        if (meta == null || !meta.isObject()) {
            meta = body.path("params").get("_meta");
        }
        return meta == null || !meta.isObject() ? null : meta;
    }

    private static void validateEnvelope(
            HttpServletRequest request, JsonNode body, String rpcMethod, JsonNode meta) {
        if (meta == null) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                    "Invalid params: _meta is required");
        }
        JsonNode metaVersion = meta.get(McpProtocol.META_PROTOCOL_VERSION);
        JsonNode clientCapabilities = meta.get(McpProtocol.META_CLIENT_CAPABILITIES);
        if (metaVersion == null || !metaVersion.isString() || metaVersion.asString().isBlank()
                || clientCapabilities == null || !clientCapabilities.isObject()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                    "Invalid params: _meta must contain protocolVersion and clientCapabilities");
        }
        String declaredVersion = metaVersion.asString();
        String headerVersion = header(request, "MCP-Protocol-Version");
        if (headerVersion == null
                || !McpProtocol.decodeHeaderValue(headerVersion).equals(declaredVersion)) {
            throw new McpRpcException(McpProtocol.HEADER_MISMATCH, 400,
                    "MCP-Protocol-Version header is missing or does not match _meta");
        }
        String headerMethod = header(request, "Mcp-Method");
        if (headerMethod == null
                || !McpProtocol.decodeHeaderValue(headerMethod).equals(rpcMethod)) {
            throw new McpRpcException(McpProtocol.HEADER_MISMATCH, 400,
                    "Mcp-Method header is missing or does not match the request method");
        }
        if (McpProtocol.METHOD_TOOLS_CALL.equals(rpcMethod)) {
            JsonNode nameNode = body.path("params").path("name");
            String expectedName = nameNode.isString() ? nameNode.asString() : null;
            String headerName = header(request, "Mcp-Name");
            if (expectedName == null || headerName == null
                    || !McpProtocol.decodeHeaderValue(headerName).equals(expectedName)) {
                throw new McpRpcException(McpProtocol.HEADER_MISMATCH, 400,
                        "Mcp-Name header is missing or does not match params.name");
            }
        }
        if (!AdminMcpTools.VERSION.equals(declaredVersion)) {
            LinkedHashMap<String, Object> data = new LinkedHashMap<>();
            data.put("supported", List.of(AdminMcpTools.VERSION));
            throw new McpRpcException(McpProtocol.UNSUPPORTED_PROTOCOL_VERSION, 400,
                    "Unsupported protocol version: " + declaredVersion, data);
        }
    }

    private static String clientInfoOf(JsonNode meta) {
        if (meta == null) {
            return null;
        }
        JsonNode info = meta.get(McpProtocol.META_CLIENT_INFO);
        if (info == null || !info.isObject()) {
            return null;
        }
        JsonNode nameNode = info.get("name");
        JsonNode versionNode = info.get("version");
        String name = nameNode != null && nameNode.isString() ? nameNode.asString().trim() : "";
        String version = versionNode != null && versionNode.isString()
                ? versionNode.asString().trim() : "";
        if (name.isEmpty()) {
            return null;
        }
        String value = version.isEmpty() ? name : name + "/" + version;
        return value.length() > 200 ? value.substring(0, 200) : value;
    }

    // ---- results --------------------------------------------------------------

    private static Map<String, Object> discoverResult() {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("supportedVersions", List.of(AdminMcpTools.VERSION));
        result.put("capabilities", Map.of("tools", Map.of()));
        result.put("instructions", AdminMcpTools.INSTRUCTIONS);
        result.put("ttlMs", McpProtocol.TTL_MS);
        result.put("cacheScope", McpProtocol.CACHE_SCOPE);
        result.put("resultType", "complete");
        return result;
    }

    private static Map<String, Object> toolsListResult() {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("tools", AdminMcpTools.definitions());
        result.put("ttlMs", McpProtocol.TTL_MS);
        result.put("cacheScope", McpProtocol.CACHE_SCOPE);
        result.put("resultType", "complete");
        return result;
    }

    private static Map<String, Object> toolResult(Object data, boolean isError) {
        String text;
        try {
            text = JSON.writeValueAsString(data);
        } catch (RuntimeException ex) {
            text = "{}";
        }
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(Map.of("type", "text", "text", text)));
        result.put("isError", isError);
        result.put("resultType", "complete");
        return result;
    }

    private static Map<String, Object> businessError(BizException ex) {
        LinkedHashMap<String, Object> error = new LinkedHashMap<>();
        error.put("code", ex.errorCode().code());
        error.put("message", ex.getMessage());
        if (ex.data() != null) {
            error.put("data", ex.data());
        }
        return error;
    }

    private static Integer firstFailureCode(Object data) {
        if (data instanceof BatchResult batch && !batch.failed().isEmpty()) {
            return batch.failed().get(0).code();
        }
        return null;
    }

    private static ObjectNode rpcResponse(JsonNode id, Object result) {
        ObjectNode out = NODES.objectNode();
        out.put("jsonrpc", "2.0");
        out.set("id", id == null ? NODES.nullNode() : id);
        out.set("result", JSON.valueToTree(result));
        return out;
    }

    // ---- wire helpers ---------------------------------------------------------

    private static JsonNode readBody(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400, "Request body is too large");
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.isBlank()) {
            throw new McpRpcException(McpProtocol.PARSE_ERROR, 400, "Parse error: empty body");
        }
        try {
            return JSON.readTree(text);
        } catch (RuntimeException ex) {
            throw new McpRpcException(McpProtocol.PARSE_ERROR, 400, "Parse error: invalid JSON");
        }
    }

    private static boolean acceptsBoth(HttpServletRequest request) {
        String accept = String.join(",", Collections.list(request.getHeaders("Accept")))
                .toLowerCase(Locale.ROOT);
        return accept.contains("application/json") && accept.contains("text/event-stream");
    }

    private static String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void writeJson(HttpServletResponse response, int status, JsonNode body)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json; charset=utf-8");
        response.getWriter().write(JSON.writeValueAsString(body));
    }

    private static void writeError(HttpServletResponse response, JsonNode id, McpRpcException ex)
            throws IOException {
        LinkedHashMap<String, Object> error = new LinkedHashMap<>();
        error.put("code", ex.rpcCode());
        error.put("message", ex.getMessage());
        if (ex.data() != null) {
            error.put("data", ex.data());
        }
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("error", error);
        response.setStatus(ex.httpStatus());
        response.setContentType("application/json; charset=utf-8");
        response.getWriter().write(JSON.writeValueAsString(body));
    }

    // ---- audit context --------------------------------------------------------

    private void recordAudit(AuditContext ctx, String result, Integer errorCode) {
        auditService.record(ctx.tenantId, ctx.tokenId, ctx.toolName, ctx.targetType, ctx.targetId,
                ctx.action, result, errorCode, ctx.digest, ctx.clientInfo);
    }

    private static String canonicalDigest(JsonNode arguments) {
        JsonNode node = arguments == null || arguments.isNull() ? NODES.objectNode() : arguments;
        return sha256Hex(JSON.writeValueAsString(canonicalize(node)));
    }

    private static JsonNode canonicalize(JsonNode node) {
        if (node == null) {
            return NODES.objectNode();
        }
        if (node.isObject()) {
            List<String> names = new ArrayList<>();
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                names.add(field.getKey());
            }
            Collections.sort(names);
            ObjectNode out = NODES.objectNode();
            for (String name : names) {
                out.set(name, canonicalize(node.get(name)));
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = NODES.arrayNode();
            for (JsonNode item : node) {
                out.add(canonicalize(item));
            }
            return out;
        }
        return node;
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xf, 16));
                hex.append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private static Long safeId(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            long value;
            if (node.isIntegralNumber()) {
                value = node.asLong();
            } else if (node.isString()) {
                value = Long.parseLong(node.asString().trim());
            } else {
                return null;
            }
            return value > 0 ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static final class AuditContext {
        private final long tenantId;
        private final long tokenId;
        private String toolName = "unknown";
        private String action = "READ";
        private String targetType;
        private Long targetId;
        private String digest = EMPTY_DIGEST;
        private String clientInfo;

        private AuditContext(Principal principal) {
            this.tenantId = principal.tenantId();
            this.tokenId = principal.tokenId() == null ? 0L : principal.tokenId();
        }

        private void fillCall(JsonNode body, String rpcMethod) {
            JsonNode params = body.get("params");
            if (!McpProtocol.METHOD_TOOLS_CALL.equals(rpcMethod)) {
                toolName = rpcMethod;
                return;
            }
            JsonNode nameNode = params != null && params.isObject() ? params.get("name") : null;
            if (nameNode != null && nameNode.isString() && !nameNode.asString().isBlank()) {
                toolName = nameNode.asString();
            } else {
                toolName = rpcMethod;
            }
            JsonNode arguments = params != null && params.isObject() ? params.get("arguments") : null;
            digest = canonicalDigest(arguments);
            if (arguments != null && arguments.isObject()) {
                switch (toolName) {
                    case AdminMcpTools.SERVICE_GET, AdminMcpTools.SERVICE_DELETE -> {
                        targetType = "SERVICE";
                        targetId = safeId(arguments.get("serviceId"));
                    }
                    case AdminMcpTools.SERVICE_UPSERT -> targetType = "SERVICE";
                    case AdminMcpTools.TOOL_LIST -> {
                        Long id = safeId(arguments.get("serviceId"));
                        if (id != null) {
                            targetType = "SERVICE";
                            targetId = id;
                        }
                    }
                    case AdminMcpTools.TOOL_UPSERT -> targetType = "TOOL";
                    case AdminMcpTools.TOOL_BATCH_UPSERT -> {
                        targetType = "SERVICE";
                        targetId = safeId(arguments.get("serviceId"));
                    }
                    case AdminMcpTools.TOOL_DELETE, AdminMcpTools.TOOL_TEST -> {
                        targetType = "TOOL";
                        targetId = safeId(arguments.get("toolId"));
                    }
                    default -> {
                    }
                }
            }
            if (KNOWN_TOOLS.contains(toolName)) {
                action = AdminMcpTools.defaultAction(toolName);
            }
        }

        private void applySuccess(String tool, Object data) {
            switch (tool) {
                case AdminMcpTools.SERVICE_UPSERT -> {
                    if (data instanceof UpsertResult upsert) {
                        targetType = "SERVICE";
                        targetId = upsert.id();
                        action = upsert.created() ? "CREATE" : "UPDATE";
                    }
                }
                case AdminMcpTools.SERVICE_DELETE -> {
                    if (data instanceof DeleteResult deleted) {
                        targetType = "SERVICE";
                        targetId = deleted.serviceId();
                    }
                }
                case AdminMcpTools.TOOL_UPSERT -> {
                    if (data instanceof ToolUpsertResult upsert) {
                        targetType = "TOOL";
                        targetId = upsert.id();
                        action = upsert.created() ? "CREATE" : "UPDATE";
                    }
                }
                case AdminMcpTools.TOOL_BATCH_UPSERT -> {
                    if (data instanceof BatchResult batch) {
                        action = batch.created() > 0 && batch.updated() == 0 ? "CREATE" : "UPDATE";
                    }
                }
                case AdminMcpTools.TOOL_DELETE -> {
                    if (data instanceof ToolDeleteResult deleted) {
                        targetType = "TOOL";
                        targetId = deleted.toolId();
                    }
                }
                default -> {
                }
            }
        }
    }
}
