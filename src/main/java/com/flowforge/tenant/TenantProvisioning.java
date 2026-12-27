package com.flowforge.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the tenant registry row as the first database step in onboarding.
 */
@Service
public class TenantProvisioning {
    private final JdbcTemplate jdbc;

    TenantProvisioning(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts the row for the bound tenant ID in the caller's transaction.
     *
     * @param slug globally unique tenant slug
     * @param name tenant display name, stripped before storage
     * @throws TenantSlugTakenException if the slug already exists
     * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void create(String slug, String name) {
        int inserted = jdbc.update("""
                insert into tenants (id, slug, name) values (?, ?, ?)
                on conflict (slug) do nothing
                """, TenantContext.requireTenantId(), slug, name.strip());
        if (inserted == 0) {
            throw new TenantSlugTakenException();
        }
    }

    /**
     * Signals that the tenant insert was skipped because its slug already exists.
     * The registration controller converts this failure to HTTP 409 Conflict.
     */
    public static final class TenantSlugTakenException extends RuntimeException {}
}

@Entity
@Table(name = "tenants")
class Tenant {
    @Id
    UUID id;

    @Column(nullable = false, length = 63)
    String slug;

    @Column(nullable = false, length = 160)
    String name;
}
