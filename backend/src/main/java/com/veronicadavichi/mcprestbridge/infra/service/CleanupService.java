package com.veronicadavichi.mcprestbridge.infra.service;

import com.veronicadavichi.mcprestbridge.artifacts.storage.ArtifactStorage;
import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongUnaryOperator;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.veronicadavichi.mcprestbridge.infra.config.CleanupSqlSessionFactory;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.infra.entity.ArtifactCleanupRow;
import com.veronicadavichi.mcprestbridge.infra.mapper.CleanupMapper;

/**
 * Cross-tenant retention cleanup for import sessions, notifications and
 * operation logs. It never reads TenantContext and uses a plugin-free
 * SqlSessionFactory. Artifact cleanup is added by the artifact module because
 * it must remove stored files before deleting rows.
 */
@Component
public class CleanupService {

    public static final Duration LOG_RETENTION = Duration.ofDays(180);
    private static final Logger log = LoggerFactory.getLogger(CleanupService.class);

    private final SqlSessionFactory cleanupSessionFactory;
    private final CleanupBatchExecutor executor;

    @Autowired
    public CleanupService(DataSource dataSource) {
        this(CleanupSqlSessionFactory.create(dataSource, CleanupMapper.class), new CleanupBatchExecutor());
    }

    CleanupService(SqlSessionFactory cleanupSessionFactory, CleanupBatchExecutor executor) {
        this.cleanupSessionFactory = cleanupSessionFactory;
        this.executor = executor;
    }

    public CleanupBatchExecutor.Result cleanupExpiredImportSessions(Instant now) {
        return runBatches("mcp_import_session", mapper ->
                deleteExpired(mapper, Timestamp.from(now),
                        mapper::selectExpiredImportSessionIds, mapper::deleteImportSessionsByIds));
    }

    public CleanupBatchExecutor.Result cleanupExpiredNotifications(Instant now) {
        return runBatches("mcp_user_notification", mapper ->
                deleteExpired(mapper, Timestamp.from(now),
                        mapper::selectExpiredNotificationIds, mapper::deleteNotificationsByIds));
    }

    /** Logs are retained for 180 days by default. */
    public CleanupBatchExecutor.Result cleanupExpiredOperationLogs(Instant now) {
        return runBatches("mcp_operation_log", mapper ->
                deleteExpired(mapper, Timestamp.from(now.minus(LOG_RETENTION)),
                        mapper::selectOperationLogIdsBefore, mapper::deleteOperationLogsByIds));
    }

    /**
     * Per-tenant retention from {@code log.retention_days}: each tenant's rows
     * are deleted with that tenant's effective cutoff (010).
     */
    public CleanupBatchExecutor.Result cleanupExpiredOperationLogs(
            Instant now, LongUnaryOperator retentionDays) {
        List<Long> tenantIds;
        try (SqlSession session = cleanupSessionFactory.openSession()) {
            tenantIds = session.getMapper(CleanupMapper.class).selectOperationLogTenantIds();
        }
        long deletedTotal = 0;
        int batchesTotal = 0;
        for (Long tenantId : tenantIds) {
            long days = retentionDays.applyAsLong(tenantId);
            if (days <= 0) {
                days = LOG_RETENTION.toDays();
            }
            Timestamp before = Timestamp.from(now.minus(Duration.ofDays(days)));
            CleanupBatchExecutor.Result result = runBatches("mcp_operation_log", mapper -> {
                List<Long> ids = mapper.selectOperationLogIdsBeforeForTenant(
                        tenantId, before, CleanupBatchExecutor.BATCH_SIZE);
                if (ids.isEmpty()) {
                    return new CleanupBatchExecutor.BatchAttempt(0, 0);
                }
                int deleted = mapper.deleteOperationLogsByIds(ids);
                return new CleanupBatchExecutor.BatchAttempt(ids.size(), deleted);
            });
            deletedTotal += result.deleted();
            batchesTotal += result.batches();
        }
        return new CleanupBatchExecutor.Result(batchesTotal, deletedTotal);
    }

    /**
     * Removes expired artifacts. Files are deleted (or the storage handler
     * fails) before rows are removed; a missing file is idempotent. Handlers are
     * selected by {@code storage_type}, never hardcoded to LOCAL.
     */
    public CleanupBatchExecutor.Result cleanupExpiredArtifacts(Instant now, List<ArtifactStorage> storages) {
        Map<String, ArtifactStorage> handlers = new HashMap<>();
        if (storages != null) {
            for (ArtifactStorage storage : storages) {
                handlers.put(storage.storageType(), storage);
            }
        }
        return runBatches("mcp_artifact", mapper -> {
            List<ArtifactCleanupRow> rows =
                    mapper.selectExpiredArtifacts(Timestamp.from(now), CleanupBatchExecutor.BATCH_SIZE);
            if (rows.isEmpty()) {
                return new CleanupBatchExecutor.BatchAttempt(0, 0);
            }
            List<Long> removable = new ArrayList<>();
            for (ArtifactCleanupRow row : rows) {
                ArtifactStorage storage = handlers.get(row.getStorageType());
                if (storage == null) {
                    log.warn("Artifact cleanup has no handler for storageType={} (id={}); keeping row",
                            row.getStorageType(), row.getId());
                    continue;
                }
                try {
                    storage.delete(row.getStorageKey());
                    removable.add(row.getId());
                } catch (IOException | RuntimeException ex) {
                    log.warn("Artifact file cleanup failed (id={}, type={}): {}", row.getId(),
                            row.getStorageType(), LogSanitizer.sanitize(ex.getMessage()));
                }
            }
            if (removable.isEmpty()) {
                log.warn("Artifact cleanup could not remove any file in a batch of {} rows", rows.size());
                return new CleanupBatchExecutor.BatchAttempt(0, 0);
            }
            int deleted = mapper.deleteArtifactsByIds(removable);
            return new CleanupBatchExecutor.BatchAttempt(rows.size(), deleted);
        });
    }

    @FunctionalInterface
    private interface BatchWork {
        CleanupBatchExecutor.BatchAttempt run(CleanupMapper mapper);
    }

    private interface IdSelector {
        List<Long> select(Timestamp before, int limit);
    }

    private interface IdDeleter {
        int delete(List<Long> ids);
    }

    private CleanupBatchExecutor.BatchAttempt deleteExpired(
            CleanupMapper mapper, Timestamp before, IdSelector selector, IdDeleter deleter) {
        List<Long> ids = selector.select(before, CleanupBatchExecutor.BATCH_SIZE);
        if (ids.isEmpty()) {
            return new CleanupBatchExecutor.BatchAttempt(0, 0);
        }
        int deleted = deleter.delete(ids);
        return new CleanupBatchExecutor.BatchAttempt(ids.size(), deleted);
    }

    private CleanupBatchExecutor.Result runBatches(String taskName, BatchWork work) {
        return executor.execute(taskName, () -> {
            try (SqlSession session = cleanupSessionFactory.openSession(false)) {
                try {
                    CleanupMapper mapper = session.getMapper(CleanupMapper.class);
                    CleanupBatchExecutor.BatchAttempt attempt = work.run(mapper);
                    session.commit();
                    return attempt;
                } catch (RuntimeException ex) {
                    session.rollback();
                    throw ex;
                }
            }
        });
    }
}
