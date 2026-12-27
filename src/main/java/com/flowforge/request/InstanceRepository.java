package com.flowforge.request;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface InstanceRepository extends JpaRepository<WorkflowInstance, WorkflowInstance.Key> {
    Optional<WorkflowInstance> findByTenantIdAndId(UUID tenantId, UUID id);

    Page<WorkflowInstance> findByTenantId(UUID tenantId, Pageable pageable);

    Page<WorkflowInstance> findByTenantIdAndRequesterId(UUID tenantId, UUID requesterId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select instance from WorkflowInstance instance where instance.tenantId = :tenantId and instance.id = :id")
    Optional<WorkflowInstance> lockInstance(UUID tenantId, UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select instance from WorkflowInstance instance
            where instance.tenantId = :tenantId and instance.id = :id and instance.requesterId = :actor
            """)
    Optional<WorkflowInstance> lockOwnedInstance(UUID tenantId, UUID id, UUID actor);
}
