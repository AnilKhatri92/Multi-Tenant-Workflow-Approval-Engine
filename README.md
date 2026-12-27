# FlowForge

FlowForge is a multi-tenant workflow and approval engine with tenant isolation,
versioned workflows, conditional approvals, idempotent writes, and append-only
audit history.

[Visual architecture guide](docs/architecture.md) — tenancy, workflow routing,
concurrent approvals, and auditability at a glance.

## Run locally

Set the following environment variables (or put them in an untracked Compose
`.env` file), then run `docker compose up --build`:

- `FLOWFORGE_POSTGRES_PASSWORD`, `FLOWFORGE_MIGRATION_PASSWORD`, and
  `FLOWFORGE_DB_PASSWORD`: distinct PostgreSQL credentials for bootstrap, Flyway,
  and the API.
- `FLOWFORGE_JWT_SECRET_BASE64`: Base64 encoding of at least 32 cryptographically
  random bytes for the Compose stack's HS256 mode.
- Optional `FLOWFORGE_CORS_ORIGINS`: comma-separated exact HTTP(S) origins.
  Cross-origin access is disabled by default.

The app binds to `http://localhost:8080`. PostgreSQL and Redis ports aren't
published. PostgreSQL role initialization runs only when the data volume is new;
rotate existing role passwords in PostgreSQL when changing their configured values.

