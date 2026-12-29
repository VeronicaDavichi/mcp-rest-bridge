package com.veronicadavichi.mcprestbridge.artifacts.storage;

import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Local filesystem storage under ${MCP_STORAGE_LOCAL_ROOT}/artifacts. Keys are
 * always resolved back inside the normalized root; traversal is rejected.
 */
@Component
public class LocalArtifactStorage implements ArtifactStorage {

    public static final String TYPE = "LOCAL";
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private final Path root;
    private final Clock clock;

    public LocalArtifactStorage(StartupGuard startupGuard, Clock clock) {
        this.root = startupGuard.properties().storageLocalRoot().toAbsolutePath().normalize();
        this.clock = clock;
    }

    @Override
    public String storageType() {
        return TYPE;
    }

    @Override
    public String store(long tenantId, long artifactId, byte[] bytes) throws IOException {
        String key = "artifacts/" + tenantId + "/" + LocalDate.now(clock).format(DAY) + "/" + artifactId;
        Path target = resolveWithinRoot(key);
        Files.createDirectories(target.getParent());
        Path temp = target.resolveSibling(artifactId + ".tmp-" + UUID.randomUUID());
        try {
            Files.write(temp, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return key;
    }

    @Override
    public Optional<Path> open(String storageKey) {
        try {
            Path path = resolveWithinRoot(storageKey);
            return Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    @Override
    public void delete(String storageKey) throws IOException {
        Path path = resolveWithinRoot(storageKey);
        if (Files.isDirectory(path)) {
            throw new IOException("Refusing to delete a directory: " + storageKey);
        }
        Files.deleteIfExists(path);
    }

    private Path resolveWithinRoot(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            throw new IllegalArgumentException("storage_key is required");
        }
        Path relative;
        try {
            relative = Path.of(storageKey);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("storage_key is invalid");
        }
        if (relative.isAbsolute()) {
            throw new IllegalArgumentException("storage_key must be relative");
        }
        Path resolved = root.resolve(relative).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new IllegalArgumentException("storage_key escapes the storage root");
        }
        return resolved;
    }
}
