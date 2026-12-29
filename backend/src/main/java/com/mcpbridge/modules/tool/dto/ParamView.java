package com.mcpbridge.modules.tool.dto;

public record ParamView(
        String originName,
        String mcpName,
        String type,
        boolean required,
        boolean nonEmpty,
        boolean overridable,
        boolean sensitive,
        String value,
        String description,
        BlobConfigView blobConfig) {
}
