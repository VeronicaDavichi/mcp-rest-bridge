package com.veronicadavichi.mcprestbridge.config;

import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import java.util.Locale;
import java.util.Set;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;

public class McpTenantLineHandler implements TenantLineHandler {

    private static final Set<String> IGNORED_TABLES = Set.of("mcp_tenant", "mcp_config");

    @Override
    public Expression getTenantId() {
        return new LongValue(TenantContext.requireTenantId());
    }

    @Override
    public boolean ignoreTable(String tableName) {
        if (TenantContext.isUnscoped()) {
            return true;
        }
        String normalized = tableName == null ? "" : tableName.replace("`", "").replace("\"", "");
        normalized = normalized.toLowerCase(Locale.ROOT);
        int dot = normalized.lastIndexOf('.');
        if (dot >= 0) {
            normalized = normalized.substring(dot + 1);
        }
        return IGNORED_TABLES.contains(normalized);
    }
}
