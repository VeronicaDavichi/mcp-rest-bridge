package com.veronicadavichi.mcprestbridge.modules.config.dto;

import tools.jackson.databind.JsonNode;

public record ConfigItemInput(String key, JsonNode value, String scope) {
}
