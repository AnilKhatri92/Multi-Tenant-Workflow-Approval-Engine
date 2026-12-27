package com.flowforge.request;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * Provides tenant-scoped task access, including scalar parent lookups used before taking aggregate locks.
 */
interface TaskRepository extends JpaRepository<ApprovalTask, ApprovalTask.Key> {
    Optional<ApprovalTask> findByTenantIdAndId(UUID tenantId, UUID id);

    List<ApprovalTask> findByTenantIdAndWorkflowInstanceId(UUID tenantId, UUID instanceId);

    Page<ApprovalTask> findByTenantIdAndAssigneeIdAndStatus(UUID tenantId, UUID assignee, TaskStatus status,
            Pageable pageable);

    @Query("select task.workflowInstanceId from ApprovalTask task where task.tenantId = :tenantId and task.id = :id")
    Optional<UUID> findInstanceId(UUID tenantId, UUID id);

    @Query("""
            select task.workflowInstanceId from ApprovalTask task
            where task.tenantId = :tenantId and task.id = :id and task.assigneeId = :assignee
            """)
    Optional<UUID> findAssignedInstanceId(UUID tenantId, UUID id, UUID assignee);
}
