package com.flowforge.tenant;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.MDC;

public final class TenantContext {
    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private TenantContext() {}

    public static UUID requireTenantId() {
        return Objects.requireNonNull(CURRENT.get(), "No tenant context");
    }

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
