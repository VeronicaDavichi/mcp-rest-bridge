package com.veronicadavichi.mcprestbridge.artifacts.service;

import com.veronicadavichi.mcprestbridge.artifacts.mapper.ArtifactMapper;
import com.veronicadavichi.mcprestbridge.auth.TokenCodec;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.mcp.runtime.ToolCallException;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import com.veronicadavichi.mcprestbridge.artifacts.entity.ArtifactEntity;
import com.veronicadavichi.mcprestbridge.artifacts.storage.ArtifactStorage;
import com.veronicadavichi.mcprestbridge.artifacts.util.ArtifactFileNames;

/**
 * Creates artifact rows + files for {@code mode=uri} tool responses, signs
 * short-lived download URLs and records successful downloads asynchronously.
 */
@Service
public class ArtifactService {

    private static final Logger log = LoggerFactory.getLogger(ArtifactService.class);

    private final ArtifactMapper artifactMapper;
    private final ArtifactStorage storage;
    private final ArtifactUrlSigner signer;
    private final ConfigService configService;
    private final SnowflakeIdGenerator idGenerator;
    private final StartupGuard startupGuard;
    private final Clock clock;
    private final ThreadPoolTaskExecutor mcpAsync;

    public ArtifactService(
            ArtifactMapper artifactMapper,
            ArtifactStorage storage,
            ArtifactUrlSigner signer,
            ConfigService configService,
            SnowflakeIdGenerator idGenerator,
            StartupGuard startupGuard,
            Clock clock,
            @Qualifier("mcpAsync") ThreadPoolTaskExecutor mcpAsync) {
        this.artifactMapper = artifactMapper;
        this.storage = storage;
        this.signer = signer;
        this.configService = configService;
        this.idGenerator = idGenerator;
        this.startupGuard = startupGuard;
        this.clock = clock;
        this.mcpAsync = mcpAsync;
    }

    public record CreateCommand(
            long tenantId,
            Long userId,
            Long tokenId,
            Long toolId,
            Long serviceId,
            String toolName,
            byte[] bytes,
            String contentType,
            String contentDisposition,
            String requestHost) {
    }

    public record CreatedArtifact(
            long id,
            long tenantId,
            String fileName,
            String contentType,
            long sizeBytes,
            String url,
            long expEpochSeconds) {
    }

    public CreatedArtifact create(CreateCommand command) {
        if (command.bytes() == null) {
            throw new ToolCallException("产物存储失败");
        }
        Instant now = clock.instant();
        long tenantId = command.tenantId();
        int ttlHours = configService.artifactTtlHours(tenantId);
        long id = idGenerator.nextId();
        String fileName = ArtifactFileNames.sanitizeFileName(
                ArtifactFileNames.fromContentDisposition(command.contentDisposition()),
                command.toolName() + "_" + id);
        String contentType = ArtifactFileNames.contentType(command.contentType());
        String storageKey;
        try {
            storageKey = storage.store(tenantId, id, command.bytes());
        } catch (IOException | RuntimeException ex) {
            log.warn("Artifact store failed for tenantId={}: {}", tenantId, ex.getClass().getSimpleName());
            throw new ToolCallException("产物存储失败");
        }
        ArtifactEntity entity = new ArtifactEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setStorageType(storage.storageType());
        entity.setStorageKey(storageKey);
        entity.setFileName(fileName);
        entity.setContentType(contentType);
        entity.setSizeBytes((long) command.bytes().length);
        entity.setSha256(TokenCodec.sha256Hex(command.bytes()));
        entity.setServiceId(command.serviceId());
        entity.setToolId(command.toolId());
        entity.setTokenId(command.tokenId());
        entity.setExpiresAt(now.plus(Duration.ofHours(ttlHours)));
        entity.setDownloadCount(0);
        entity.setCreatedAt(now);
        entity.setCreatedBy(command.userId() != null && command.userId() > 0 ? command.userId() : null);
        entity.setUpdatedAt(now);
        entity.setUpdatedBy(entity.getCreatedBy());
        entity.setVersion(0);
        try {
            TenantContext.callAs(tenantId, () -> artifactMapper.insert(entity));
        } catch (RuntimeException ex) {
            try {
                storage.delete(storageKey);
            } catch (IOException | RuntimeException cleanupFailure) {
                log.warn("Artifact file rollback failed for tenantId={}: {}", tenantId,
                        cleanupFailure.getClass().getSimpleName());
            }
            log.warn("Artifact row insert failed for tenantId={}: {}", tenantId, ex.getClass().getSimpleName());
            throw new ToolCallException("产物存储失败");
        }
        int urlTtlMinutes = configService.artifactUrlTtlMinutes(tenantId);
        long exp = now.plus(Duration.ofMinutes(urlTtlMinutes)).getEpochSecond();
        String signature = signer.sign(id, tenantId, exp);
        String base = (startupGuard.properties().prodProfile() ? "https://" : "http://") + safeHost(command.requestHost());
        String url = base + "/artifacts/" + id + "?exp=" + exp + "&sig=" + signature;
        return new CreatedArtifact(id, tenantId, fileName, contentType, command.bytes().length, url, exp);
    }

    public Optional<ArtifactEntity> findAny(long artifactId) {
        return TenantContext.callUnscoped(() -> Optional.ofNullable(artifactMapper.selectById(artifactId)));
    }

    public void recordDownload(ArtifactEntity artifact) {
        Instant at = clock.instant();
        long tenantId = artifact.getTenantId();
        long id = artifact.getId();
        try {
            mcpAsync.execute(() -> TenantContext.runAs(tenantId, () -> {
                try {
                    artifactMapper.incrementDownload(id, at);
                } catch (RuntimeException ex) {
                    log.debug("Artifact download counter update failed for id={}: {}", id,
                            ex.getClass().getSimpleName());
                }
            }));
        } catch (RuntimeException ex) {
            log.debug("Artifact download counter enqueue failed for id={}: {}", id,
                    ex.getClass().getSimpleName());
        }
    }

    private static String safeHost(String host) {
        if (host != null && host.matches("[A-Za-z0-9.\\-:\\[\\]]+")) {
            return host;
        }
        return "localhost";
    }
}
