package com.mcpbridge.modules.tool.dto;

import com.mcpbridge.modules.service.dto.BatchDeleteItem;
import java.util.List;

public record ToolBatchDeleteRequest(List<BatchDeleteItem> items) {
}
