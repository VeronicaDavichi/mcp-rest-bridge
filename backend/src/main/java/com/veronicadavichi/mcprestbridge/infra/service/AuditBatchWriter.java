package com.veronicadavichi.mcprestbridge.infra.service;

import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.mapper.AuditLogMapper;
import com.veronicadavichi.mcprestbridge.infra.util.AuditDetails;

/**
 * Asynchronous MCP audit writer. Each caller supplies tenantId explicitly; the
 * queue is drained in bounded batches every 500 ms and fully on shutdown.
 */
@Component
public class AuditBatchWriter implements InitializingBean, DisposableBean {

    public static final int BATCH_SIZE = 500;
    public static final long FLUSH_INTERVAL_MS = 500L;
    private static final int QUEUE_CAPACITY = 10_000;
    private static final Logger log = LoggerFactory.getLogger(AuditBatchWriter.class);

    private final AuditLogMapper mapper;
    private final SnowflakeIdGenerator idGenerator;
    private final BlockingQueue<AuditEvent> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "mcp-audit-batch");
        thread.setDaemon(true);
        return thread;
    });

    public AuditBatchWriter(AuditLogMapper mapper, SnowflakeIdGenerator idGenerator) {
        this.mapper = mapper;
        this.idGenerator = idGenerator;
    }

    @Override
    public void afterPropertiesSet() {
        scheduler.scheduleWithFixedDelay(
                this::flushSafely, FLUSH_INTERVAL_MS, FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    public void submit(AuditEvent event) {
        if (!"MCP".equals(event.getSource())) {
            throw new IllegalArgumentException("AuditBatchWriter accepts MCP events only");
        }
        if (!queue.offer(event)) {
            log.warn("Audit batch queue is full; dropping one event (tenantId={}, action={})",
                    event.getTenantId(), event.getAction());
        }
    }

    public synchronized int flushNow() {
        int written = 0;
        while (true) {
            List<AuditEvent> batch = new ArrayList<>(BATCH_SIZE);
            int drained = queue.drainTo(batch, BATCH_SIZE);
            if (drained == 0) {
                return written;
            }
            for (AuditEvent event : batch) {
                try {
                    long id = idGenerator.nextId();
                    mapper.insert(event, id, AuditDetails.toJson(event.getDetail()),
                            Timestamp.from(event.getCreatedAt()));
                    written++;
                } catch (RuntimeException ex) {
                    log.warn("MCP audit insert failed (tenantId={}, action={}): {}",
                            event.getTenantId(), event.getAction(),
                            LogSanitizer.sanitize(ex.getMessage()));
                }
            }
        }
    }

    private void flushSafely() {
        try {
            flushNow();
        } catch (RuntimeException ex) {
            log.warn("MCP audit batch flush failed: {}", LogSanitizer.sanitize(ex.getMessage()));
        }
    }

    @Override
    public void destroy() {
        scheduler.shutdown();
        try {
            flushNow();
        } finally {
            scheduler.shutdownNow();
        }
    }
}
