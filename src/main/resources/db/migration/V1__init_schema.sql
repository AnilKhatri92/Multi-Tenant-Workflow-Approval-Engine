CREATE TABLE tenants (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    slug VARCHAR(63) NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    name VARCHAR(160) NOT NULL CHECK (btrim(name) <> ''),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE users (
    tenant_id UUID NOT NULL REFERENCES tenants (id),
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    email VARCHAR(320) NOT NULL CHECK (btrim(email) <> '' AND email = btrim(email)),
    password_hash VARCHAR(255) NOT NULL CHECK (btrim(password_hash) <> ''),
    display_name VARCHAR(160) NOT NULL CHECK (btrim(display_name) <> ''),
    enabled BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id)
);

CREATE UNIQUE INDEX users_tenant_email_uidx ON users (tenant_id, lower(email));

CREATE TABLE roles (
    tenant_id UUID NOT NULL REFERENCES tenants (id),
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    name VARCHAR(32) NOT NULL CHECK (name IN ('TENANT_ADMIN', 'APPROVER', 'EMPLOYEE', 'AUDITOR')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, name)
);

CREATE TABLE user_roles (
    tenant_id UUID NOT NULL,
    user_id UUID NOT NULL,
    role_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, user_id, role_id),
    FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id),
    FOREIGN KEY (tenant_id, role_id) REFERENCES roles (tenant_id, id)
);

CREATE INDEX user_roles_tenant_role_idx ON user_roles (tenant_id, role_id);

CREATE TABLE workflow_definitions (
    tenant_id UUID NOT NULL REFERENCES tenants (id),
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    workflow_key VARCHAR(100) NOT NULL CHECK (workflow_key ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    version_number INTEGER NOT NULL CHECK (version_number > 0),
    name VARCHAR(160) NOT NULL CHECK (btrim(name) <> ''),
    description TEXT,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT'
        CHECK (status IN ('DRAFT', 'PUBLISHED', 'ARCHIVED')),
    created_by UUID NOT NULL,
    published_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, workflow_key, version_number),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users (tenant_id, id),
    CHECK ((status = 'DRAFT') = (published_at IS NULL))
);

CREATE UNIQUE INDEX workflow_definitions_tenant_published_uidx
    ON workflow_definitions (tenant_id, workflow_key) WHERE status = 'PUBLISHED';
CREATE INDEX workflow_definitions_tenant_status_idx
    ON workflow_definitions (tenant_id, status, created_at DESC, id);

CREATE TABLE workflow_steps (
    tenant_id UUID NOT NULL,
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    workflow_definition_id UUID NOT NULL,
    step_order INTEGER NOT NULL CHECK (step_order > 0),
    name VARCHAR(160) NOT NULL CHECK (btrim(name) <> ''),
    approver_id UUID NOT NULL,
    condition_json JSONB CHECK (jsonb_typeof(condition_json) = 'object'),
    sla_hours INTEGER CHECK (sla_hours > 0),
    escalation_approver_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, workflow_definition_id, step_order),
    UNIQUE (tenant_id, workflow_definition_id, id),
    FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES workflow_definitions (tenant_id, id),
    FOREIGN KEY (tenant_id, approver_id) REFERENCES users (tenant_id, id),
    FOREIGN KEY (tenant_id, escalation_approver_id) REFERENCES users (tenant_id, id),
    CHECK (escalation_approver_id IS NULL OR
           (sla_hours IS NOT NULL AND escalation_approver_id <> approver_id))
);

CREATE TABLE workflow_instances (
    tenant_id UUID NOT NULL,
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    workflow_definition_id UUID NOT NULL,
    requester_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT'
        CHECK (status IN ('DRAFT', 'SUBMITTED', 'IN_REVIEW', 'APPROVED', 'REJECTED', 'RETURNED', 'CANCELLED')),
    payload JSONB NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    submitted_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, workflow_definition_id, id),
    FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES workflow_definitions (tenant_id, id),
    FOREIGN KEY (tenant_id, requester_id) REFERENCES users (tenant_id, id),
    CHECK (status = 'CANCELLED' OR (status = 'DRAFT') = (submitted_at IS NULL)),
    CHECK ((status IN ('APPROVED', 'REJECTED', 'RETURNED', 'CANCELLED')) = (completed_at IS NOT NULL)),
    CHECK (completed_at IS NULL OR submitted_at IS NULL OR completed_at >= submitted_at)
);