For a standalone deployment, configure `FLOWFORGE_DB_URL`, credentials, and the
Redis connection. Provision the runtime and migration roles before starting the
app. To use RS256, set `FLOWFORGE_JWT_ALGORITHM=RS256`,
`FLOWFORGE_JWT_PUBLIC_KEY=file:/path/to/public.pem` (X.509), and
`FLOWFORGE_JWT_PRIVATE_KEY=file:/path/to/private.pem` (PKCS#8). Separate deployments
should configure distinct `FLOWFORGE_JWT_ISSUER` and signing keys. JWT lifetime
defaults to 900 seconds.

## Authentication API

Send JSON with `Content-Type: application/json`, without an Authorization
header, to either endpoint:

| Endpoint | Body fields | Result |
| --- | --- | --- |
| `POST /api/v1/auth/register` | `slug`, `tenantName`, `displayName`, `email`, `password` | 201; creates the tenant, four roles, and first tenant admin in one transaction |
| `POST /api/v1/auth/login` | `tenantId`, `email`, `password` | 200; authenticates an enabled user in the specified tenant |

Both return `accessToken`, `tokenType`, `expiresIn` (seconds), `tenantId`, and
`userId`. Retain the registration response's tenant UUID for login. Send
`Authorization: Bearer <accessToken>` on authenticated routes. Swagger UI is at
`/swagger-ui/index.html`.

Tenant admins can provision users with `POST /api/v1/users` (email, displayName,
password, and a nonempty roles array), list or read them with
`GET /api/v1/users` or `GET /api/v1/users/{id}`, and replace display name, role
assignments, and enabled status with `PUT /api/v1/users/{id}`. The API cannot
disable or remove the last enabled administrator. Role and enabled-status changes
affect new logins; previously issued stateless access tokens retain their claims
until expiry.

## Workflow definition API

Send a `TENANT_ADMIN` bearer token. Each workflow version has its own UUID.

| Method and path | Behavior |
| --- | --- |
| `POST /api/v1/workflows` | Create draft version 1 with a unique tenant-local key; returns 201 |
| `PUT /api/v1/workflows/{id}` | Replace a draft's editable fields and ordered steps |
| `POST /api/v1/workflows/{id}/versions` | Clone the selected version as the next draft; returns 201 |
| `POST /api/v1/workflows/{id}/publish` | Publish a valid draft and archive the previously published version atomically |
| `GET /api/v1/workflows/{id}` | Read one version with its ordered steps |
| `GET /api/v1/workflows?page=0&size=20` | List tenant workflow versions, including drafts and archived versions |

Creation takes `workflowKey` and a nested `draft` object; replacement takes the
`draft` object directly. The example assumes the given UUID already belongs to
an enabled user with the `APPROVER` role in the authenticated tenant. Registration
creates a tenant admin, who can provision approvers through the user API.

```json
{
  "workflowKey": "expense-claim",
  "draft": {
    "name": "Expense claim",
    "steps": [
      {
        "stepOrder": 1,
        "name": "Finance review",
        "approverId": "f5a20534-688e-4fd2-98d5-dac42445ea87",
        "slaHours": 24,
        "condition": {"field": "amount", "operator": "GT", "value": 50000}
      }
    ]
  }
}
```

An omitted or null condition means the step is unconditional. Conditions use
dot-separated field names, numeric comparisons (`GT`, `GTE`, `LT`, `LTE`) or
scalar equality/inequality (`EQ`, `NE`). An optional `escalationApproverId` must
name a different enabled approver and requires `slaHours`. Drafts can have empty
or noncontiguous steps; publication requires at least one step, numbered
consecutively from 1. Published and archived versions cannot be edited, and a
draft older than the active version cannot replace it.

## Request execution

| Role | Method and path | Behavior |
| --- | --- | --- |
| Employee | `POST /api/v1/instances` | Create a draft from a published version; body: `{"workflowDefinitionId":"<uuid>","payload":{"amount":50001}}` |
| Employee | `POST /api/v1/instances/{id}/submit` | Submit an owned draft and route to the first matching step |
| Employee | `POST /api/v1/instances/{id}/cancel` | Cancel an owned draft or submitted instance that has not entered review |
| Employee, tenant admin, auditor | `GET /api/v1/instances`, `GET /api/v1/instances/{id}`, `GET /api/v1/instances/{id}/tasks` | Read own instances as an employee, or any tenant instance as a tenant admin or auditor |
| Approver | `GET /api/v1/tasks/inbox`, `GET /api/v1/tasks/{id}` | List assigned pending tasks or view an assigned task and its request |
| Approver | `POST /api/v1/tasks/{id}/action` | Act on an assigned task; body: `{"action":"APPROVE","version":0}` |
| Tenant admin | `POST /api/v1/tasks/{id}/escalate` | Escalate an overdue first attempt to the step's configured alternate |
| Auditor | `GET /api/v1/audit-logs?after=0&limit=50`, `GET /api/v1/audit-logs/integrity` | Read append-only entries by sequence or check their chain |

Task actions are `APPROVE`, `REJECT`, `RETURN`, and `DELEGATE`. Send the current
task version on every action; delegation also requires `delegateTo`, the UUID of
another enabled approver in the same tenant. Delegation preserves the original due
time. Escalation replaces the original task with a new attempt and starts a fresh
SLA window. `RETURNED` is terminal for the instance.

Send an `Idempotency-Key` on both instance creation and task actions. Generate a
different key for each intended write, and reuse it with the same body when
retrying that write. Within 24 hours, FlowForge replays the successful response
(including its status, exact body, and original Location and trace headers).
Reusing the key for a different body in the same tenant, actor, and route scope
returns `409`. Redis accelerates replay; a PostgreSQL receipt commits atomically
with the write, so a Redis outage or restart cannot repeat a committed operation.
Expired receipts are pruned in bounded batches on subsequent writes by that tenant.

Instances stay pinned to the workflow version selected at creation. Routing
records false conditions as `SKIPPED` and continues until it assigns a task or
finishes the workflow. Missing fields and mismatched types never match, including
`NE`; numeric comparisons use decimal values rather than string coercion.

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
- The database allows one published version per tenant and workflow key. Publishing
  archives the previous active version in the same transaction. The schema pins
  instances to their original version, and the workflow service enforces draft-only
  edits, contiguous steps, and valid conditions at publication.
- One pending task per instance enforces sequential routing. A skipped step gets
  a resolved `SKIPPED` row. Escalation can resolve the current task and insert a
  new attempt; delegation updates the current assignee. The execution service
  will enforce legal transitions and record each change. JSONB conditions and
  payloads are evaluated on rows already selected by tenant and ID, so there is
  no speculative GIN index.
- Audit rows store snapshots and per-tenant sequence and digest fields. The audit
  writer serializes appends per tenant and computes the SHA-256 chain in the same
  transaction as the business change. UPDATE, DELETE and TRUNCATE are blocked by
  triggers. The integrity endpoint reports `firstInvalidSequence: null` for a valid
  chain; independent checkpoints are needed to detect a privileged operator
  replacing the entire chain or deleting its tail. Task assignment and completion
  events write to the transactional outbox; external delivery is not configured.

## Build and database contract

Run `mvn verify` with JDK 21. The [Maven configuration](pom.xml) pins versions
through Spring Boot 3.4.13 dependency management and explicit versions for
dependencies outside that BOM.

The [integration suite](src/test/java/com/flowforge/FlowForgeIntegrationTest.java)
starts PostgreSQL 16 and Redis 7 using Testcontainers when Docker is available.
It checks cross-tenant access, concurrent approvals, exact retry replay (including
after cache eviction), threshold routing, workflow cache eviction, and API and
health response contracts. To use disposable local infrastructure instead, pass
`-Dflowforge.it.jdbc-url=<jdbc-url>` and `-Dflowforge.it.redis-port=<port>`. Prepare
the roles using [the test bootstrap script](src/test/resources/db/test-init.sql)
and supply the bootstrap connection via `flowforge.it.owner` and
`flowforge.it.owner-password` if needed. The other optional system properties are
`flowforge.it.app-password`, `flowforge.it.migration-password`, and
`flowforge.it.redis-database`.

API errors use `application/problem+json` with a trace ID, also returned in the
`X-Trace-Id` header. Console logs are JSON with trace, tenant and user context
when available. Liveness does not depend on external services. Readiness checks
PostgreSQL, Redis, and active row-level security for the application connection.
`/actuator/prometheus` requires a tenant-admin bearer token.

Use separate Flyway and API database roles. The API role must not own the schema
or tables, inherit ownership privileges, or have `SUPERUSER` or `BYPASSRLS`.
Flyway's V3 grants the required DML privileges, including only SELECT and INSERT
on `audit_logs`. Hibernate validates the mapped schema on startup. Its JPA
transaction dialect sets the RLS context on the transactional connection before
tenant data access, using a bound parameter with
`set_config('app.current_tenant_id', ..., true)`, the
transaction-local equivalent of `SET LOCAL`. Never use a session-wide setting
on a pooled connection. A missing or reset setting exposes no rows.

Onboarding can generate the tenant UUID before opening its transaction, set
that UUID as the local context, then insert the tenant, roles, and first admin.
Unauthenticated login can take the tenant UUID as an account selector and must
verify the credentials in that tenant before issuing a JWT. Authenticated routes
must derive context exclusively from the verified token.
