package com.veronicadavichi.mcprestbridge.artifacts.service;

import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupBatchExecutor;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupService;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import com.veronicadavichi.mcprestbridge.artifacts.storage.ArtifactStorage;

/**
 * Schedules artifact cleanup using {@code artifact.cleanup_cron} (GLOBAL config,
 * default 03:30 daily). The cron is read at startup; a config change takes
 * effect after restart. Cleanup itself is cross-tenant and batch-bounded.
 */
@Component
public class ArtifactCleanupScheduler implements ApplicationListener<ApplicationReadyEvent>, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ArtifactCleanupScheduler.class);
    private final CleanupService cleanupService;
    private final ConfigService configService;
    private final List<ArtifactStorage> storages;
    private final Clock clock;
    private volatile ScheduledExecutorService scheduler;
    private volatile CronExpression cron;
    private volatile ScheduledFuture<?> future;

    public ArtifactCleanupScheduler(
            CleanupService cleanupService,
            ConfigService configService,
            List<ArtifactStorage> storages,
            Clock clock) {
        this.cleanupService = cleanupService;
        this.configService = configService;
        this.storages = storages;
        this.clock = clock;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        cron = CronExpression.parse(configService.artifactCleanupCron());
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mcp-artifact-cleanup");
            thread.setDaemon(true);
            return thread;
        });
        scheduleNext();
    }

    public String cronExpression() {
        return cron == null ? configService.artifactCleanupCron() : cron.toString();
    }

    /** Re-reads artifact.cleanup_cron and replaces the pending schedule (010 hot config). */
    public void reschedule() {
        if (scheduler == null || scheduler.isShutdown()) {
            return;
        }
        CronExpression parsed;
        try {
            parsed = CronExpression.parse(configService.artifactCleanupCron());
        } catch (RuntimeException ex) {
            return;
        }
        synchronized (this) {
            cron = parsed;
            if (future != null) {
                future.cancel(false);
                future = null;
            }
        }
        scheduleNext();
    }

    private void scheduleNext() {
        if (scheduler == null || scheduler.isShutdown()) {
            return;
        }
        Instant now = clock.instant();
        ZonedDateTime next = cron.next(now.atZone(clock.getZone()));
        if (next == null) {
            return;
        }
        long delay = Math.max(1L, Duration.between(now, next.toInstant()).toMillis());
        try {
            future = scheduler.schedule(this::runAndReschedule, delay, TimeUnit.MILLISECONDS);
        } catch (RuntimeException ex) {
            log.debug("Artifact cleanup scheduler is shut down");
        }
    }

    private void runAndReschedule() {
        future = null;
        try {
            CleanupBatchExecutor.Result result = cleanupService.cleanupExpiredArtifacts(clock.instant(), storages);
            if (result.deleted() > 0) {
                log.info("Artifact cleanup removed {} rows in {} batches", result.deleted(), result.batches());
            }
        } catch (RuntimeException ex) {
            log.warn("Artifact cleanup failed: {}", LogSanitizer.sanitize(ex.getMessage()));
        } finally {
            scheduleNext();
        }
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
