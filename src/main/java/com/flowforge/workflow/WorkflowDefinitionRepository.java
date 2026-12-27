package com.flowforge.workflow;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * Queries tenant-local workflow versions and serializes changes to the same workflow family.
 */
interface WorkflowDefinitionRepository extends JpaRepository<WorkflowDefinition, WorkflowDefinition.Key> {
    Optional<WorkflowDefinition> findByTenantIdAndId(UUID tenantId, UUID id);

    Optional<WorkflowDefinition> findByTenantIdAndWorkflowKeyAndStatus(
            UUID tenantId, String workflowKey, WorkflowStatus status);

    Optional<WorkflowDefinition> findFirstByTenantIdAndWorkflowKeyOrderByVersionNumberDesc(
            UUID tenantId, String workflowKey);

    Page<WorkflowDefinition> findByTenantId(UUID tenantId, Pageable pageable);

    @Query("select definition.workflowKey from WorkflowDefinition definition where definition.tenantId = :tenantId and definition.id = :id")
    Optional<String> findWorkflowKey(UUID tenantId, UUID id);

    /**
     * Acquires a PostgreSQL advisory lock that is held until the current transaction ends.
     *
     * @param tenantId active tenant ID
     * @param workflowKey workflow family key
     * @return a true marker after the lock is acquired
     */
    @Query(value = """
            select true from pg_catalog.pg_advisory_xact_lock(
                pg_catalog.hashtextextended(concat('flowforge:workflow:', cast(:tenantId as text), ':', :workflowKey), 0))
            """, nativeQuery = true)
    boolean lockWorkflowFamily(UUID tenantId, String workflowKey);
}
