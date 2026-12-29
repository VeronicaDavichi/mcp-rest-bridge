package com.veronicadavichi.mcprestbridge.modules.service.dto;

import java.util.List;

public record ServiceInput(
        String name,
        String shortName,
        String urlPrefix,
        String description,
        Boolean enabled,
        List<String> tagIds,
        List<AuthParamInput> authParams,
        Integer version) {
}
