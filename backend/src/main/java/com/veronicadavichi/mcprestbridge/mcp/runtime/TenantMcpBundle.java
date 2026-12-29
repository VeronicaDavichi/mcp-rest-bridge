package com.veronicadavichi.mcprestbridge.mcp.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Snapshot of a tenant's enabled tools (RT1/RT3). Capabilities are computed
 * from the whole tenant tool set; token visibility only filters listings and
 * calls. Form-1 sessions keep this snapshot for their lifetime.
 */
public record TenantMcpBundle(
        long tenantId,
        List<McpToolEntry> tools,
        Map<String, McpToolEntry> byName) {

    public TenantMcpBundle {
        tools = List.copyOf(tools);
        byName = Map.copyOf(byName);
    }

    public static TenantMcpBundle empty(long tenantId) {
        return new TenantMcpBundle(tenantId, List.of(), Map.of());
    }

    public boolean empty() {
        return tools.isEmpty();
    }

    /** Capabilities advertised by the legacy (form 1/2) initialize response. */
    public Map<String, Object> capabilitiesLegacy() {
        LinkedHashMap<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("logging", Map.of());
        if (!tools.isEmpty()) {
            capabilities.put("tools", Map.of("listChanged", false));
        }
        return capabilities;
    }

    /** Capabilities advertised by modern server/discover: tools or {} only. */
    public Map<String, Object> capabilitiesModern() {
        if (tools.isEmpty()) {
            return Map.of();
        }
        return Map.of("tools", Map.of("listChanged", false));
    }

    public List<Map<String, Object>> definitions() {
        return tools.stream().map(McpToolEntry::definition).toList();
    }
}
