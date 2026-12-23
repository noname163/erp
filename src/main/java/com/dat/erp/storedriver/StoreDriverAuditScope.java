package com.dat.erp.storedriver;

import java.util.function.Supplier;

/**
 * Request-thread scope for already authenticated private Store driver calls.
 * This is an audit label only, not an HR principal and carries no HR authority.
 */
public final class StoreDriverAuditScope {
    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

    private StoreDriverAuditScope() {}

    static <T> T call(Supplier<T> action) {
        Boolean previous = ACTIVE.get();
        ACTIVE.set(Boolean.TRUE);
        try {
            return action.get();
        } finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    public static boolean isActive() {
        return Boolean.TRUE.equals(ACTIVE.get());
    }

    public static void requireActive() {
        if (!isActive()) throw new IllegalStateException("Store driver service scope required");
    }
}
