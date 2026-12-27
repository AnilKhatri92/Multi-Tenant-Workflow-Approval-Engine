package com.flowforge.notification;

import java.util.UUID;

public record TaskNotification(UUID taskId, UUID instanceId, UUID assigneeId, Type type, String status) {
    public enum Type { TASK_ASSIGNED, TASK_COMPLETED }
}
