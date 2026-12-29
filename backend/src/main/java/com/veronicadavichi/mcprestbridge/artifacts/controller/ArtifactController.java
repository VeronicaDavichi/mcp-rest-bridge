package com.veronicadavichi.mcprestbridge.artifacts.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.veronicadavichi.mcprestbridge.artifacts.entity.ArtifactEntity;
import com.veronicadavichi.mcprestbridge.artifacts.service.ArtifactService;
import com.veronicadavichi.mcprestbridge.artifacts.service.ArtifactUrlSigner;
import com.veronicadavichi.mcprestbridge.artifacts.storage.ArtifactStorage;
import com.veronicadavichi.mcprestbridge.artifacts.util.ArtifactFileNames;

/**
 * Public signed download endpoint. It authenticates only the HMAC signature in
 * the URL; every failure (bad signature, expiry, missing row/file, tampering)
 * is an empty 404 so neither existence nor tenant leaks.
 */
@RestController
public class ArtifactController {

    private static final Logger log = LoggerFactory.getLogger(ArtifactController.class);
    private static final int TOLERANCE_SECONDS = 30;

    private final ArtifactService artifactService;
    private final ArtifactStorage storage;
    private final ArtifactUrlSigner signer;
    private final Clock clock;

    public ArtifactController(
            ArtifactService artifactService,
            ArtifactStorage storage,
            ArtifactUrlSigner signer,
            Clock clock) {
        this.artifactService = artifactService;
        this.storage = storage;
        this.signer = signer;
        this.clock = clock;
    }

    @GetMapping("/artifacts/{rawId}")
    public void download(
            @PathVariable String rawId,
            @RequestParam(required = false) String exp,
            @RequestParam(required = false) String sig,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        ArtifactEntity artifact = authenticate(rawId, exp, sig);
        if (artifact == null || !storage.storageType().equals(artifact.getStorageType())) {
            notFound(response);
            return;
        }
        Path path = storage.open(artifact.getStorageKey()).orElse(null);
        if (path == null) {
            log.warn("Artifact file missing for id={}", artifact.getId());
            notFound(response);
            return;
        }
        long size;
        try {
            size = Files.size(path);
        } catch (IOException ex) {
            log.warn("Artifact file stat failed for id={}", artifact.getId());
            notFound(response);
            return;
        }
        ByteRange range;
        try {
            range = parseRange(request.getHeader("Range"), size);
        } catch (IllegalArgumentException ex) {
            response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
            response.setHeader("Content-Range", "bytes */" + size);
            response.setContentLength(0);
            return;
        }
        long start = range == null ? 0 : range.start();
        long length = range == null ? size : range.end() - range.start() + 1;
        String fileName = ArtifactFileNames.sanitizeFileName(
                artifact.getFileName(), "artifact_" + artifact.getId());
        String contentType = ArtifactFileNames.contentType(artifact.getContentType());
        response.setHeader("Accept-Ranges", "bytes");
        response.setHeader("Content-Type", contentType);
        response.setHeader("Content-Disposition", ArtifactFileNames.contentDispositionHeader(fileName));
        response.setHeader("Cache-Control", "no-store");
        if (range != null) {
            response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
            response.setHeader("Content-Range", "bytes " + range.start() + "-" + range.end() + "/" + size);
        } else {
            response.setStatus(HttpServletResponse.SC_OK);
        }
        response.setContentLengthLong(length);
        try (InputStream in = Files.newInputStream(path); OutputStream out = response.getOutputStream()) {
            in.skipNBytes(start);
            byte[] buffer = new byte[16 * 1024];
            long remaining = length;
            while (remaining > 0) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
            out.flush();
        }
        artifactService.recordDownload(artifact);
    }

    private ArtifactEntity authenticate(String rawId, String exp, String sig) {
        long id;
        long expSeconds;
        try {
            id = Long.parseLong(rawId);
            if (id <= 0 || exp == null || !exp.matches("[0-9]{1,19}")) {
                return null;
            }
            expSeconds = Long.parseLong(exp);
        } catch (RuntimeException ex) {
            return null;
        }
        if (sig == null || !sig.matches("(?i)[0-9a-f]{64}")) {
            return null;
        }
        Instant now = clock.instant();
        if (now.getEpochSecond() > expSeconds + TOLERANCE_SECONDS) {
            return null;
        }
        ArtifactEntity artifact;
        try {
            artifact = artifactService.findAny(id).orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
        if (artifact == null || artifact.getTenantId() == null) {
            return null;
        }
        if (artifact.getExpiresAt() == null || !artifact.getExpiresAt().isAfter(now)) {
            return null;
        }
        if (!signer.verify(id, artifact.getTenantId(), expSeconds, sig)) {
            return null;
        }
        return artifact;
    }

    private static void notFound(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        response.setContentLength(0);
    }

    record ByteRange(long start, long end) {
    }

    /**
     * Supports exactly one {@code bytes=} range. Returns null when no Range
     * header was sent; throws IllegalArgumentException for malformed or
     * unsatisfiable ranges (mapped to 416).
     */
    static ByteRange parseRange(String header, long size) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String value = header.trim();
        if (!value.regionMatches(true, 0, "bytes=", 0, 6) || value.indexOf(',') >= 0) {
            throw new IllegalArgumentException("unsupported range");
        }
        String spec = value.substring(6).trim();
        int dash = spec.indexOf('-');
        if (dash < 0 || spec.indexOf('-', dash + 1) >= 0) {
            throw new IllegalArgumentException("malformed range");
        }
        String left = spec.substring(0, dash).trim();
        String right = spec.substring(dash + 1).trim();
        if (size <= 0) {
            throw new IllegalArgumentException("empty object");
        }
        try {
            if (left.isEmpty()) {
                long suffix = Long.parseLong(right);
                if (suffix <= 0) {
                    throw new IllegalArgumentException("invalid suffix");
                }
                long start = Math.max(0, size - suffix);
                return new ByteRange(start, size - 1);
            }
            long start = Long.parseLong(left);
            long end = right.isEmpty() ? size - 1 : Long.parseLong(right);
            if (start < 0 || end < start || start >= size) {
                throw new IllegalArgumentException("unsatisfiable range");
            }
            return new ByteRange(start, Math.min(end, size - 1));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("malformed range");
        }
    }
}
