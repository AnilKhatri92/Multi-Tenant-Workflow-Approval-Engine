package com.flowforge.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowforge.tenant.TenantContext;
import jakarta.servlet.http.HttpServletResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Provides 24-hour successful response replay for protected writes. Redis accelerates replay;
 * an atomic PostgreSQL receipt prevents duplicate execution even after cache loss.
 */
@Service
public class IdempotentWrite {
    private static final Logger LOG = LoggerFactory.getLogger(IdempotentWrite.class);
    private static final Duration TTL = Duration.ofHours(24);
    private static final String PENDING = "pending";
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    IdempotentWrite(StringRedisTemplate redis, JdbcTemplate jdbc, ObjectMapper json,
            PlatformTransactionManager manager) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.json = json;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Replays a committed response or runs the write in a new read-committed transaction.
     * A transaction lock serializes duplicates. Replay preserves the original status, body,
     * location when present, and trace header.
     *
     * @param route canonical operation identifier, including any resource ID
     * @param actor authenticated actor ID used to scope the key
     * @param key validated client key
     * @param input request data fingerprinted via application JSON serialization
     * @param target servlet response receiving the original trace header
     * @param write callback returning a successful response and joining the receipt transaction
     * @return the serialized original or replayed response
     * @throws ResponseStatusException with HTTP 409 if the key was committed with a different fingerprint
     * @throws IllegalStateException if serialization fails or the callback returns a non-success response
     */
    public ResponseEntity<byte[]> execute(String route, UUID actor, String key, Object input, HttpServletResponse target,
            Supplier<? extends ResponseEntity<?>> write) {
        UUID tenant = TenantContext.requireTenantId();
        String operation = hash(serialize(List.of(tenant, actor, route, key)));
        String fingerprint = hash(serialize(input));
        String redisKey = "flowforge:idempotency:v1:" + operation;
        Receipt cached = lookup(redisKey);
        if (cached != null) {
            return respond(cached, fingerprint, target);
        }

        // A pending/missing Redis key never proves the business operation did not commit.
        // The transaction lock and receipt are authoritative, including after Redis loss or process failure.
        Receipt receipt = transaction.execute(status -> {
            jdbc.queryForObject("""
                    select true from pg_catalog.pg_advisory_xact_lock(
                        pg_catalog.hashtextextended(concat('flowforge:receipt:', ?), 0))
                    """, Boolean.class, operation);
            Receipt previous = jdbc.query("""
                    select request_hash, status, location, trace_id, response_body, expires_at
                    from idempotency_receipts where tenant_id = ? and operation_key = ?
                    and expires_at > clock_timestamp()
                    """, (row, index) -> new Receipt(row.getString("request_hash"), row.getInt("status"),
                    row.getString("location"), row.getString("trace_id"), row.getBytes("response_body"),
                    row.getObject("expires_at", OffsetDateTime.class).toInstant()), tenant, operation)
                    .stream().findFirst().orElse(null);
            if (previous != null) {
                checkFingerprint(previous, fingerprint);
                return previous;
            }
            jdbc.update("delete from idempotency_receipts where tenant_id = ? and operation_key = ?",
                    tenant, operation);
            jdbc.update("""
                    delete from idempotency_receipts where (tenant_id, operation_key) in (
                        select tenant_id, operation_key from idempotency_receipts
                        where tenant_id = ? and expires_at <= clock_timestamp()
                        order by expires_at limit 32 for update skip locked
                    )
                    """, tenant);
            ResponseEntity<?> response = write.get();
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("Idempotent write did not return success");
            }
            var location = response.getHeaders().getLocation();
            var created = new Receipt(fingerprint, response.getStatusCode().value(),
                    location == null ? null : location.toASCIIString(), MDC.get("traceId"),
                    serialize(response.getBody()), Instant.now().plus(TTL));
            jdbc.update("""
                    insert into idempotency_receipts
                        (tenant_id, operation_key, request_hash, status, location, trace_id, response_body, expires_at)
                    values (?, ?, ?, ?, ?, ?, ?, ?)
                    """, tenant, operation, created.fingerprint(), created.status(), created.location(),
                    created.traceId(), created.body(), created.expiresAt().atOffset(ZoneOffset.UTC));
            return created;
        });
        remember(redisKey, receipt);
        return respond(receipt, fingerprint, target);
    }

    private Receipt lookup(String key) {
        try {
            if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, PENDING, TTL))) {
                return null;
            }
            String value = redis.opsForValue().get(key);
            if (value == null || PENDING.equals(value)) {
                return null;
            }
            Receipt receipt = json.readValue(value, Receipt.class);
            return receipt.expiresAt().isAfter(Instant.now()) ? receipt : null;
        } catch (DataAccessException | JsonProcessingException ex) {
            LOG.warn("Idempotency cache unavailable; using the transaction receipt");
            return null;
        }
    }

    private void remember(String key, Receipt receipt) {
        Duration remaining = Duration.between(Instant.now(), receipt.expiresAt());
        if (remaining.isNegative() || remaining.isZero()) {
            return;
        }
        try {
            redis.opsForValue().set(key, json.writeValueAsString(receipt), remaining);
        } catch (DataAccessException | JsonProcessingException ex) {
            LOG.warn("Idempotency cache write failed; the transaction receipt is retained");
        }
    }

    private ResponseEntity<byte[]> respond(Receipt receipt, String fingerprint, HttpServletResponse target) {
        checkFingerprint(receipt, fingerprint);
        // Replace the new request's trace header rather than adding a second value.
        target.setHeader("X-Trace-Id", receipt.traceId());
        var response = ResponseEntity.status(receipt.status()).contentType(MediaType.APPLICATION_JSON);
        if (receipt.location() != null) {
            response.header("Location", receipt.location());
        }
        return response.body(receipt.body());
    }

    private void checkFingerprint(Receipt receipt, String fingerprint) {
        if (!receipt.fingerprint().equals(fingerprint)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency-Key has already been used for a different request");
        }
    }

    private byte[] serialize(Object value) {
        try {
            return json.writeValueAsBytes(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialize idempotent request or response", ex);
        }
    }

    private String hash(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private record Receipt(String fingerprint, int status, String location, String traceId, byte[] body,
            Instant expiresAt) {}
}
