package com.flowforge.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.flowforge.tenant.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Stores one ordered step within a definition version, including its JSONB condition and SLA.
 */
@Entity
@Table(name = "workflow_steps")
@IdClass(WorkflowStep.Key.class)
class WorkflowStep extends TenantScopedEntity {
    @Id
    UUID id;

    @Column(name = "workflow_definition_id", nullable = false, updatable = false)
    UUID workflowDefinitionId;

    @Column(name = "step_order", nullable = false)
    int stepOrder;

    @Column(nullable = false, length = 160)
    String name;

    @Column(name = "approver_id", nullable = false)
    UUID approverId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "condition_json", columnDefinition = "jsonb")
    JsonNode condition;

    @Column(name = "sla_hours")
    Integer slaHours;

    @Column(name = "escalation_approver_id")
    UUID escalationApproverId;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    protected WorkflowStep() {}

    WorkflowStep(UUID tenantId, UUID definitionId, WorkflowDtos.StepInput input, Instant now) {
        this.tenantId = tenantId;
        this.id = UUID.randomUUID();
        this.workflowDefinitionId = definitionId;
        this.stepOrder = input.stepOrder();
        this.name = input.name().strip();
        this.approverId = input.approverId();
        this.condition = input.condition() == null || input.condition().isNull() ? null : input.condition().deepCopy();
        this.slaHours = input.slaHours();
        this.escalationApproverId = input.escalationApproverId();
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getWorkflowDefinitionId() {
        return workflowDefinitionId;
    }

    public int getStepOrder() {
        return stepOrder;
    }

    public String getName() {
        return name;
    }

    public UUID getApproverId() {
        return approverId;
    }

    public JsonNode getCondition() {
        return condition;
    }

    public Integer getSlaHours() {
        return slaHours;
    }

    public UUID getEscalationApproverId() {
        return escalationApproverId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    /**
     * Composite identity of a workflow step.
     *
     * @param tenantId tenant key component
     * @param id step key component
     */
    record Key(UUID tenantId, UUID id) implements Serializable {}
}
