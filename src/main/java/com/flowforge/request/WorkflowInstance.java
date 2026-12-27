package com.flowforge.request;

import com.fasterxml.jackson.databind.JsonNode;
import com.flowforge.tenant.TenantScopedEntity;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Getter
@Table(name = "workflow_instances")
@IdClass(WorkflowInstance.Key.class)
class WorkflowInstance extends TenantScopedEntity {
    @Id
    private UUID id;

    @Column(name = "workflow_definition_id", nullable = false, updatable = false)
    private UUID workflowDefinitionId;

    @Column(name = "requester_id", nullable = false, updatable = false)
    private UUID requesterId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private InstanceStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb", updatable = false)
    private JsonNode payload;

    @Version
    private Long version;

    private Instant submittedAt;
    private Instant completedAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected WorkflowInstance() {}

    WorkflowInstance(UUID tenantId, UUID definitionId, UUID requesterId, JsonNode payload, Instant now) {
        this.tenantId = tenantId;
        this.id = UUID.randomUUID();
        this.workflowDefinitionId = definitionId;
        this.requesterId = requesterId;
        this.payload = payload.deepCopy();
        this.status = InstanceStatus.DRAFT;
        this.createdAt = now;
        this.updatedAt = now;
    }

    void moveTo(InstanceStatus target, Instant now) {
        boolean valid = switch (status) {
            case DRAFT -> target == InstanceStatus.SUBMITTED || target == InstanceStatus.CANCELLED;
            case SUBMITTED -> target == InstanceStatus.IN_REVIEW || target == InstanceStatus.CANCELLED;
            case IN_REVIEW -> target == InstanceStatus.APPROVED || target == InstanceStatus.REJECTED
                    || target == InstanceStatus.RETURNED;
            default -> false;
        };
        if (!valid) {
            throw new InvalidStateTransitionException("Instance cannot move from " + status + " to " + target);
        }
        status = target;
        updatedAt = now;
        switch (target) {
            case SUBMITTED -> submittedAt = now;
            case APPROVED, REJECTED, RETURNED, CANCELLED -> completedAt = now;
            default -> { }
        }
    }

    record Key(UUID tenantId, UUID id) implements Serializable {}
}
