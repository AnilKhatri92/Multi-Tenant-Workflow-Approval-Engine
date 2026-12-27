CREATE TABLE idempotency_receipts (
    tenant_id UUID NOT NULL REFERENCES tenants (id),
    operation_key VARCHAR(64) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    status SMALLINT NOT NULL CHECK (status BETWEEN 200 AND 299),
    location TEXT,
    trace_id VARCHAR(128) NOT NULL,
    response_body BYTEA NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (tenant_id, operation_key)
);

CREATE INDEX idempotency_receipts_tenant_expiration_idx ON idempotency_receipts (tenant_id, expires_at);
ALTER TABLE idempotency_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE idempotency_receipts FORCE ROW LEVEL SECURITY;
CREATE POLICY idempotency_receipts_tenant_isolation ON idempotency_receipts
    FOR ALL
    USING (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid);

GRANT SELECT, INSERT, DELETE ON idempotency_receipts TO "${appRole}";
-- PostgreSQL requires UPDATE privilege on at least one column for FOR UPDATE SKIP LOCKED.
GRANT UPDATE (expires_at) ON idempotency_receipts TO "${appRole}";
