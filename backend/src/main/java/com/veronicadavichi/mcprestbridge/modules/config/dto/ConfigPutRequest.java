package com.veronicadavichi.mcprestbridge.modules.config.dto;

import java.util.List;

public record ConfigPutRequest(List<ConfigItemInput> items) {
}
