package com.flowforge.tenant;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.MDC;

/**
 * Holds the active tenant in a thread-local for synchronous request and transaction work.
 * It is not propagated to other threads.
 */
public final class TenantContext {
    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private TenantContext() {}

    /**
     * Returns the tenant already bound to this thread; there is no fallback tenant.
     *
     * @return the bound tenant UUID
     * @throws NullPointerException if no tenant is bound
     */
    public static UUID requireTenantId() {
        return Objects.requireNonNull(CURRENT.get(), "No tenant context");
    }

    /**
     * Runs synchronous work in the supplied tenant scope. The outermost call clears the
     * thread-local and MDC binding in {@code finally}; a nested call for the same tenant
     * preserves the outer binding.
     *
     * @param <T> action result type
     * @param tenantId tenant to bind
     * @param action synchronous work to run
     * @return the action result
     * @throws NullPointerException if the tenant ID or action is null
     * @throws IllegalStateException if a different tenant is already bound
     */
    public static <T> T withTenant(UUID tenantId, Supplier<T> action) {
        Objects.requireNonNull(tenantId, "tenantId");
        UUID existing = CURRENT.get();
        if (existing != null && !existing.equals(tenantId)) {
            throw new IllegalStateException("Cannot switch the active tenant");
        }
        CURRENT.set(tenantId);
        MDC.put("tenantId", tenantId.toString());
        try {
            return action.get();
        } finally {
            if (existing == null) {
                clear();
            }
        }
    }

    static void bindRequest(UUID tenantId) {
        CURRENT.set(tenantId);
        MDC.put("tenantId", tenantId.toString());
    }

    static void clear() {
        CURRENT.remove();
        MDC.remove("tenantId");
    }
}
