package com.veronicadavichi.mcprestbridge.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.ThreadPoolExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class AsyncConfigTest {

    @Test
    void executorUsesBoundedPoolWithCallerRunsBackpressure() {
        ThreadPoolTaskExecutor executor = new AsyncConfig().mcpAsync();
        executor.initialize();
        try {
            assertThat(executor.getCorePoolSize()).isEqualTo(4);
            assertThat(executor.getMaxPoolSize()).isEqualTo(8);
            assertThat(executor.getQueueCapacity()).isEqualTo(1000);
            ThreadPoolExecutor pool = executor.getThreadPoolExecutor();
            assertThat(pool.getQueue().remainingCapacity()).isEqualTo(1000);
            assertThat(pool.getRejectedExecutionHandler()).isInstanceOf(ThreadPoolExecutor.CallerRunsPolicy.class);
        } finally {
            executor.shutdown();
        }
    }
}
