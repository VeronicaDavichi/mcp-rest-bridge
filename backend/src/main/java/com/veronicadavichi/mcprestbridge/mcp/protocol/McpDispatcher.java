package com.veronicadavichi.mcprestbridge.mcp.protocol;

import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol.Era;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpToolEntry;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpToolExecutor;
import com.veronicadavichi.mcprestbridge.mcp.runtime.TenantMcpBundle;
import com.veronicadavichi.mcprestbridge.modules.access.mapper.TokenServiceScopeMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Method dispatch for all three eras (M11~M18, 006 method matrix). Transport
 * and envelope validation stay in the controllers; this class only applies
 * method availability, capability shapes and tool visibility.
 */
@Service
public class McpDispatcher {

    private static final Logger log = LoggerFactory.getLogger(McpDispatcher.class);
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private final McpToolExecutor toolExecutor;
    private final TokenServiceScopeMapper scopeMapper;
    private final McpCancellationRegistry cancellationRegistry;

    public McpDispatcher(
            McpToolExecutor toolExecutor,
            TokenServiceScopeMapper scopeMapper,
            McpCancellationRegistry cancellationRegistry) {
        this.toolExecutor = toolExecutor;
        this.scopeMapper = scopeMapper;
        this.cancellationRegistry = cancellationRegistry;
    }

    /**
     * Returns the JSON-RPC response for requests, or null for notifications
     * (which the transport answers with 202 and no body).
     */
    public JsonNode dispatch(
            Era era,
            Principal principal,
            TenantMcpBundle bundle,
            String negotiatedVersion,
            String effectiveVersion,
            JsonNode message) {
        String method = message.path("method").asString();
        boolean isRequest = message.has("id");
        JsonNode id = message.get("id");
        if (!isRequest) {
            // All notifications are accepted and ignored. 006 only registers
            // cancellation; the in-flight effect lands with the 007 call chain.
            if (McpProtocol.METHOD_CANCELLED.equals(method) && era != Era.FORM3) {
                cancellationRegistry.cancel(
                        principal == null ? null : principal.tokenId(),
                        message.path("params").get("requestId"));
                log.debug("Cancellation notification recorded (in-flight effect lands with 007)");
            }
            return null;
        }
        Map<String, Object> result;
        if (era == Era.FORM3) {
            result = switch (method) {
                case McpProtocol.METHOD_SERVER_DISCOVER -> discoverResult(bundle);
                case McpProtocol.METHOD_TOOLS_LIST -> toolsList(bundle, principal, true);
                case McpProtocol.METHOD_TOOLS_CALL -> toolsCall(
                        bundle, principal, message, true, effectiveVersion, era);
                default -> throw methodNotFound(method, era);
            };
        } else {
            result = switch (method) {
                case McpProtocol.METHOD_INITIALIZE -> initializeResult(bundle, negotiatedVersion);
                case McpProtocol.METHOD_PING, McpProtocol.METHOD_LOGGING_SET_LEVEL -> Map.of();
                case McpProtocol.METHOD_TOOLS_LIST -> toolsList(bundle, principal, false);
                case McpProtocol.METHOD_TOOLS_CALL -> toolsCall(
                        bundle, principal, message, false, effectiveVersion, era);
                default -> throw methodNotFound(method, era);
            };
        }
        LinkedHashMap<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", result);
        return JSON.valueToTree(response);
    }

    public static Map<String, Object> initializeResult(TenantMcpBundle bundle, String negotiatedVersion) {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", negotiatedVersion);
        result.put("capabilities", bundle.capabilitiesLegacy());
        LinkedHashMap<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", McpProtocol.SERVER_NAME);
        serverInfo.put("version", McpProtocol.SERVER_VERSION);
        result.put("serverInfo", serverInfo);
        result.put("instructions", McpProtocol.INSTRUCTIONS);
        return result;
    }

    private static Map<String, Object> discoverResult(TenantMcpBundle bundle) {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("supportedVersions", McpProtocol.FORM3_VERSIONS);
        result.put("capabilities", bundle.capabilitiesModern());
        result.put("instructions", McpProtocol.INSTRUCTIONS);
        result.put("ttlMs", McpProtocol.TTL_MS);
        result.put("cacheScope", McpProtocol.CACHE_SCOPE);
        result.put("resultType", "complete");
        return result;
    }

    private Map<String, Object> toolsList(TenantMcpBundle bundle, Principal principal, boolean modern) {
        List<Map<String, Object>> tools = new ArrayList<>();
        for (McpToolEntry entry : visibleTools(bundle, principal)) {
            tools.add(entry.definition());
        }
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("tools", tools);
        if (modern) {
            result.put("ttlMs", McpProtocol.TTL_MS);
            result.put("cacheScope", McpProtocol.CACHE_SCOPE);
            result.put("resultType", "complete");
        }
        return result;
    }

    private Map<String, Object> toolsCall(
            TenantMcpBundle bundle,
            Principal principal,
            JsonNode message,
            boolean modern,
            String effectiveVersion,
            Era era) {
        JsonNode params = message.get("params");
        if (params == null || !params.isObject()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, modern ? 400 : 200,
                    "Invalid params: expected an object");
        }
        JsonNode nameNode = params.get("name");
        if (nameNode == null || !nameNode.isString() || nameNode.asString().isBlank()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, modern ? 400 : 200,
                    "Invalid params: name must be a non-empty string");
        }
        String name = nameNode.asString();
        McpToolEntry entry = bundle.byName().get(name);
        if (entry == null) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, modern ? 400 : 200,
                    "Unknown tool: " + name);
        }
        if (!visibleTools(bundle, principal).contains(entry)) {
            log.warn("tools/call rejected by token scope (tool={}, tokenId={})", name, principal.tokenId());
            throw new McpRpcException(McpProtocol.FORBIDDEN, 403, "Forbidden: tool is not in this api-key scope");
        }
        JsonNode arguments = params.get("arguments");
        Map<String, Object> result = toolExecutor.call(
                principal, bundle, entry, arguments, message.get("id"), effectiveVersion, era);
        LinkedHashMap<String, Object> shaped = new LinkedHashMap<>(result);
        if (modern) {
            shaped.putIfAbsent("resultType", "complete");
        }
        return shaped;
    }

    private List<McpToolEntry> visibleTools(TenantMcpBundle bundle, Principal principal) {
        if (principal == null || principal.tokenId() == null
                || !"WHITELIST".equals(principal.scopeMode())) {
            return bundle.tools();
        }
        List<Long> serviceIds = scopeMapper.selectServiceIds(principal.tenantId(), principal.tokenId());
        Set<Long> allowed = new LinkedHashSet<>(serviceIds);
        List<McpToolEntry> visible = new ArrayList<>();
        for (McpToolEntry entry : bundle.tools()) {
            if (allowed.contains(entry.serviceId())) {
                visible.add(entry);
            }
        }
        return visible;
    }

    private static McpRpcException methodNotFound(String method, Era era) {
        return new McpRpcException(
                McpProtocol.METHOD_NOT_FOUND,
                404,
                "Method not found: " + LogSanitizer.sanitize(method) + (era == Era.FORM3 ? "" : ""));
    }
}
