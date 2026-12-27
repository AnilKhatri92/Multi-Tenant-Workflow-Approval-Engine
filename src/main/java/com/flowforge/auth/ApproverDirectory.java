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

@Service
public class ApproverDirectory {
    private final NamedParameterJdbcTemplate jdbc;

    ApproverDirectory(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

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
