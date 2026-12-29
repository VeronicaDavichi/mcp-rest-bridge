package com.veronicadavichi.mcprestbridge.mcp.runtime;

import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol.Era;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * Execution port for {@code tools/call}. 007 provides the real HTTP call chain
 * (validation, upstream request, content mapping, audit); 006 only routes to it.
 */
public interface McpToolExecutor {

    /**
     * Executes a visible, enabled tool. Validation and upstream failures are
     * returned as {@code isError:true} results, never as protocol errors.
     */
    Map<String, Object> call(
            Principal principal,
            TenantMcpBundle bundle,
            McpToolEntry entry,
            JsonNode arguments,
            JsonNode requestId,
            String effectiveVersion,
            Era era);
}
