package com.mcpbridge.modules.service.dto;

import java.util.List;

public record ServiceBatchTagsRequest(List<String> ids, List<String> tagIds, String mode) {
}
