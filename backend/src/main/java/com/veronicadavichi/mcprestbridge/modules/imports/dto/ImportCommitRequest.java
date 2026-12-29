package com.veronicadavichi.mcprestbridge.modules.imports.dto;

import java.util.List;

public record ImportCommitRequest(List<String> deselected, List<ImportOverride> overrides) {
}
