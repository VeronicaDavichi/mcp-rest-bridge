package com.mcpbridge.modules.imports.dto;

import java.util.List;

public record ImportCommitRequest(List<String> deselected, List<ImportOverride> overrides) {
}
