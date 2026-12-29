package com.mcpbridge.modules.tag.dto;

import java.util.List;

public record TagRenameRequest(List<String> tagIds, String newName) {
}
