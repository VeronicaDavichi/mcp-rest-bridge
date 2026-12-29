package com.veronicadavichi.mcprestbridge.infra.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CleanupBatchExecutorTest {

    @Test
    void drainsUntilAnEmptyPageAndReportsNonEmptyBatchCount() {
        Deque<CleanupBatchExecutor.BatchAttempt> attempts = new ArrayDeque<>();
        attempts.add(new CleanupBatchExecutor.BatchAttempt(500, 500));
        attempts.add(new CleanupBatchExecutor.BatchAttempt(1, 1));
        attempts.add(new CleanupBatchExecutor.BatchAttempt(0, 0));
        AtomicInteger calls = new AtomicInteger();

        CleanupBatchExecutor.Result result = new CleanupBatchExecutor().execute("test", () -> {
            calls.incrementAndGet();
            return attempts.removeFirst();
        });

        assertThat(result.deleted()).isEqualTo(501);
        assertThat(result.batches()).isEqualTo(2);
        assertThat(calls).hasValue(3);
    }

    @Test
    void failsInsteadOfLoopingForeverWhenSelectedRowsAreNotDeleted() {
        assertThatThrownBy(() -> new CleanupBatchExecutor().execute(
                "stuck", () -> new CleanupBatchExecutor.BatchAttempt(5, 0)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stuck cleanup made no progress")
                .hasMessageContaining("5 rows");
    }

    @Test
    void abortsAtTheBatchCeiling() {
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> new CleanupBatchExecutor().execute("endless", () -> {
            calls.incrementAndGet();
            return new CleanupBatchExecutor.BatchAttempt(1, 1);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exceeded " + CleanupBatchExecutor.MAX_BATCHES + " batches")
                .hasMessageContaining("infinite loop");
        assertThat(calls).hasValue(CleanupBatchExecutor.MAX_BATCHES);
    }
}
