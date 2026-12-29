package com.veronicadavichi.mcprestbridge.modules.service.dto;

public record ServiceAuthParamView(
        Long id,
        String location,
        String originName,
        String mcpName,
        String description,
        String relation,
        int seq,
        String value,
        boolean sensitive,
        boolean required,
        boolean nonEmpty,
        boolean overridable) {
}
