package com.veronicadavichi.mcprestbridge.mcp.runtime;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceAuthParamMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ParamInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestInput;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.mapper.ToolMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolViews;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Builds the per-tenant tool snapshot and {@code inputSchema} (RT1, RT4, RT6,
 * RT7, RT15). This is the listing half of 007; the call chain is added there.
 */
@Service
public class McpToolCatalogService {

    private static final Logger log = LoggerFactory.getLogger(McpToolCatalogService.class);
    private static final Pattern TOOL_NAME = Pattern.compile("^[A-Za-z0-9_.-]{1,128}$");

    private final ToolMapper toolMapper;
    private final ServiceMapper serviceMapper;
    private final ServiceAuthParamMapper authParamMapper;

    public McpToolCatalogService(
            ToolMapper toolMapper,
            ServiceMapper serviceMapper,
            ServiceAuthParamMapper authParamMapper) {
        this.toolMapper = toolMapper;
        this.serviceMapper = serviceMapper;
        this.authParamMapper = authParamMapper;
    }

    public TenantMcpBundle load(long tenantId) {
        return TenantContext.callAs(tenantId, () -> loadInTenant(tenantId));
    }

    private TenantMcpBundle loadInTenant(long tenantId) {
        List<ToolEntity> tools = toolMapper.selectList(new QueryWrapper<ToolEntity>()
                .eq("enabled", true)
                .orderByAsc("name_norm", "id"));
        if (tools.isEmpty()) {
            return TenantMcpBundle.empty(tenantId);
        }
        Set<Long> serviceIds = new LinkedHashSet<>();
        for (ToolEntity tool : tools) {
            if (tool.getServiceId() != null) {
                serviceIds.add(tool.getServiceId());
            }
        }
        Map<Long, ServiceEntity> services = new HashMap<>();
        if (!serviceIds.isEmpty()) {
            for (ServiceEntity service : serviceMapper.selectList(new QueryWrapper<ServiceEntity>()
                    .in("id", serviceIds).eq("enabled", true))) {
                services.put(service.getId(), service);
            }
        }
        Map<Long, List<ServiceAuthParamEntity>> authByService = new HashMap<>();
        if (!services.isEmpty()) {
            for (ServiceAuthParamEntity param : authParamMapper.selectList(
                    new QueryWrapper<ServiceAuthParamEntity>()
                            .in("service_id", services.keySet())
                            .orderByAsc("service_id", "seq", "id"))) {
                authByService.computeIfAbsent(param.getServiceId(), key -> new ArrayList<>()).add(param);
            }
        }
        List<McpToolEntry> entries = new ArrayList<>();
        Map<String, McpToolEntry> byName = new LinkedHashMap<>();
        for (ToolEntity tool : tools) {
            ServiceEntity service = tool.getServiceId() == null ? null : services.get(tool.getServiceId());
            if (service == null) {
                continue;
            }
            if (tool.getName() == null || !TOOL_NAME.matcher(tool.getName()).matches()) {
                log.error("Skipping MCP tool with illegal name (toolId={})", tool.getId());
                continue;
            }
            if (byName.containsKey(tool.getName())) {
                log.error("Skipping MCP tool with duplicate name (name={}, toolId={})", tool.getName(), tool.getId());
                continue;
            }
            try {
                List<ServiceAuthParamEntity> authParams =
                        authByService.getOrDefault(service.getId(), List.of());
                Map<String, Object> schema = buildInputSchema(tool, authParams);
                LinkedHashMap<String, Object> definition = new LinkedHashMap<>();
                definition.put("name", tool.getName());
                if (tool.getDescription() != null && !tool.getDescription().isBlank()) {
                    definition.put("description", tool.getDescription());
                }
                definition.put("inputSchema", schema);
                McpToolEntry entry = new McpToolEntry(tool, service, List.copyOf(authParams), definition);
                entries.add(entry);
                byName.put(tool.getName(), entry);
            } catch (RuntimeException ex) {
                log.error("Skipping MCP tool that cannot be compiled into a bundle (toolId={}): {}",
                        tool.getId(), ex.getMessage());
            }
        }
        return new TenantMcpBundle(tenantId, entries, byName);
    }

