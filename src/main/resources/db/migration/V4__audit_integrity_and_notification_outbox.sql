CREATE FUNCTION flowforge_audit_digest(
    tenant UUID, event_id UUID, ordinal BIGINT, actor UUID, kind TEXT, subject UUID,
    event_action TEXT, prior_state JSONB, next_state JSONB, remote_ip INET,
    trace TEXT, previous BYTEA, occurred_at TIMESTAMPTZ
) RETURNS BYTEA LANGUAGE SQL STABLE SET search_path = pg_catalog AS $$
    SELECT sha256(convert_to(jsonb_build_array(
        'flowforge-audit-v1', tenant, event_id, ordinal, actor, kind, subject, event_action,
        prior_state, next_state, remote_ip::text, trace, encode(previous, 'hex'),
        extract(epoch FROM occurred_at)
    )::text, 'UTF8'));
$$;

CREATE TABLE notification_outbox (
    tenant_id UUID NOT NULL,
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    task_id UUID NOT NULL,
    event_type VARCHAR(24) NOT NULL CHECK (event_type IN ('TASK_ASSIGNED', 'TASK_COMPLETED')),
    payload JSONB NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    FOREIGN KEY (tenant_id, task_id) REFERENCES approval_tasks (tenant_id, id)
);

CREATE INDEX notification_outbox_tenant_created_idx ON notification_outbox (tenant_id, created_at, id);

ALTER TABLE notification_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_outbox FORCE ROW LEVEL SECURITY;
CREATE POLICY notification_outbox_tenant_isolation ON notification_outbox
    FOR ALL
    USING (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid);

GRANT INSERT ON notification_outbox TO "${appRole}";
