package com.veronicadavichi.mcprestbridge.modules.tool.dto;

import com.veronicadavichi.mcprestbridge.modules.service.dto.BatchDeleteItem;
import java.util.List;

public record ToolBatchDeleteRequest(List<BatchDeleteItem> items) {
}
