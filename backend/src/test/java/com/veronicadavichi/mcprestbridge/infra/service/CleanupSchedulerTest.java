package com.veronicadavichi.mcprestbridge.infra.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.config.SchedulingConfig;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

class CleanupSchedulerTest {

    @Test
    void cronExpressionsMatchTheDocumentedSchedule() throws Exception {
        assertCron("cleanupImportSessions", "0 */10 * * * ?");
        assertCron("cleanupNotifications", "0 0 3 * * ?");
        assertCron("cleanupOperationLogs", "0 10 3 * * ?");
        assertThat(SchedulingConfig.class.isAnnotationPresent(EnableScheduling.class)).isTrue();
    }

    private static void assertCron(String methodName, String expected) throws Exception {
        Scheduled scheduled = CleanupScheduler.class.getMethod(methodName).getAnnotation(Scheduled.class);
        assertThat(scheduled).isNotNull();
        assertThat(scheduled.cron()).isEqualTo(expected);
    }
}
