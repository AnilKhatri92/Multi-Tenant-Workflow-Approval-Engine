package com.flowforge.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.flowforge.tenant.TenantContext;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditWriter {
    private final JdbcTemplate jdbc;

    AuditWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Actor actor, EntityType type, UUID entityId, String action,
            JsonNode before, JsonNode after) {
        UUID tenantId = TenantContext.requireTenantId();
        // Serialize appenders even for a tenant's first entry. The lock is released on commit/rollback.
        jdbc.queryForObject("""
                select true from pg_catalog.pg_advisory_xact_lock(
                    pg_catalog.hashtextextended(concat('flowforge:audit:', cast(? as text)), 0))
                """, Boolean.class, tenantId);
        jdbc.update("""
                with prior as (
                    select sequence_number, entry_hash
                    from audit_logs where tenant_id = ? order by sequence_number desc limit 1
                ), entry as (
                    select cast(? as uuid) tenant_id, gen_random_uuid() id,
                           coalesce((select sequence_number + 1 from prior), 1) sequence_number,
                           cast(? as uuid) actor_id, cast(? as text) entity_type,
                           cast(? as uuid) entity_id, cast(? as text) action,
                           cast(? as jsonb) before_state, cast(? as jsonb) after_state,
                           cast(? as inet) ip_address, cast(? as text) trace_id,
                           (select entry_hash from prior) previous_hash, clock_timestamp() created_at
                )
                insert into audit_logs (tenant_id, id, sequence_number, actor_id, entity_type, entity_id, action,
                                        before_state, after_state, ip_address, trace_id, previous_hash, created_at, entry_hash)
                select entry.*, flowforge_audit_digest(tenant_id, id, sequence_number, actor_id, entity_type,
                           entity_id, action, before_state, after_state, ip_address, trace_id, previous_hash, created_at)
                from entry
                """, tenantId, tenantId, actor.id(), type.name(), entityId, action,
                json(before), json(after), actor.ipAddress(), MDC.get("traceId"));
    }

    private String json(JsonNode state) {
        return state == null ? null : state.toString();
    }

    public enum EntityType { WORKFLOW_INSTANCE, APPROVAL_TASK }

    public record Actor(UUID id, String ipAddress) {}
}
