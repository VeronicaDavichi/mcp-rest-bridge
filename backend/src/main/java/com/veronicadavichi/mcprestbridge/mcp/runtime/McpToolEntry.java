package com.veronicadavichi.mcprestbridge.mcp.runtime;

import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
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
