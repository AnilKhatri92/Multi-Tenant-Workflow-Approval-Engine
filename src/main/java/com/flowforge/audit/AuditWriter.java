package com.flowforge.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.flowforge.tenant.TenantContext;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Appends tenant-scoped execution history with before and after JSONB snapshots.
 * The database computes a linked digest and protects the table against ordinary mutation.
 */
@Service
public class AuditWriter {
    private final JdbcTemplate jdbc;

    AuditWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Serializes appends for the active tenant and writes the next chained entry in the caller's
     * transaction, so rolling back the business write also removes the audit entry.
     *
     * @param actor actor ID and remote-address metadata
     * @param type category of the audited resource
     * @param entityId identifier of the audited resource
     * @param action recorded action or resulting status
     * @param before previous snapshot, or null if absent
     * @param after resulting snapshot, or null if absent
     * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
     */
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

    /**
     * Execution resource categories recorded in audit entries.
     */
    public enum EntityType {
        /** Instance creation or lifecycle transition. */
        WORKFLOW_INSTANCE,
        /** Task assignment, delegation, routing, or resolution. */
        APPROVAL_TASK
    }

    /**
     * Actor metadata supplied with an audited operation.
     *
     * @param id tenant user ID, or null when absent
     * @param ipAddress remote address stored as PostgreSQL inet, or null when absent
     */
    public record Actor(UUID id, String ipAddress) {}
}
