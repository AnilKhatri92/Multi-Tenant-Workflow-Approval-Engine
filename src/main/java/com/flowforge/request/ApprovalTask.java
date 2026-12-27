package com.flowforge.request;

import com.flowforge.tenant.TenantScopedEntity;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

@Entity
@Getter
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

    void resolve(TaskStatus target, Instant now) {
        requirePending();
        if (target == TaskStatus.PENDING) {
            throw new InvalidStateTransitionException("A task cannot be resolved to PENDING");
        }
        status = target;
        resolvedAt = now;
        updatedAt = now;
    }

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

    void requirePending() {
        if (status != TaskStatus.PENDING) {
            throw new InvalidStateTransitionException("Task is already " + status);
        }
    }

    record Key(UUID tenantId, UUID id) implements Serializable {}
}
