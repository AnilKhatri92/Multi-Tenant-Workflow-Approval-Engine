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

    record Entry(UUID id, long sequenceNumber, UUID actorId, String entityType, UUID entityId,
            String action, JsonNode beforeState, JsonNode afterState, String ipAddress, String traceId,
            String previousHash, String entryHash, OffsetDateTime createdAt) {}

    record Integrity(long entryCount, Long firstInvalidSequence) {}
}
