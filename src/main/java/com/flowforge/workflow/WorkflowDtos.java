package com.flowforge.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Defines transport shapes for configuring and reading workflow definitions.
 */
public final class WorkflowDtos {
    private WorkflowDtos() {}

    /**
     * Initial workflow definition input.
     *
     * @param workflowKey tenant-local family key
     * @param draft content of the first draft
     */
    public record CreateWorkflow(
            @NotBlank @Size(max = 100) @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$") String workflowKey,
            @NotNull @Valid DraftInput draft) {}

    /**
     * Editable content of a definition version.
     *
     * @param name display name
     * @param description optional description
     * @param steps configured steps; publication requires contiguous order starting at one
     */
    public record DraftInput(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 4000) String description,
            @NotNull @Size(max = 100) List<@NotNull @Valid StepInput> steps) {}

    /**
     * Editable settings for one approval step.
     *
     * @param stepOrder positive sequence position
     * @param name step display name
     * @param approverId primary approver in the active tenant
     * @param condition JSON rule, or null for an unconditional step
     * @param slaHours positive SLA duration in hours, or null
     * @param escalationApproverId optional distinct approver for escalation; requires an SLA
     */
    public record StepInput(
            @Positive int stepOrder,
            @NotBlank @Size(max = 160) String name,
            @NotNull UUID approverId,
            JsonNode condition,
            @Positive Integer slaHours,
            UUID escalationApproverId) {}

    /**
     * Snapshot of a configured step.
     *
     * @param id step ID
     * @param stepOrder sequence position
     * @param name display name
     * @param approverId primary approver ID
     * @param condition JSON rule, or null for an unconditional step
     * @param slaHours SLA hours, or null
     * @param escalationApproverId alternate approver ID, or null
     */
    public record StepView(UUID id, int stepOrder, String name, UUID approverId, JsonNode condition,
            Integer slaHours, UUID escalationApproverId) {}

    /**
     * Snapshot of one definition version.
     *
     * @param id version ID
     * @param workflowKey tenant-local family key
     * @param versionNumber version number within the family
     * @param name display name
     * @param description optional description
     * @param status publication status
     * @param createdBy user who created the version
     * @param createdAt creation time
     * @param updatedAt last update time
     * @param publishedAt publication time, or null for a draft
     * @param steps steps in sequence order
     */
    public record WorkflowView(UUID id, String workflowKey, int versionNumber, String name, String description,
            WorkflowStatus status, UUID createdBy, Instant createdAt, Instant updatedAt, Instant publishedAt,
            List<StepView> steps) {}

    /**
     * Paged definition results.
     *
     * @param items versions in this page
     * @param page zero-based page number
     * @param size requested page capacity
     * @param totalElements total matching versions
     * @param totalPages total pages
     */
    public record WorkflowPage(List<WorkflowView> items, int page, int size, long totalElements, int totalPages) {}
}
