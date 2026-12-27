package com.flowforge.request;

import com.flowforge.tenant.TenantScopedEntity;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * Tenant-scoped approval attempt for one step of a pinned instance. The JPA version is exposed
 * as the expected version for task actions.
 */
@Entity
@Table(name = "approval_tasks")
@IdClass(ApprovalTask.Key.class)
class ApprovalTask extends TenantScopedEntity {
    @Id
    private UUID id;

    @Column(nullable = false, updatable = false)
    private UUID workflowInstanceId;

    @Column(nullable = false, updatable = false)
    private UUID workflowDefinitionId;

    @Column(nullable = false, updatable = false)
    private UUID workflowStepId;

    @Column(nullable = false, updatable = false)
    private int attemptNumber;

    @Column(nullable = false)
    private UUID assigneeId;

    private UUID delegatedById;
    private Instant delegatedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TaskStatus status;

    @Version
    private Long version;

    private Instant dueAt;
    private Instant resolvedAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected ApprovalTask() {}

    ApprovalTask(UUID tenantId, WorkflowInstance instance, UUID stepId, UUID assigneeId,
            int attemptNumber, Instant now, Instant dueAt) {
        this.tenantId = tenantId;
        this.id = UUID.randomUUID();
        this.workflowInstanceId = instance.getId();
        this.workflowDefinitionId = instance.getWorkflowDefinitionId();
        this.workflowStepId = stepId;
        this.assigneeId = assigneeId;
        this.attemptNumber = attemptNumber;
        this.status = TaskStatus.PENDING;
        this.createdAt = now;
        this.updatedAt = now;
        this.dueAt = dueAt;
    }

    /**
     * Closes a pending task and sets its resolution timestamp.
     *
     * @param target non-pending target status
     * @param now resolution time
     * @throws InvalidStateTransitionException if the task is not pending or the target is pending
     */
    void resolve(TaskStatus target, Instant now) {
        requirePending();
        if (target == TaskStatus.PENDING) {
            throw new InvalidStateTransitionException("A task cannot be resolved to PENDING");
        }
        status = target;
        resolvedAt = now;
        updatedAt = now;
    }

    /**
     * Changes the assignee without resolving the task or resetting its SLA deadline.
     *
     * @param userId replacement assignee ID
     * @param now delegation time
     * @throws InvalidStateTransitionException if the task is not pending or already has that assignee
     */
    void delegate(UUID userId, Instant now) {
        requirePending();
        if (assigneeId.equals(userId)) {
            throw new InvalidStateTransitionException("Delegate must differ from the current assignee");
        }
        delegatedById = assigneeId;
        delegatedAt = now;
        assigneeId = userId;
        updatedAt = now;
    }

    /**
     * Checks that the task has not been resolved.
     *
     * @throws InvalidStateTransitionException if the task is not pending
     */
    void requirePending() {
        if (status != TaskStatus.PENDING) {
            throw new InvalidStateTransitionException("Task is already " + status);
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getWorkflowInstanceId() {
        return workflowInstanceId;
    }

    public UUID getWorkflowDefinitionId() {
        return workflowDefinitionId;
    }

    public UUID getWorkflowStepId() {
        return workflowStepId;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public UUID getAssigneeId() {
        return assigneeId;
    }

    public UUID getDelegatedById() {
        return delegatedById;
    }

    public Instant getDelegatedAt() {
        return delegatedAt;
    }

    public TaskStatus getStatus() {
        return status;
    }

    public Long getVersion() {
        return version;
    }

    public Instant getDueAt() {
        return dueAt;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    /**
     * Composite identity of an approval task.
     *
     * @param tenantId tenant key component
     * @param id task key component
     */
    record Key(UUID tenantId, UUID id) implements Serializable {}
}
