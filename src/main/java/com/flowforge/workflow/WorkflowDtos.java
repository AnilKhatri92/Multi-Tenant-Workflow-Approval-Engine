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

public final class WorkflowDtos {
    private WorkflowDtos() {}

    public record CreateWorkflow(
            @NotBlank @Size(max = 100) @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$") String workflowKey,
            @NotNull @Valid DraftInput draft) {}

    public record DraftInput(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 4000) String description,
            @NotNull @Size(max = 100) List<@NotNull @Valid StepInput> steps) {}

    public record StepInput(
            @Positive int stepOrder,
            @NotBlank @Size(max = 160) String name,
            @NotNull UUID approverId,
            JsonNode condition,
            @Positive Integer slaHours,
            UUID escalationApproverId) {}

    public record StepView(UUID id, int stepOrder, String name, UUID approverId, JsonNode condition,
            Integer slaHours, UUID escalationApproverId) {}

    public record WorkflowView(UUID id, String workflowKey, int versionNumber, String name, String description,
            WorkflowStatus status, UUID createdBy, Instant createdAt, Instant updatedAt, Instant publishedAt,
            List<StepView> steps) {}

    public record WorkflowPage(List<WorkflowView> items, int page, int size, long totalElements, int totalPages) {}
}