CREATE INDEX workflow_instances_tenant_status_idx
    ON workflow_instances (tenant_id, status, created_at DESC, id);
CREATE INDEX workflow_instances_tenant_requester_idx
    ON workflow_instances (tenant_id, requester_id, created_at DESC, id);

CREATE TABLE approval_tasks (
    tenant_id UUID NOT NULL,
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    workflow_instance_id UUID NOT NULL,
    workflow_definition_id UUID NOT NULL,
    workflow_step_id UUID NOT NULL,
    attempt_number INTEGER NOT NULL DEFAULT 1 CHECK (attempt_number > 0),
    assignee_id UUID NOT NULL,
    delegated_by_id UUID,
    delegated_at TIMESTAMPTZ,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'RETURNED', 'ESCALATED', 'SKIPPED', 'CANCELLED')),
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    due_at TIMESTAMPTZ,
    resolved_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, workflow_instance_id, workflow_step_id, attempt_number),
    FOREIGN KEY (tenant_id, workflow_definition_id, workflow_instance_id)
        REFERENCES workflow_instances (tenant_id, workflow_definition_id, id),
    FOREIGN KEY (tenant_id, workflow_definition_id, workflow_step_id)
        REFERENCES workflow_steps (tenant_id, workflow_definition_id, id),
    FOREIGN KEY (tenant_id, assignee_id) REFERENCES users (tenant_id, id),
    FOREIGN KEY (tenant_id, delegated_by_id) REFERENCES users (tenant_id, id),
    CHECK ((status = 'PENDING') = (resolved_at IS NULL)),
    CHECK ((delegated_by_id IS NULL) = (delegated_at IS NULL)),
    CHECK (delegated_by_id IS NULL OR delegated_by_id <> assignee_id)
);

CREATE UNIQUE INDEX approval_tasks_tenant_pending_instance_uidx
    ON approval_tasks (tenant_id, workflow_instance_id) WHERE status = 'PENDING';
CREATE INDEX approval_tasks_tenant_pending_inbox_idx
    ON approval_tasks (tenant_id, assignee_id, due_at, created_at, id) WHERE status = 'PENDING';
CREATE INDEX approval_tasks_tenant_pending_due_idx
    ON approval_tasks (tenant_id, due_at, id) WHERE status = 'PENDING' AND due_at IS NOT NULL;

CREATE TABLE audit_logs (
    tenant_id UUID NOT NULL REFERENCES tenants (id),
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    sequence_number BIGINT NOT NULL CHECK (sequence_number > 0),
    actor_id UUID,
    entity_type VARCHAR(80) NOT NULL CHECK (btrim(entity_type) <> ''),
    entity_id UUID NOT NULL,
    action VARCHAR(80) NOT NULL CHECK (btrim(action) <> ''),
    before_state JSONB CHECK (jsonb_typeof(before_state) = 'object'),
    after_state JSONB CHECK (jsonb_typeof(after_state) = 'object'),
    ip_address INET,
    trace_id VARCHAR(128),
    previous_hash BYTEA,
    entry_hash BYTEA NOT NULL CHECK (octet_length(entry_hash) = 32),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, sequence_number),
    FOREIGN KEY (tenant_id, actor_id) REFERENCES users (tenant_id, id),
    CHECK (before_state IS NOT NULL OR after_state IS NOT NULL),
    CHECK ((sequence_number = 1) = (previous_hash IS NULL)),
    CHECK (previous_hash IS NULL OR octet_length(previous_hash) = 32)
);

CREATE INDEX audit_logs_tenant_entity_idx ON audit_logs (tenant_id, entity_type, entity_id, sequence_number DESC);
CREATE INDEX audit_logs_tenant_created_idx ON audit_logs (tenant_id, created_at DESC, id);

CREATE FUNCTION reject_audit_log_mutation() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'audit_logs is append-only' USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER audit_logs_reject_row_mutation
    BEFORE UPDATE OR DELETE ON audit_logs
    FOR EACH ROW EXECUTE FUNCTION reject_audit_log_mutation();

CREATE TRIGGER audit_logs_reject_truncate
    BEFORE TRUNCATE ON audit_logs
    FOR EACH STATEMENT EXECUTE FUNCTION reject_audit_log_mutation();
