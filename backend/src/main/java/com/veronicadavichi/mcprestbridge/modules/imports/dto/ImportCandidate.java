package com.veronicadavichi.mcprestbridge.modules.imports.dto;

public record ImportCandidate(
        String candidateId,
        String name,
        String summary,
        String httpMethod,
        String originPath,
        String mcpPath,
        boolean hasRequestBody,
        boolean hasResponseBody,
        ImportConflict conflict,
        boolean duplicatePathMethod,
        String mcpType) {
}
