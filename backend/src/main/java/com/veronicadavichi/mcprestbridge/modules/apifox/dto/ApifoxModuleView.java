package com.veronicadavichi.mcprestbridge.modules.apifox.dto;

/** Minimal Apifox module projection used by the import-source picker. */
public record ApifoxModuleView(
        Long id,
        String name,
        String description,
        String type) {
}
