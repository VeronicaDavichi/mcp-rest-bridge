package com.veronicadavichi.mcprestbridge.modules.apifox.dto;

/**
 * Selects the Apifox project/module (and optional branch) to read endpoints
 * from. IDs are strings like the rest of the management API; numeric JSON
 * values are coerced by Jackson as well.
 */
public record ApifoxImportRequest(
        String projectId,
        String moduleId,
        String branchId) {
}
