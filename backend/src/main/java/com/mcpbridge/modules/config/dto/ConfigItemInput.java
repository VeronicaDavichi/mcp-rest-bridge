package com.mcpbridge.modules.config.dto;

import tools.jackson.databind.JsonNode;

public record ConfigItemInput(String key, JsonNode value, String scope) {
}
