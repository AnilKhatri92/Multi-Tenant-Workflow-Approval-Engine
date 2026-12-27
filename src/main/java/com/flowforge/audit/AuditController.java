package com.flowforge.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowforge.tenant.TenantContext;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes tenant-scoped audit reads and integrity checks to callers with a bearer token
 * and the {@code AUDITOR} role; other authenticated roles receive HTTP 403.
 */
@RestController
@RequestMapping("/api/v1/audit-logs")
@PreAuthorize("hasRole('AUDITOR')")
@SecurityRequirement(name = "bearerAuth")
class AuditController {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    AuditController(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Lists audit entries in sequence order using a read-only transaction.
     * Invalid cursor or limit values yield HTTP 400.
     *
     * @param after exclusive lower bound on the sequence number
     * @param limit maximum entries to return
     * @return HTTP 200 with the matching audit entries
     */
    @GetMapping
    @Transactional(readOnly = true)
    public List<Entry> list(@RequestParam(defaultValue = "0") @Min(0) long after,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return jdbc.query("""
                select *, host(ip_address) remote_ip, encode(entry_hash, 'hex') digest,
                       encode(previous_hash, 'hex') prior_digest
                from audit_logs where tenant_id = ? and sequence_number > ?
                order by sequence_number limit ?
                """, (row, index) -> new Entry(row.getObject("id", UUID.class), row.getLong("sequence_number"),
                row.getObject("actor_id", UUID.class), row.getString("entity_type"),
                row.getObject("entity_id", UUID.class), row.getString("action"),
                state(row, "before_state"), state(row, "after_state"), row.getString("remote_ip"),
                row.getString("trace_id"), row.getString("prior_digest"), row.getString("digest"),
                row.getObject("created_at", OffsetDateTime.class)), TenantContext.requireTenantId(), after, limit);
    }

    /**
     * Checks sequence continuity, previous links, and recomputed digests in the current tenant.
     * It does not compare against any external checkpoint.
     *
     * @return HTTP 200 with the entry count and first invalid sequence, if any
     */
    @GetMapping("/integrity")
    @Transactional(readOnly = true)
    public Integrity verify() {
        return jdbc.queryForObject("""
                with chain as (
                    select *, lag(entry_hash) over (order by sequence_number) expected_previous,
                           row_number() over (order by sequence_number) expected_sequence
                    from audit_logs where tenant_id = ?
                )
                select count(*) entry_count, min(sequence_number) filter (where
                    sequence_number <> expected_sequence or previous_hash is distinct from expected_previous
                    or entry_hash <> flowforge_audit_digest(tenant_id, id, sequence_number, actor_id, entity_type,
                        entity_id, action, before_state, after_state, ip_address, trace_id, previous_hash, created_at)
                ) first_invalid from chain
                """, (row, index) -> new Integrity(row.getLong("entry_count"), row.getObject("first_invalid", Long.class)),
                TenantContext.requireTenantId());
    }

    private JsonNode state(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        try {
            return value == null ? null : json.readTree(value);
        } catch (IOException ex) {
            throw new SQLException("Invalid audit JSON", ex);
        }
    }

    /**
     * Persisted audit entry returned by the read API.
     *
     * @param id entry ID
     * @param sequenceNumber tenant-local sequence number
     * @param actorId acting user, or null if absent
     * @param entityType resource category
     * @param entityId audited resource ID
     * @param action recorded change
     * @param beforeState previous JSON snapshot, or null
     * @param afterState resulting JSON snapshot, or null
     * @param ipAddress remote IP address, or null
     * @param traceId request trace ID, or null
     * @param previousHash previous digest in hexadecimal, or null for the first entry
     * @param entryHash entry digest in hexadecimal
     * @param createdAt entry timestamp
     */
    record Entry(UUID id, long sequenceNumber, UUID actorId, String entityType, UUID entityId,
            String action, JsonNode beforeState, JsonNode afterState, String ipAddress, String traceId,
            String previousHash, String entryHash, OffsetDateTime createdAt) {}

    /**
     * Result of verifying the stored tenant audit chain.
     *
     * @param entryCount number of entries checked
     * @param firstInvalidSequence lowest invalid sequence, or null if none was found
     */
    record Integrity(long entryCount, Long firstInvalidSequence) {}
}
