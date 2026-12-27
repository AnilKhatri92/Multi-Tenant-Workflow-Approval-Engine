# FlowForge visual architecture

**Java 21 · Spring Boot 3.4.x · Spring Security JWT · PostgreSQL 16 RLS · Redis 7 · Flyway · Docker**

Follow a request from verified identity through tenant-scoped SQL, conditional routing, a version-checked approval, and an append-only audit trail.

## 1 · System overview

### Hero system overview

```mermaid
flowchart LR
    Client["Client / Swagger UI"]
    Edge["API Gateway / Nginx<br/>Optional production ingress"]
    Client -.-> Edge
    Edge -.-> JWT
    Client -->|"Direct in local Compose"| JWT
    subgraph App["Docker · Java 21 · Spring Boot 3.4.x modular monolith"]
        JWT["JWT authentication filter<br/>Spring Security BearerTokenAuthenticationFilter"]
        TenantFilter["TenantFilter"]
        Modules["tenant · auth · workflow · request<br/>audit · notification · common"]
        JWT --> TenantFilter --> Modules
    end
    Modules --> PG[("PostgreSQL 16<br/>RLS · Flyway · durable receipts and locks")]
    Modules --> Redis[("Redis 7<br/>Workflow cache · idempotency replay")]
    Modules --> Obs["Observability<br/>Actuator · Prometheus · JSON logs"]
```

The Docker deployment runs one Spring Boot application, not seven services. Dashed arrows mark optional ingress; Redis accelerates reads and replays, while PostgreSQL owns durable state and locks.

**Deployment notes:** Nginx is optional and not in the checked-in Compose stack. The JWT authentication stage uses Spring Security’s `BearerTokenAuthenticationFilter`; Redis caches results, but PostgreSQL owns transaction locks.

## 2 · Tenant isolation

### Defense-in-depth tenancy

```mermaid
flowchart LR
    subgraph Identity["Identity"]
        JWT["Verified JWT<br/>tenant_id claim"]
    end
    subgraph App["Application scope"]
        TF["TenantFilter"]
        TC["TenantContext<br/>ThreadLocal cleared after request"]
        HF["Hibernate @Filter<br/>tenant_id = :tenantId"]
        TF --> TC --> HF
    end
    subgraph DB["Database scope"]
        Local["SET LOCAL app.current_tenant_id<br/>via set_config with is_local = true"]
        RLS["PostgreSQL RLS<br/>Read and write policies"]
        Local --> RLS
    end
    JWT --> TF
    TC -->|"Bind at transaction start"| Local
    HF -->|"Tenant-filtered ORM queries"| RLS
```

For authenticated requests, the tenant comes from the verified token, not a client-supplied tenant selector. The database still enforces isolation when a query bypasses Hibernate.

## 3 · Data model

### Entity relationships

```mermaid
erDiagram
    tenants ||--o{ users : scopes
    tenants ||--o{ roles : scopes
    tenants ||--o{ workflow_definitions : scopes
    tenants ||--o{ audit_logs : scopes
    users ||--o{ user_roles : membership
    roles ||--o{ user_roles : grants
    users ||..o{ workflow_definitions : creates
    workflow_definitions ||..o{ workflow_steps : orders
    users ||..o{ workflow_steps : approves
    users |o..o{ workflow_steps : escalation
    workflow_definitions ||..o{ workflow_instances : pins
    users ||..o{ workflow_instances : requests
    workflow_instances ||..o{ approval_tasks : tracks
    workflow_steps ||..o{ approval_tasks : instantiates
    users ||..o{ approval_tasks : assigned
    users |o..o{ approval_tasks : delegates
    users |o..o{ audit_logs : acts
    tenants {
        uuid id PK
        varchar slug UK
    }
    users {
        uuid tenant_id PK, FK
        uuid id PK
        varchar email
    }
    roles {
        uuid tenant_id PK, FK
        uuid id PK
        varchar name
    }
    user_roles {
        uuid tenant_id PK, FK
        uuid user_id PK, FK
        uuid role_id PK, FK
    }
    workflow_definitions {
        uuid tenant_id PK, FK
        uuid id PK
        uuid created_by FK
        varchar workflow_key
        integer version_number
        varchar status
    }
    workflow_steps {
        uuid tenant_id PK, FK
        uuid id PK
        uuid workflow_definition_id FK
        uuid approver_id FK
        uuid escalation_approver_id FK
        integer step_order
        jsonb condition_json
    }
    workflow_instances {
        uuid tenant_id PK, FK
        uuid id PK
        uuid workflow_definition_id FK
        uuid requester_id FK
        varchar status
        jsonb payload
        bigint version
    }
    approval_tasks {
        uuid tenant_id PK, FK
        uuid id PK
        uuid workflow_instance_id FK
        uuid workflow_definition_id FK "Part of both workflow FKs"
        uuid workflow_step_id FK
        uuid assignee_id FK
        uuid delegated_by_id FK
        varchar status
        bigint version
    }
    audit_logs {
        uuid tenant_id PK, FK
        uuid id PK
        uuid actor_id FK
        uuid entity_id "Polymorphic reference, not an FK"
        varchar trace_id
        jsonb before_state
        jsonb after_state
    }
```

