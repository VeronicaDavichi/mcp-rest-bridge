package com.mcpbridge.modules.change.dto;

import tools.jackson.databind.JsonNode;

public record ChangeRequestSubmitRequest(
        String targetType,
        String action,
        String targetId,
        String parentServiceId,
        Integer baseVersion,
        JsonNode draft) {
}
