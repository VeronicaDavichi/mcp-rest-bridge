package com.veronicadavichi.mcprestbridge.modules.tool.dto;

public record ParamInput(
        String originName,
        String mcpName,
        String type,
        Boolean required,
        Boolean nonEmpty,
        String value,
        String description,
        Boolean sensitive,
        BlobConfigInput blobConfig) {
}
