package com.flowforge.workflow;

/**
 * Publication state of a definition version. Drafts are editable, published versions can start
 * new instances, and archived versions remain available to pinned instances.
 */
public enum WorkflowStatus {
    /** Editable version not available to new instances. */
    DRAFT,
    /** Active version available to new instances. */
    PUBLISHED,
    /** Formerly published version still used by pinned instances. */
    ARCHIVED
}
