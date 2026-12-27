package com.flowforge.tenant;

import org.springframework.boot.actuate.health.AbstractHealthIndicator;
import org.springframework.boot.actuate.health.Health;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reports whether the runtime database connection has the expected row-level security boundaries.
 */
@Component("tenantIsolation")
class TenantIsolationHealthIndicator extends AbstractHealthIndicator {
    private final JdbcTemplate jdbc;

    TenantIsolationHealthIndicator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Checks active row-level security, table ownership and bypass roles, and the absence
     * of a residual tenant setting on the probe connection.
     *
     * @param health health builder marked up or down
     */
    @Override
    protected void doHealthCheck(Health.Builder health) {
        Boolean enforced = jdbc.queryForObject("""
                select not (r.rolsuper or r.rolbypassrls)
                    and (select coalesce(bool_and(row_security_active(c.oid)
                              and not pg_has_role(c.relowner, 'MEMBER')), false)
                         from pg_class c join pg_namespace n on n.oid = c.relnamespace
                         where n.nspname = 'public' and c.relkind = 'r'
                               and exists (select 1 from pg_policy p where p.polrelid = c.oid))
                    and nullif(current_setting('app.current_tenant_id', true), '') is null
                from pg_roles r where r.rolname = current_user
                """, Boolean.class);
        if (Boolean.TRUE.equals(enforced)) {
            health.up();
        } else {
            health.down();
        }
    }
}
