package com.veronicadavichi.mcprestbridge.mcp.admin;

import java.util.List;

/** Response payloads of the ten admin-MCP tools (ids serialize as strings). */
public final class AdminMcpViews {

    private AdminMcpViews() {
    }

    public record ServiceItem(
            Long id, String name, String shortName, String urlPrefix, String description,
            boolean enabled, int toolCount, int version) {
    }

    public record ServicePage(List<ServiceItem> services, long total, int page, int pageSize) {
    }

    public record ToolRef(
            Long id, String name, String httpMethod, boolean enabled,
            String originPath, String mcpPath, int version) {
    }

    public record ServiceDetail(ServiceItem service, List<ToolRef> tools) {
    }

    public record UpsertResult(Long id, String name, boolean enabled, int version, boolean created) {
    }

    public record DeleteResult(boolean deleted, Long serviceId) {
    }

    public record ToolItem(
            Long id, String name, String description, String httpMethod, Long serviceId,
            String originPath, String mcpPath, boolean enabled, int version) {
    }

    public record ToolPage(List<ToolItem> tools, long total, int page, int pageSize) {
    }

    public record ToolUpsertResult(
            Long id, String name, Long serviceId, boolean enabled, int version, boolean created) {
    }

    public record ToolDeleteResult(boolean deleted, Long toolId) {
    }

    public record BatchFailure(int index, String name, int code, String message) {
    }

    public record BatchResult(int created, int updated, List<BatchFailure> failed) {
    }

    public record ToolTestResult(int statusCode, long durationMs, String bodyPreview) {
    }
}
