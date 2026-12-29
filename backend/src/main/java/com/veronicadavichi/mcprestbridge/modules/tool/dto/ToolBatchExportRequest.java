package com.veronicadavichi.mcprestbridge.modules.tool.dto;

import java.util.List;

public record ToolBatchExportRequest(List<String> ids, ToolExportFilters filters, String format) {
}
