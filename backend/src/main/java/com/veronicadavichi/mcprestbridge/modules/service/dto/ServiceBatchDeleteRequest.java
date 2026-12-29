package com.veronicadavichi.mcprestbridge.modules.service.dto;

import java.util.List;

public record ServiceBatchDeleteRequest(List<BatchDeleteItem> items) {
}
