package com.mcpbridge.mcp.runtime;

import com.mcpbridge.modules.service.entity.ServiceAuthParamEntity;
import com.mcpbridge.modules.service.entity.ServiceEntity;
import com.mcpbridge.modules.tool.entity.ToolEntity;
import java.util.List;
import java.util.Map;

/** One enabled, visible-eligible tool together with the snapshots needed at call time. */
public record McpToolEntry(
        ToolEntity tool,
        ServiceEntity service,
        List<ServiceAuthParamEntity> authParams,
        Map<String, Object> definition) {

    public String name() {
        return tool.getName();
    }

    public long serviceId() {
        return service.getId();
    }
}
