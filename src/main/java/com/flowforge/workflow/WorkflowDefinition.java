package com.flowforge.workflow;

import com.flowforge.tenant.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * Stores one tenant-local version of a workflow family, including its publication state.
 */
@Entity
@Table(name = "workflow_definitions")
@IdClass(WorkflowDefinition.Key.class)
class WorkflowDefinition extends TenantScopedEntity {
    @Id
    UUID id;

    @Column(name = "workflow_key", nullable = false, length = 100, updatable = false)
    String workflowKey;

    @Column(name = "version_number", nullable = false, updatable = false)
    int versionNumber;

    @Column(nullable = false, length = 160)
    String name;

    @Column(columnDefinition = "text")
    String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    WorkflowStatus status;

    @Column(name = "created_by", nullable = false, updatable = false)
    UUID createdBy;

    @Column(name = "published_at")
    Instant publishedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    protected WorkflowDefinition() {}

    WorkflowDefinition(UUID tenantId, String workflowKey, int versionNumber, UUID actor,
            String name, String description, Instant now) {
        this.tenantId = tenantId;
        this.id = UUID.randomUUID();
        this.workflowKey = workflowKey;
        this.versionNumber = versionNumber;
        this.createdBy = actor;
        this.status = WorkflowStatus.DRAFT;
        this.createdAt = now;
        revise(name, description, now);
    }

    void revise(String name, String description, Instant now) {
        this.name = name.strip();
        this.description = description;
        this.updatedAt = now;
    }

    void publish(Instant now) {
        status = WorkflowStatus.PUBLISHED;
        publishedAt = now;
        updatedAt = now;
    }

    void archive(Instant now) {
        status = WorkflowStatus.ARCHIVED;
        updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public String getWorkflowKey() {
        return workflowKey;
    }

    public int getVersionNumber() {
        return versionNumber;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public WorkflowStatus getStatus() {
        return status;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    /**
     * Composite identity of a workflow definition version.
     *
     * @param tenantId tenant key component
     * @param id definition version key component
     */
    record Key(UUID tenantId, UUID id) implements Serializable {}
}
