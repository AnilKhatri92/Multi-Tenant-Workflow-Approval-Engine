package com.flowforge.request;

/**
 * Routing or resolution state of an approval task attempt. Only pending tasks can be acted on.
 */
public enum TaskStatus {
    /** Assigned and available for action. */
    PENDING,
    /** Resolved by approval. */
    APPROVED,
    /** Resolved by rejection. */
    REJECTED,
    /** Resolved by returning the request. */
    RETURNED,
    /** Closed in favor of a replacement attempt. */
    ESCALATED,
    /** Recorded without assignment because the condition did not match. */
    SKIPPED,
    /** Cancellation status supported by the task model; request cancellation occurs before review. */
    CANCELLED
}
