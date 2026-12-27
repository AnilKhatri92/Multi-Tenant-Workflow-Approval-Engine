package com.flowforge.request;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;

public final class ExecutionDtos {
    private ExecutionDtos() {}

    public enum Action { APPROVE, REJECT, RETURN, DELEGATE }

    public record CreateInstance(@NotNull UUID workflowDefinitionId, @NotNull JsonNode payload) {}

    public record TaskAction(@NotNull Action action, @NotNull @PositiveOrZero Long version, UUID delegateTo) {}

    public record InstanceView(UUID id, UUID workflowDefinitionId, UUID requesterId, InstanceStatus status,
            JsonNode payload, Long version, Instant submittedAt, Instant completedAt, Instant createdAt,
            Instant updatedAt) {}

    public record TaskView(UUID id, UUID workflowInstanceId, UUID workflowStepId, int attemptNumber,
            UUID assigneeId, UUID delegatedById, Instant delegatedAt, TaskStatus status, Long version,
            Instant dueAt, Instant resolvedAt, Instant createdAt, Instant updatedAt) {}

    public record TaskDetail(TaskView task, InstanceView instance) {}

    public record PageView<T>(List<T> items, int page, int size, long totalElements, int totalPages) {
        static <T> PageView<T> of(Page<T> page) {
            return new PageView<>(page.getContent(), page.getNumber(), page.getSize(),
                    page.getTotalElements(), page.getTotalPages());
        }
    }
}
