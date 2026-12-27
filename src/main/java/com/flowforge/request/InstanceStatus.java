package com.flowforge.request;

/**
 * Lifecycle state of a workflow instance, from draft creation to a terminal outcome.
 */
public enum InstanceStatus {
    /** Created but not submitted. */
    DRAFT,
    /** Submission recorded before review begins. */
    SUBMITTED,
    /** Sequential routing and approval are in progress. */
    IN_REVIEW,
    /** No further approval steps remain. */
    APPROVED,
    /** Review ended on rejection. */
    REJECTED,
    /** Review ended on a return action; there is no resubmission transition. */
    RETURNED,
    /** Cancelled before entering review. */
    CANCELLED
}
