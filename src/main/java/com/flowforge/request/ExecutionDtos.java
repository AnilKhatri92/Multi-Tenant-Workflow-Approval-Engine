package com.flowforge.request;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;

/**
 * Defines the transport shapes for instance and approval-task APIs.
 */
public final class ExecutionDtos {
    private ExecutionDtos() {}

    /**
     * Commands for acting on a pending assigned task.
     */
    public enum Action {
        /** Accepts the task and advances sequential routing. */
        APPROVE,
        /** Rejects the request and ends review. */
        REJECT,
        /** Returns the request and ends review. */
        RETURN,
        /** Transfers the pending task without resolving it. */
        DELEGATE
    }

    /**
     * Input for creating a draft instance.
     *
     * @param workflowDefinitionId published definition version to pin
     * @param payload JSON object containing the request data
     */
    public record CreateInstance(@NotNull UUID workflowDefinitionId, @NotNull JsonNode payload) {}

    /**
     * Command to apply to the current task attempt.
     *
     * @param action requested command
     * @param version expected nonnegative optimistic version
     * @param delegateTo target approver ID for delegation; null for other actions
     */
    public record TaskAction(@NotNull Action action, @NotNull @PositiveOrZero Long version, UUID delegateTo) {}

    /**
     * Snapshot of a request instance.
     *
     * @param id instance ID
     * @param workflowDefinitionId pinned definition version ID
     * @param requesterId request owner
     * @param status lifecycle state
     * @param payload request data
     * @param version optimistic version
     * @param submittedAt submission time, or null before submission
     * @param completedAt terminal transition time, or null while active
     * @param createdAt creation time
     * @param updatedAt last update time
     */
    public record InstanceView(UUID id, UUID workflowDefinitionId, UUID requesterId, InstanceStatus status,
            JsonNode payload, Long version, Instant submittedAt, Instant completedAt, Instant createdAt,
            Instant updatedAt) {}

    /**
     * Snapshot of an approval task attempt.
     *
     * @param id task ID
     * @param workflowInstanceId owning instance ID
     * @param workflowStepId step in the pinned definition
     * @param attemptNumber one-based attempt number
     * @param assigneeId current assignee
     * @param delegatedById previous assignee who delegated it, or null
     * @param delegatedAt last delegation time, or null
     * @param status routing or resolution state
     * @param version optimistic version required by the action endpoint
     * @param dueAt SLA deadline, or null
     * @param resolvedAt resolution time, or null while pending
     * @param createdAt creation time
     * @param updatedAt last update time
     */
    public record TaskView(UUID id, UUID workflowInstanceId, UUID workflowStepId, int attemptNumber,
            UUID assigneeId, UUID delegatedById, Instant delegatedAt, TaskStatus status, Long version,
            Instant dueAt, Instant resolvedAt, Instant createdAt, Instant updatedAt) {}

    /**
     * Assigned task paired with its request.
     *
     * @param task task snapshot
     * @param instance owning instance snapshot
     */
    public record TaskDetail(TaskView task, InstanceView instance) {}

    /**
     * Paged execution results.
     *
     * @param <T> item type
     * @param items items in this page
     * @param page zero-based page number
     * @param size requested page capacity
     * @param totalElements total matching records
     * @param totalPages total pages
     */
    public record PageView<T>(List<T> items, int page, int size, long totalElements, int totalPages) {
        static <T> PageView<T> of(Page<T> page) {
            return new PageView<>(page.getContent(), page.getNumber(), page.getSize(),
                    page.getTotalElements(), page.getTotalPages());
        }
    }
}
