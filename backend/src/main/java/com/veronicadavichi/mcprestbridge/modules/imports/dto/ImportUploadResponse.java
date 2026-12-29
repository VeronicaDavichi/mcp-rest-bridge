package com.veronicadavichi.mcprestbridge.modules.imports.dto;

import java.time.Instant;
import java.util.List;

public record ImportUploadResponse(
        Long importId,
        Long serviceId,
        String fileName,
        long fileSize,
        int itemTotal,
        int warningCount,
        Instant expiresAt,
        String fileSha256,
        boolean duplicateFile,
        List<ImportCandidate> candidates) {
}
