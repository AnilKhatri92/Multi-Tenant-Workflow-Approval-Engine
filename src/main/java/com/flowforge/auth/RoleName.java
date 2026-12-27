package com.flowforge.auth;

/**
 * Tenant roles carried in JWT claims and used by authorization rules.
 */
public enum RoleName {
    /** Manages tenant users and workflow definitions and can escalate eligible tasks. */
    TENANT_ADMIN,
    /** Reads and acts on tasks assigned to the authenticated user. */
    APPROVER,
    /** Creates and manages eligible owned workflow requests. */
    EMPLOYEE,
    /** Reads tenant instances and checks the stored audit chain. */
    AUDITOR
}
