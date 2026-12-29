package com.veronicadavichi.mcprestbridge.artifacts.dto;

/** In-memory result of a {@code url->blob} download; nothing is written to disk. */
public record FetchedBlob(byte[] bytes, String contentType, String fileName, int httpStatus) {
}
