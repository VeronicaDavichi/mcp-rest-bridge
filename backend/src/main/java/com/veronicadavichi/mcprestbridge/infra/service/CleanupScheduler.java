package com.veronicadavichi.mcprestbridge.infra.service;

import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import java.time.Clock;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cron entry points for cleanup. Each task runs in the scheduler thread and
 * never relies on request-scoped tenant state.
 */
@Component
public class CleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(CleanupScheduler.class);

    private final CleanupService cleanupService;
    private final ConfigService configService;
    private final Clock clock;

    public CleanupScheduler(CleanupService cleanupService, ConfigService configService, Clock clock) {
        this.cleanupService = cleanupService;
        this.configService = configService;
        this.clock = clock;
    }

    @Scheduled(cron = "0 */10 * * * ?")
    public void cleanupImportSessions() {
        run("import-session", now -> cleanupService.cleanupExpiredImportSessions(now));
    }

    @Scheduled(cron = "0 0 3 * * ?")
    public void cleanupNotifications() {
        run("notification", now -> cleanupService.cleanupExpiredNotifications(now));
    }

    @Scheduled(cron = "0 10 3 * * ?")
    public void cleanupOperationLogs() {
        run("operation-log", now ->
                cleanupService.cleanupExpiredOperationLogs(now, configService::logRetentionDays));
    }

    private void run(String taskName, Function<java.time.Instant, CleanupBatchExecutor.Result> action) {
        try {
            CleanupBatchExecutor.Result result = action.apply(clock.instant());
            if (result.deleted() > 0) {
                log.info("Cleanup {} removed {} rows in {} batches", taskName, result.deleted(), result.batches());
            }
        } catch (RuntimeException ex) {
            log.warn("Cleanup {} failed: {}", taskName, LogSanitizer.sanitize(ex.getMessage()));
        }
    }
}
