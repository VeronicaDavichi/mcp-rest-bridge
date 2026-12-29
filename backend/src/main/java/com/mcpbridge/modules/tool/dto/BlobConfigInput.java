package com.mcpbridge.modules.tool.dto;

public record BlobConfigInput(
        String submitAs, String fieldName, String fileName, String contentType) {
}
