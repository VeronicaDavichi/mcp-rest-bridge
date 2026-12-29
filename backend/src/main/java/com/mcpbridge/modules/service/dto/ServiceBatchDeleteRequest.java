package com.mcpbridge.modules.service.dto;

import java.util.List;

public record ServiceBatchDeleteRequest(List<BatchDeleteItem> items) {
}
