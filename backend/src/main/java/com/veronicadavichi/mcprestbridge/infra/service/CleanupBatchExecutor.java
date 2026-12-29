package com.veronicadavichi.mcprestbridge.infra.service;

/**
 * Shared bounded-batch loop for cleanup jobs. Every attempt must make progress
 * when rows were selected; an explicit batch ceiling also stops a misbehaving
 * query that keeps returning rows without ever reaching an empty page.
 */
public final class CleanupBatchExecutor {

    public static final int BATCH_SIZE = 500;
    public static final int MAX_BATCHES = 10_000;

    public CleanupBatchExecutor() {
    }

    @FunctionalInterface
    public interface BatchOperation {
        BatchAttempt deleteNextBatch();
    }

    public record BatchAttempt(int selected, int deleted) {
        public BatchAttempt {
            if (selected < 0 || deleted < 0 || deleted > selected) {
                throw new IllegalArgumentException(
                        "Invalid cleanup attempt: selected=" + selected + ", deleted=" + deleted);
            }
        }
    }

    public record Result(int batches, long deleted) {
        public static Result empty() {
            return new Result(0, 0);
        }
    }

    public Result execute(String taskName, BatchOperation operation) {
        int batches = 0;
        long deletedTotal = 0;
        while (batches < MAX_BATCHES) {
            BatchAttempt attempt = operation.deleteNextBatch();
            if (attempt.selected() == 0) {
                return new Result(batches, deletedTotal);
            }
            if (attempt.deleted() == 0) {
                throw new IllegalStateException(
                        taskName + " cleanup made no progress after selecting " + attempt.selected() + " rows");
            }
            batches++;
            deletedTotal += attempt.deleted();
        }
        throw new IllegalStateException(
                taskName + " cleanup exceeded " + MAX_BATCHES + " batches; aborting to prevent an infinite loop");
    }
}
