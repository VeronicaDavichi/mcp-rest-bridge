package com.veronicadavichi.mcprestbridge.modules.service.dto;

public record AuthParamInput(
        String id,
        String location,
        String originName,
        String mcpName,
        String description,
        String value,
        Boolean sensitive,
        String relation) {
}
