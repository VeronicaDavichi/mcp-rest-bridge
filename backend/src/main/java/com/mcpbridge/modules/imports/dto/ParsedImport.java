package com.mcpbridge.modules.imports.dto;

import com.mcpbridge.modules.tool.dto.ToolInput;
import java.util.List;
import java.util.Map;

public record ParsedImport(
        String fileFormat,
        String specVersion,
        List<ImportCandidate> candidates,
        Map<String, ToolInput> definitions,
        List<String> warnings,
        ImportCommitResponse commitResult) {
}
