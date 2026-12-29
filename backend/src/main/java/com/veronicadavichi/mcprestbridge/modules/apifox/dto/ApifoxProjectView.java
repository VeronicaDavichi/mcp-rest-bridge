package com.veronicadavichi.mcprestbridge.modules.apifox.dto;

/** Minimal Apifox project projection used by the import-source picker. */
public record ApifoxProjectView(
        Long id,
        String name,
        Long teamId,
        String description,
        String type) {
}
