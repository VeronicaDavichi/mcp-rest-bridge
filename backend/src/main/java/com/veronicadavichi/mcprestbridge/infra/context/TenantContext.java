package com.veronicadavichi.mcprestbridge.infra.context;

import java.util.function.Supplier;

/**
 * Request-scoped tenant id. Async jobs must carry tenantId explicitly instead
 * of propagating this ThreadLocal.
 */
public final class TenantContext {

    private static final ThreadLocal<Long> TENANT_ID = new ThreadLocal<>();
    private static final ThreadLocal<Integer> UNSCOPED_DEPTH = ThreadLocal.withInitial(() -> 0);

    private TenantContext() {
    }

    public static void setTenantId(long tenantId) {
        TENANT_ID.set(tenantId);
    }

    public static Long getTenantId() {
        return TENANT_ID.get();
    }

    public static long requireTenantId() {
        Long tenantId = TENANT_ID.get();
        if (tenantId == null) {
            throw new IllegalStateException("TenantContext is not set; refusing an unscoped query");
        }
        return tenantId;
    }

    public static void clear() {
        TENANT_ID.remove();
        UNSCOPED_DEPTH.remove();
    }

    public static boolean isUnscoped() {
        return UNSCOPED_DEPTH.get() > 0;
    }

    /** Explicit bypass for login lookup and other system-level reads. */
    public static <T> T callUnscoped(Supplier<T> action) {
        int depth = UNSCOPED_DEPTH.get();
        UNSCOPED_DEPTH.set(depth + 1);
        try {
            return action.get();
        } finally {
            if (depth == 0) {
                UNSCOPED_DEPTH.remove();
            } else {
                UNSCOPED_DEPTH.set(depth);
            }
        }
    }

    /**
     * Executes work under an explicitly supplied tenant id. This is the
     * supported way for an async task to establish its tenant; the id must be
     * captured by the caller, never copied from a request thread via
     * a task decorator.
     */
    public static <T> T callAs(long tenantId, Supplier<T> action) {
        if (tenantId <= 0) {
            throw new IllegalArgumentException("tenantId must be positive");
        }
        Long previous = TENANT_ID.get();
        TENANT_ID.set(tenantId);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                TENANT_ID.remove();
            } else {
                TENANT_ID.set(previous);
            }
        }
    }

    public static void runAs(long tenantId, Runnable action) {
        callAs(tenantId, () -> {
            action.run();
            return null;
        });
    }

    public static void runUnscoped(Runnable action) {
        callUnscoped(() -> {
            action.run();
            return null;
        });
    }
}
