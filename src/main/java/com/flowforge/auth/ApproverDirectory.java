package com.flowforge.auth;

import com.flowforge.tenant.TenantContext;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Exposes tenant-scoped approver eligibility to other modules without exposing auth repositories.
 */
@Service
public class ApproverDirectory {
    private final NamedParameterJdbcTemplate jdbc;

    ApproverDirectory(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Uses the caller's transaction to check for enabled users with the {@code APPROVER} role.
     *
     * @param candidates user IDs to test
     * @return eligible IDs from the active tenant; empty if none qualify
     * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
     */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Set<UUID> findEnabledApprovers(Set<UUID> candidates) {
        if (candidates.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.query("""
                select u.id from users u
                join user_roles ur on ur.tenant_id = u.tenant_id and ur.user_id = u.id
                join roles r on r.tenant_id = ur.tenant_id and r.id = ur.role_id
                where u.tenant_id = :tenantId and u.id in (:ids) and u.enabled and r.name = :role
                """, Map.of("tenantId", TenantContext.requireTenantId(), "ids", candidates,
                "role", RoleName.APPROVER.name()), (row, index) -> row.getObject("id", UUID.class)));
    }
}
