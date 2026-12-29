package com.veronicadavichi.mcprestbridge.infra.service;

import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Acquires the worker lease during startup and renews it in the background.
 * A lost lease closes the application context asynchronously so this replica
 * stops before it can issue colliding snowflake IDs.
 */
@Component
public class WorkerLeaseLifecycle implements InitializingBean, DisposableBean {

    private final WorkerLease lease;
    private volatile boolean closing;

    public WorkerLeaseLifecycle(
            StartupGuard startupGuard, StringRedisTemplate redis, ApplicationContext applicationContext) {
        this.lease = new WorkerLease(
                redis,
                startupGuard.properties().snowflakeWorkerId(),
                () -> {
                    if (!closing) {
                        stopApplication(applicationContext);
                    }
                });
    }

    @Override
    public void afterPropertiesSet() {
        lease.acquire();
        lease.start();
    }

    @Override
    public void destroy() {
        closing = true;
        lease.close();
    }

    private static void stopApplication(ApplicationContext applicationContext) {
        Thread thread = new Thread(() -> {
            if (applicationContext instanceof ConfigurableApplicationContext configurable
                    && configurable.isActive()) {
                configurable.close();
            }
        }, "mcp-worker-lease-lost");
        thread.setDaemon(true);
        thread.start();
    }
}