    /**
     * Builds the JSON schema:
     * <ul>
     *   <li>fixed values never appear;</li>
     *   <li>path params are always required;</li>
     *   <li>dynamic tool params follow their {@code required} flag;</li>
     *   <li>dynamic AND service-auth params are required, OR params are not;</li>
     *   <li>{@code nonEmpty} becomes minLength/minItems for strings/string[].</li>
     * </ul>
     */
    public static Map<String, Object> buildInputSchema(
            ToolEntity tool, List<ServiceAuthParamEntity> authParams) {
        ToolRequestInput request = ToolViews.parseRequest(tool.getRequestJson());
        LinkedHashMap<String, Object> properties = new LinkedHashMap<>();
        LinkedHashSet<String> required = new LinkedHashSet<>();
        Set<String> seen = new HashSet<>();
        addParams(request.pathParams(), true, properties, required, seen);
        addParams(request.headers(), false, properties, required, seen);
        addParams(request.cookies(), false, properties, required, seen);
        addParams(request.queryParams(), false, properties, required, seen);
        if (request.requestBody() != null) {
            addParams(request.requestBody().params(), false, properties, required, seen);
        }
        if (authParams != null) {
            for (ServiceAuthParamEntity auth : authParams) {
                if (auth.getValue() != null) {
                    continue; // fixed credential: server-side only
                }
                String name = auth.getMcpName();
                if (name == null || name.isBlank() || !seen.add(name)) {
                    throw new IllegalStateException("duplicate or missing dynamic auth parameter: " + name);
                }
                LinkedHashMap<String, Object> property = new LinkedHashMap<>();
                property.put("type", "string");
                if (auth.getDescription() != null && !auth.getDescription().isBlank()) {
                    property.put("description", auth.getDescription());
                }
                properties.put(name, property);
                boolean and = auth.getRelation() == null || !"OR".equalsIgnoreCase(auth.getRelation());
                if (and) {
                    required.add(name);
                }
            }
        }
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.copyOf(required));
        schema.put("additionalProperties", false);
        return schema;
    }

    private static void addParams(
            List<ParamInput> params,
            boolean pathParam,
            Map<String, Object> properties,
            Set<String> required,
            Set<String> seen) {
        if (params == null) {
            return;
        }
        for (ParamInput param : params) {
            if (param.value() != null) {
                continue; // fixed value, never exposed in the schema
            }
            String name = param.mcpName();
            if (name == null || name.isBlank() || !seen.add(name)) {
                throw new IllegalStateException("duplicate or missing parameter name: " + name);
            }
            properties.put(name, propertyFor(param));
            if (pathParam || Boolean.TRUE.equals(param.required())) {
                required.add(name);
            }
        }
    }

    private static Map<String, Object> propertyFor(ParamInput param) {
        String type = param.type() == null ? "string" : param.type();
        LinkedHashMap<String, Object> property = new LinkedHashMap<>();
        switch (type) {
            case "string" -> property.put("type", "string");
            case "string[]" -> {
                property.put("type", "array");
                property.put("items", Map.of("type", "string"));
            }
            case "number" -> property.put("type", "number");
            case "boolean" -> property.put("type", "boolean");
            case "object" -> property.put("type", "object");
            case "BLOB_URL", "BLOB_BASE64" -> property.put("type", "string");
            default -> throw new IllegalStateException("unsupported parameter type: " + type);
        }
        if (param.description() != null && !param.description().isBlank()) {
            property.put("description", param.description());
        }
        if (Boolean.TRUE.equals(param.nonEmpty())) {
            if ("string".equals(type)) {
                property.put("minLength", 1);
            } else if ("string[]".equals(type)) {
                property.put("minItems", 1);
            }
        }
        return property;
    }
}
