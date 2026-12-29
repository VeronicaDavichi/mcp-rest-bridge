package com.veronicadavichi.mcprestbridge.artifacts.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Storage port keyed by {@code storage_type}. 008 ships LOCAL only; the
 * interface exists so cleanup and downloads dispatch instead of hardcoding
 * LOCAL paths.
 */
public interface ArtifactStorage {

    String storageType();

    /** Writes bytes atomically and returns the storage_key relative to the storage root. */
    String store(long tenantId, long artifactId, byte[] bytes) throws IOException;

    /** Resolves an existing object for streaming; empty for missing or unsafe keys. */
    Optional<Path> open(String storageKey);

    /** Deletes the object. Missing objects are idempotent; unsafe keys are rejected. */
    void delete(String storageKey) throws IOException;
}
