package com.flowforge.notification;

import java.util.UUID;

/**
 * In-process task event used to create a transactional outbox entry.
 *
 * @param taskId task identifier
 * @param instanceId owning workflow instance ID
 * @param assigneeId assignee at publication time
 * @param type assignment or completion
 * @param status task status at publication time
 */
public record TaskNotification(UUID taskId, UUID instanceId, UUID assigneeId, Type type, String status) {
    /**
     * Distinguishes assignment and completion events stored in the outbox.
     */
    public enum Type {
        /** A task was assigned or delegated to an approver. */
        TASK_ASSIGNED,
        /** An assigned task attempt was resolved. */
        TASK_COMPLETED
    }
}
