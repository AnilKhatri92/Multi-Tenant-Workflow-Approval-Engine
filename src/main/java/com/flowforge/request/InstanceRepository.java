package com.flowforge.request;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

/**
 * Loads tenant-local instances and acquires the aggregate locks used for execution changes.
 */
interface InstanceRepository extends JpaRepository<WorkflowInstance, WorkflowInstance.Key> {
    Optional<WorkflowInstance> findByTenantIdAndId(UUID tenantId, UUID id);

    Page<WorkflowInstance> findByTenantId(UUID tenantId, Pageable pageable);

    Page<WorkflowInstance> findByTenantIdAndRequesterId(UUID tenantId, UUID requesterId, Pageable pageable);

    /**
     * Locks a visible instance for the current write transaction.
     *
     * @param tenantId active tenant ID
     * @param id instance ID
     * @return the locked instance, or empty if not visible
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select instance from WorkflowInstance instance where instance.tenantId = :tenantId and instance.id = :id")
    Optional<WorkflowInstance> lockInstance(UUID tenantId, UUID id);

    /**
     * Locks a visible instance only when the requester owns it.
     *
     * @param tenantId active tenant ID
     * @param id instance ID
     * @param actor expected requester ID
     * @return the locked instance, or empty if it is not owned and visible
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select instance from WorkflowInstance instance
            where instance.tenantId = :tenantId and instance.id = :id and instance.requesterId = :actor
            """)
    Optional<WorkflowInstance> lockOwnedInstance(UUID tenantId, UUID id, UUID actor);
}
