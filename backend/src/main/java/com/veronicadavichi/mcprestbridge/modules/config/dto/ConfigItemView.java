package com.veronicadavichi.mcprestbridge.modules.config.dto;

public record ConfigItemView(
        String key,
        String valueType,
        Object defaultValue,
        Object globalValue,
        Object tenantValue,
        Object effectiveValue,
        boolean editable) {
}
