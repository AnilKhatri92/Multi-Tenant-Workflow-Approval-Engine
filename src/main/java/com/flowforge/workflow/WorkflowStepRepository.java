package com.flowforge.workflow;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface WorkflowStepRepository extends JpaRepository<WorkflowStep, WorkflowStep.Key> {
    List<WorkflowStep> findByTenantIdAndWorkflowDefinitionIdOrderByStepOrder(UUID tenantId, UUID definitionId);

    List<WorkflowStep> findByTenantIdAndWorkflowDefinitionIdInOrderByStepOrder(
            UUID tenantId, Collection<UUID> definitionIds);

    @Modifying
    @Query("delete from WorkflowStep step where step.tenantId = :tenantId and step.workflowDefinitionId = :definitionId")
    void deleteDraftSteps(UUID tenantId, UUID definitionId);
}
