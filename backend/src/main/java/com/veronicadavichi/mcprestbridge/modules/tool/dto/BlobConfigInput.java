package com.veronicadavichi.mcprestbridge.modules.tool.dto;

public record BlobConfigInput(
        String submitAs, String fieldName, String fileName, String contentType) {
}
