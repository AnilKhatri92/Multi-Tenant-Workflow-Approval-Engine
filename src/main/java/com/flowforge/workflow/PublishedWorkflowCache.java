package com.flowforge.workflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Caches published definition snapshots for 15 minutes. The caller still verifies the version
 * in PostgreSQL; draft and archived versions use the supplied database read.
 */
@Component
class PublishedWorkflowCache {
    private static final Logger LOG = LoggerFactory.getLogger(PublishedWorkflowCache.class);
    private static final Duration TTL = Duration.ofMinutes(15);
    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    PublishedWorkflowCache(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    WorkflowDtos.WorkflowView get(UUID tenantId, WorkflowDefinition definition,
            Supplier<WorkflowDtos.WorkflowView> load) {
        // The caller loads the version from PostgreSQL under RLS before using this snapshot.
        // Archived and draft versions never rely on Redis, even if eviction has failed.
        if (definition.getStatus() != WorkflowStatus.PUBLISHED) {
            return load.get();
        }
        String key = key(tenantId, definition.getId());
        try {
            String raw = redis.opsForValue().get(key);
            if (raw != null) {
                var snapshot = json.readValue(raw, WorkflowDtos.WorkflowView.class);
                if (snapshot != null && definition.getId().equals(snapshot.id())
                        && snapshot.status() == WorkflowStatus.PUBLISHED) {
                    return snapshot;
                }
            }
        } catch (DataAccessException | JsonProcessingException ex) {
            LOG.warn("Published workflow cache read failed; reading PostgreSQL");
        }

        var snapshot = load.get();
        try {
            redis.opsForValue().set(key, json.writeValueAsString(snapshot), TTL);
        } catch (DataAccessException | JsonProcessingException ex) {
            LOG.warn("Published workflow cache write failed");
        }
        return snapshot;
    }

    /**
     * Evicts the affected snapshot after the publishing transaction commits.
     * A failed eviction is logged and the cached entry remains subject to expiry.
     *
     * @param event tenant and definition version affected by the change
     */
    @TransactionalEventListener
    public void evict(Changed event) {
        try {
            redis.delete(key(event.tenantId(), event.definitionId()));
        } catch (DataAccessException ex) {
            LOG.warn("Published workflow cache eviction failed; snapshot will expire");
        }
    }

    private String key(UUID tenantId, UUID definitionId) {
        return "flowforge:published:v1:" + tenantId + ":" + definitionId;
    }

    /**
     * Identifies a version whose cache entry may need eviction.
     *
     * @param tenantId tenant scope of the cache key
     * @param definitionId definition version ID
     */
    record Changed(UUID tenantId, UUID definitionId) {}
}
