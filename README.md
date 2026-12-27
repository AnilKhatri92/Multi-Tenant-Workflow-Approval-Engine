# FlowForge

FlowForge is a multi-tenant workflow and approval engine. This repository contains
**Phase 1: design and database schema**. The application entry point is buildable;
runtime configuration, tenant context, authentication and container setup belong
to Phase 2. There are no HTTP endpoints in Phase 1.

## Package structure

```text
com.flowforge
├── FlowForgeApplication.java
├── tenant/        Tenant provisioning, context, JWT tenant filter, RLS integration
├── auth/          Users, roles, authentication, JWT, authorization
├── workflow/      Versioned definitions, ordered steps, publication, condition rules
├── request/       Instances, task routing, transitions, delegation and escalation
├── audit/         Append-only events, JSONB snapshots and chain verification
├── notification/ Outbox and assignment/completion handlers
└── common/       Persistence conventions, errors, pagination, MDC and idempotency
```

Features own their repositories. Cross-feature calls go through public services or
Spring application events; a database foreign key does not grant access to another
feature's repository.

## Data model

```mermaid
erDiagram
    tenants ||--o{ users : contains
    tenants ||--o{ roles : defines
    users ||--o{ user_roles : receives
    roles ||--o{ user_roles : grants
    tenants ||--o{ workflow_definitions : owns
    users ||--o{ workflow_definitions : authors
    workflow_definitions ||--o{ workflow_steps : orders
    users ||--o{ workflow_steps : approves
    workflow_definitions ||--o{ workflow_instances : pins_version
    users ||--o{ workflow_instances : requests
    workflow_instances ||--o{ approval_tasks : contains
    workflow_steps ||--o{ approval_tasks : generates
    users ||--o{ approval_tasks : assigned_to
    tenants ||--o{ audit_logs : records
    users |o--o{ audit_logs : acts
```

- [V1](src/main/resources/db/migration/V1__init_schema.sql) creates the schema,
  constraints, tenant-first indexes, and audit mutation triggers. [V2](src/main/resources/db/migration/V2__rls_policies.sql)
  enables and forces RLS on all nine tables. The tenant registry is keyed by its
  own UUID; tenant-owned rows use composite keys and foreign keys with the tenant
  UUID first. A task's step and instance must reference the same definition version.
- The database allows one published version per tenant and workflow key. Publish
  will archive the previous active version in the same transaction. Existing
  instances stay pinned to their original version. The workflow service will
  enforce draft-only edits, contiguous steps, and rule validation.
- One pending task per instance enforces sequential routing. A skipped step gets
  a resolved `SKIPPED` row. Escalation can resolve the current task and insert a
  new attempt; delegation updates the current assignee. The execution service
  will enforce legal transitions and record each change. JSONB conditions and
  payloads are evaluated on rows already selected by tenant and ID, so there is
  no speculative GIN index.
- Audit rows store snapshots and per-tenant sequence and digest fields. The audit
  writer will serialize appends per tenant and compute the chain in the same
  transaction as the business change. UPDATE, DELETE and TRUNCATE are blocked by
  triggers; independent digest checkpoints are needed to detect truncation by a
  privileged operator who can disable those triggers.

## Build and database contract

Run `mvn verify` with JDK 21. The [Maven configuration](pom.xml) pins versions
through Spring Boot 3.4.13 dependency management and explicit versions for
dependencies outside that BOM.

Use separate Flyway and API database roles. The API role must not own the schema
or tables, inherit ownership privileges, or have `SUPERUSER` or `BYPASSRLS`.
Give it only required DML privileges, including only SELECT and INSERT on
`audit_logs`. Phase 2 will configure Hibernate schema validation and set the RLS
context on the exact transactional connection, before any tenant data access.
Use a bound parameter with `set_config('app.current_tenant_id', ..., true)`, the
transaction-local equivalent of `SET LOCAL`. Never use a session-wide setting
on a pooled connection. A missing or reset setting exposes no rows.

Onboarding can generate the tenant UUID before opening its transaction, set
that UUID as the local context, then insert the tenant, roles, and first admin.
Unauthenticated login can take the tenant UUID as an account selector and must
verify the credentials in that tenant before issuing a JWT. Authenticated routes
must derive context exclusively from the verified token.
