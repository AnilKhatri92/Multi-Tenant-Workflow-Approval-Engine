package com.flowforge.workflow;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface WorkflowDefinitionRepository extends JpaRepository<WorkflowDefinition, WorkflowDefinition.Key> {
    Optional<WorkflowDefinition> findByTenantIdAndId(UUID tenantId, UUID id);

    Optional<WorkflowDefinition> findByTenantIdAndWorkflowKeyAndStatus(
            UUID tenantId, String workflowKey, WorkflowStatus status);

    Optional<WorkflowDefinition> findFirstByTenantIdAndWorkflowKeyOrderByVersionNumberDesc(
            UUID tenantId, String workflowKey);

    Page<WorkflowDefinition> findByTenantId(UUID tenantId, Pageable pageable);

    @Query("select definition.workflowKey from WorkflowDefinition definition where definition.tenantId = :tenantId and definition.id = :id")
    Optional<String> findWorkflowKey(UUID tenantId, UUID id);

    @Query(value = """
            select true from pg_catalog.pg_advisory_xact_lock(
                pg_catalog.hashtextextended(concat('flowforge:workflow:', cast(:tenantId as text), ':', :workflowKey), 0))
            """, nativeQuery = true)
    boolean lockWorkflowFamily(UUID tenantId, String workflowKey);
}