Follow the composite keys: references to users and workflow records carry the tenant alongside the ID. The task also carries the workflow definition ID in both its instance and step references, preventing a cross-definition pairing.

## 4 · Workflow execution

### Instance lifecycle

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> SUBMITTED: submit
    DRAFT --> CANCELLED: cancel
    SUBMITTED --> CANCELLED: cancel
    SUBMITTED --> IN_REVIEW: start routing
    IN_REVIEW --> APPROVED: no steps remain
    IN_REVIEW --> REJECTED: reject
    IN_REVIEW --> RETURNED: return
    APPROVED --> [*]
    REJECTED --> [*]
    RETURNED --> [*]
    CANCELLED --> [*]
```

These are domain transitions, not a list of public endpoints. RETURNED is terminal for this instance, and cancellation is legal only before review.

### Conditional routing

```mermaid
sequenceDiagram
    actor Employee
    participant Engine as ExecutionService
    participant Rules as WorkflowRouting
    participant DB as PostgreSQL
    actor Director as Finance Director
    Employee->>Engine: Submit expense payload
    Engine->>Rules: Plan ordered steps for pinned workflow version
    Rules->>DB: Load steps and condition_json
    DB-->>Rules: Rule for amount GT 50000
    Rules->>Rules: Evaluate rule against payload
    Rules-->>Engine: Ordered steps with match results
    alt "Expense > 50,000"
        Engine->>DB: Create PENDING task for configured approver
        Director->>Engine: APPROVE assigned task
        Engine->>DB: Resolve task and advance
    else "Expense ≤ 50,000"
        Engine->>DB: Record resolved SKIPPED task and audit event
    end
    Note over Engine,DB: Continue to next eligible step or approve if exhausted
```

Finance Director is the configured approver in this example, not a built-in role. A skipped step leaves a resolved task and an audit event without creating inbox work.

## 5 · Concurrency and idempotency

### Concurrency and idempotency

```mermaid
sequenceDiagram
    actor A as Client A
    actor B as Client B
    participant API as FlowForge API
    participant Cache as Redis 7
    participant DB as PostgreSQL 16
    par Request A
        A->>API: APPROVE task T, version v, key A
    and Request B
        B->>API: APPROVE task T, version v, key B
    end
    API->>Cache: Look up successful receipts for keys A and B
    Cache-->>API: Cache misses
    API->>DB: Separate transactions acquire per-key advisory locks
    DB-->>API: No durable receipts, both read task at version v
    API->>DB: A flushes @Version update, v to v+1
    API->>DB: A commits change, audit and receipt
    DB-->>API: A committed
    API->>Cache: Cache committed receipt for key A
    API-->>A: 200 OK
    API->>DB: B flushes update expecting version v
    DB-->>API: Zero rows updated, roll back B
    Note right of API: OptimisticLockingFailureException or JPA equivalent
    API-->>B: 409 ProblemDetail
    A->>API: Retry same key A and original payload
    API->>Cache: Look up matching receipt
    alt Redis hit
        Cache-->>API: Stored successful response
    else Redis miss or unavailable
        API->>DB: Retrieve durable receipt under per-key lock
        DB-->>API: Stored successful response
    end
    API-->>A: Replay original 200 without mutation
