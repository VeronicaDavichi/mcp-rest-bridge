package com.mcpbridge.modules.imports.dto;

public record ImportFailedItem(String candidateId, String name, int code, String message) {
}
