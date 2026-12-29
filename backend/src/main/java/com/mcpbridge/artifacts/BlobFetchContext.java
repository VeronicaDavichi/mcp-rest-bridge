package com.mcpbridge.artifacts;

/** Explicit tenant/source context for the asynchronous BLOB_FETCH audit row. */
public record BlobFetchContext(long tenantId, Long tokenId, Long toolId, Long serviceId) {
}