```

Different keys can race on the same task version; a request that arrives after the winner instead fails the version check. A matching retry of the winning key replays the committed response without applying another approval.

## 6 · Audit and observability

### Audit and observability

```mermaid
flowchart TB
    Request["Authenticated request"]
    Request --> MDC["MDC: traceId + tenantId"]
    Request --> Change["Workflow mutation"]
    Change --> Snap["Capture before_state / after_state as jsonb"]
    Snap --> Audit[("Append audit_logs row in the same transaction")]
    Mutation["UPDATE / DELETE / TRUNCATE"] --> Trigger["PostgreSQL triggers reject mutation"]
    Audit --- Trigger
    MDC -->|"trace_id and tenant_id on row"| Audit
    MDC --> Logs["JSON logs"]
    MDC --> Response["X-Trace-Id response header"]
    Runtime["Application runtime"] --> Actuator["Spring Boot Actuator"]
    Actuator -->|"Metrics scrape"| Prometheus["Prometheus"]
```

Use the trace ID to correlate a request’s JSON log events with its committed audit entry; tenant ID scopes the lookup. Audit history and operational metrics answer different questions: what changed versus how the service is behaving.

## 7 · Raster image prompt pack

**Slide cover banner · 16:9.** Create a clean raster title slide with an abstract forge symbol connected to three approval nodes on the right; leave the left third quiet for a headline. Use deep navy `#0B1220`, off-white `#F3F7FF`, and cyan `#22D3EE`. Render exactly two labels, left-aligned in this order: “FlowForge” and “Multi-Tenant Workflow & Approval Engine”. No logos, watermarks, microtext, background grid, or extra text.

*Use as the opening slide or above the README summary; keep the title legible at thumbnail size.*

**Isometric SaaS tenancy and workflow poster · 4:5.** Show two separate isometric platforms, each with a request tile and two approval checkpoints; a dotted path bypasses one checkpoint without crossing to the other platform. Use warm white `#F8FAFC`, ink `#111827`, teal `#0E7490`, and violet `#6D28D9`. Exact labels on flat, high-contrast plaques: “Tenant A”, “Tenant B”, and “Approval routing”. No people, UI chrome, extraneous arrows, microtext, or extra labels.

*Place beside tenancy isolation; the separation and conditional bypass should read without labels.*

**Dark-mode architecture hero · 21:9.** Create a sparse horizontal raster graphic: client tile on the left, one larger application tile in the middle, and two storage tiles stacked on the right. Use near-black `#080D18`, slate `#253247`, cyan `#38BDF8`, mint `#5EEAD4`, and white `#F8FAFC`. Exact labels, one per tile: “Client”, “FlowForge”, “PostgreSQL RLS”, and “Redis”. Use thin connectors, large lettering, and generous spacing. No logos, fake UI, connector text, texture noise, or extra labels.

*Use above the detailed system diagram as an illustration, not as the architecture reference.*

If a renderer cannot reproduce exact lettering, leave the label areas blank and overlay the specified text afterward.

## Caption & placement

PNG paths are suggested export targets, not generated assets.

| Visual | File under `docs/` | Suggested README placement |
| --- | --- | --- |
| Hero system overview | [01-system-overview.mmd](01-system-overview.mmd) | Below the project summary |
| Defense-in-depth tenancy | [02-tenant-isolation.mmd](02-tenant-isolation.mmd) | Architecture → Tenant isolation |
| Entity relationships | [03-data-model.mmd](03-data-model.mmd) | Architecture → Data model |
| Instance lifecycle | [04a-instance-lifecycle.mmd](04a-instance-lifecycle.mmd) | Architecture → Workflow execution, first |
| Conditional routing | [04b-conditional-routing.mmd](04b-conditional-routing.mmd) | Architecture → Workflow execution, second |
| Concurrency and idempotency | [05-concurrency-idempotency.mmd](05-concurrency-idempotency.mmd) | Architecture → Concurrent writes |
| Audit and observability | [06-audit-observability.mmd](06-audit-observability.mmd) | Architecture → Audit and operations |
| Slide cover banner | `assets/hero-banner.png` | Above the project summary |
| Isometric tenancy poster | `assets/tenancy-poster.png` | Beside tenant isolation |
| Dark-mode architecture hero | `assets/architecture-dark.png` | Above the system overview as an alternative banner |
