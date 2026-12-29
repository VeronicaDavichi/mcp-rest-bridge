package com.veronicadavichi.mcprestbridge.modules.imports.dto;

import java.time.Instant;
import java.util.List;

public record ImportCommitResponse(
        Long importId,
        String status,
        int total,
        int imported,
        int overwritten,
        int failed,
        List<ImportFailedItem> failedItems,
        Instant committedAt) {
}
