# Architecture

## Runtime and trust boundaries

The modular monolith runs on Java 21 and Spring Boot. A same-origin React TypeScript application consumes its versioned API. PostgreSQL owns identity, hierarchy, document metadata, and cleanup state. Redis enforces authentication and per-account file transfer limits. Docker Compose supports PostgreSQL, Redis, a backend with a named filesystem volume, and a development MinIO endpoint.

```mermaid
flowchart LR
    Browser[Browser] -->|HTTPS| Edge[Same-origin ingress and React assets]
    Edge -->|API routes| App[Spring Boot modular monolith]
    Edge -->|Share token in POST body| Capability[Link policy and validity checks]
    Capability --> App
    App -->|Identity, metadata and cleanup state| DB[(PostgreSQL)]
    App -->|Verification and recovery messages| Mail[SMTP relay or local Mailpit]
    App -->|Limits and policy display| Redis[(Redis)]
    App -->|Staged bytes when configured| Scanner[Private ClamAV]
    App -->|Audit and scoped search| DB
    App -->|Files with provider LOCAL| Local[(Private mounted filesystem)]
    App -->|Files with provider S3| Cloud[(Private S3-compatible bucket)]
```

| Module | Responsibility and public interaction |
| --- | --- |
| Identity | Owns email/password accounts, session creation and revocation, token issuance and validation, and the active authenticated principal. Implemented in Sprint 1. |
| Organizations | Owns organizations and the identity hierarchy. Supplies scoped role and active membership checks. Implemented in Sprint 2. |
| Documents | Owns folders, file metadata, classification, tags, grant-scoped catalog queries, immutable versions, sharing, downloads and archival. |
| Storage | A common streaming interface routes each object's operations to the provider recorded in PostgreSQL. |
| Audit | Identity, organization and document transactions append correlated events. The audit module records failed requests and projects current, authorized events for owner queries and bounded JSON exports. |

## MVP authorization path

```mermaid
flowchart TD
    Client[Explorer and Shared with me] --> Session[Spring Security session]
    Session --> Service[Documents use case]
    Service --> Lock[Organizations membership and tenant lock]
    Lock --> Policy[PostgreSQL resource_access]
    ACL[Owner and direct ACLs] --> Policy
    Groups[Live membership and assignment state] --> Policy
    Policy --> Tree[Visible folders and projected ancestry]
    Policy --> Docs[Visible documents and scoped versions]
    Tree --> Page[Filter, sort and page visible rows]
    Docs --> Page
    Docs --> Stream[Private object stream with repeated checks]
    Policy --> Mutation[Authorized change and audit event in one transaction]
```

The directory defines who belongs to a principal. The document module determines what that principal can do. Neither the JWT nor Redis carries document entitlements. Reads take a shared organization lock, mutations take an exclusive row lock, and both recheck membership after acquiring it. The ACL function binds the tenant and actor, evaluates current grants and projects only visible edges. Restricted ancestors have no placeholder, name, identifier or depth in the API. See the [security matrix](security.md#resource-authorization) and [schema](database.md#sprint-4-schema).

## Sprint 4.5 browser workspace

The React shell provides navigation, theme, search and transient notifications. Workspace state is keyed by the signed-in user and organization. Explorer state also resets on folder, scope or search changes. A manual workspace refresh remounts the content and re-queries the active organization. The browser requests only API-scoped pages. No persistent document cache, object URL service or server contract was added.

The only saved preferences are theme, sidebar state and file layout. Access credentials remain in memory. The existing refresh cookie and CSRF exchange still use serialized operations. Session changes invalidate pending response handling and a same-origin BroadcastChannel carries a change signal without identity or credentials. See the [frontend walkthrough](frontend.md).

## Layers and transactions

- Organize packages by module first. Within a module, use an API adapter that maps HTTP DTOs, an application layer that coordinates use cases and transactions, a domain layer that holds policies and invariants, and infrastructure adapters for persistence and external services. Use Bean Validation for boundary constraints and enforce business invariants at the use case or domain boundary.
- Keep dependencies pointing toward application and domain code. Publish small application interfaces for synchronous module calls and durable events or job records for deferred work. Keep persistence models and repositories internal to their owning module. Avoid dependency cycles and test module imports once the code exists.
- Authorize and commit metadata mutations with their audit events. Storage writes lock the corresponding document row. Cleanup and consolidation also lock the affected physical references. Scoped metadata changes use the organization lock, which is released during storage I/O.

## Document lifecycle

1. Check active organization membership and folder write access. Stage a bounded upload on disk, validate the name and file type, and compute SHA-256. If configured, stream those quarantined bytes to a trusted private clamd and require a clean verdict. Reserve a row with the default provider and generated object key, then stream the staged bytes to that private provider.
2. Recheck membership and the folder before publishing the row as `AVAILABLE`. Version one references this payload. Additional versions recheck document edit access before publication. Listings, search, metadata and downloads resolve the current actor through the scoped SQL functions. Download through the application with attachment headers and recheck scoped authorization every MiB.
3. Archive by committing an immediately hidden `ARCHIVED` row and its event. All published versions retain their bytes until manual purge or retention expiry. The same worker cleans expired reservations and partial or abandoned writes using the recorded provider and key.

```mermaid
stateDiagram-v2
    [*] --> UPLOADING: reserve validated staging
    UPLOADING --> AVAILABLE: write and reauthorize
    UPLOADING --> DELETING: failed write or publication
    UPLOADING --> DELETED: expired reservation cleaned
    UPLOADING --> VERSION: additional version published
    AVAILABLE --> ARCHIVED: DELETE authority
    ARCHIVED --> AVAILABLE: owner recovers privately
    ARCHIVED --> DELETING: confirmed purge or retention deadline
    VERSION --> DELETING: associated document purged
    DELETING --> DELETING: retry provider failure
    DELETING --> DELETED: payload reference released
```

Version restore appends an immutable version row referencing the selected payload with a fresh ID and number. Publication and restoration serialize with grants, status changes and directory writes on the organization row. The activity query joins current visibility before pagination. Trash has an independent owner-only projection. Purge atomically queues the root object and every distinct version payload for the existing retry worker. Restore checks write access and snapshots the current document, source revision and private object reference. The storage adapter streams the object for size and SHA-256 verification outside the transaction. A second transaction under the organization write lock reauthorizes the actor and compares the snapshots before publishing and auditing. This costs one provider read per restore and uses the upload rate budget. No new object is written.

Folders belong to the same organization and owner as their contents. Organization locking serializes hierarchy changes. Moves reject cycles and nesting beyond 32 folders. Delete checks include active child folders and both available and uploading documents. See the [storage guide](storage.md) for deployments and limits.

## Runtime dependencies

Sprint 1 targets Java 21 and pins Spring Boot 4.1.3, Maven Wrapper 3.9.11, Node 24.20.0, PostgreSQL 18.7 and Redis 8.10.1. `frontend/package-lock.json` pins the npm dependency graph. The backend compiles with `--release 21`. [Spring Boot 4.1 system requirements](https://docs.spring.io/spring-boot/4.1/system-requirements.html)

Flyway includes its PostgreSQL module. The S3 adapter uses AWS SDK for Java 2.59.11. MinIO exercises the S3-compatible path in development. [Flyway PostgreSQL reference](https://documentation.red-gate.com/flyway/reference/database-driver-reference/postgresql-database)

Run containers with non-root users and private service networks. Keep durable volumes or managed persistence separate from application containers. Configure request limits and timeouts at the ingress and application, and keep management endpoints on an internal network. Use distinct service credentials and health probes with minimal response bodies.

## Sprint 7 read and maintenance paths

```mermaid
flowchart LR
    Client --> API[Authenticated API]
    API --> Membership[Lock tenant and recheck membership]
    Membership --> ACL[PostgreSQL scoped_access]
    ACL --> Page[Authorized rows and current version]
    Page --> Object[Private content by provider and key]
    API --> Display[Member and revision checks around display cache]
    Display --> Redis[Redis by tenant actor revision]
    Display --> DB[(PostgreSQL)]
    API --> Publish[Validate, reserve, store, reauthorize]
    Publish --> DB
    DB --> Jobs[Claim due work with SKIP LOCKED]
    Jobs --> Object
    Jobs --> DB
    Operator -->|Separate credential| Actuator
```

The organization service checks active membership in the tenant lock statement and checks the role again under that lock in a fresh READ COMMITTED statement. This closes the race with concurrent removal. Shared reads coexist. Writes to grants, membership, versions and lifecycle still serialize on the organization. Upload staging and storage operations can overlap across independent reservations. Version numbers and logical object identity stay database constrained. The document module resolves download permission and the current payload together. The HTTP stream retains its periodic authorization checks.

The sharing-policy display endpoint checks current membership and the catalog revision in PostgreSQL before and after accessing its one-bit Redis entry. This path holds no tenant lock during Redis calls. If the revision changed it reads the current policy with a new membership check. All session, content, hierarchy and grant decisions go to PostgreSQL. A transactional revision fences older display entries across instances. See [cache and metric boundaries](security.md#sprint-7-operational-boundaries).

PostgreSQL doubles as a durable work queue. A storage adapter failure leaves retryable state. Verification reserves a pending duplicate for five minutes in a short transaction. It streams the canonical file without a JDBC connection, then locks and rechecks both references before committing a redirect. V12 protects the stored object identity and integrity fields used by that comparison. The same instance can serve requests and process jobs, or deployments can disable maintenance on selected nodes. All workers must see the same private storage including the same mounted filesystem and bucket for a given provider. Cross-host JVMs with separate local disks are unsafe. See [storage operations](storage.md#physical-content-maintenance) and [measurements](performance.md).

## Sprint 8 single-host release

```mermaid
flowchart LR
  U[Browser] -->|HTTPS| G[Caddy]
  G --> W[Nginx and React]
  W -->|/api/| B[Java 21 modular monolith]
  B --> P[(PostgreSQL and durable jobs)]
  B --> R[(Redis)]
  B --> D[(Private volume)]
  B --> S[Optional private S3]
  B --> M[SMTP relay]
  B --> C[Optional private clamd]
  O[Offline backup operator] --> P
  O --> D
  O --> S
```

Only Caddy has public ports. The web test port binds loopback. PostgreSQL and Redis share a separate internal network with the backend. The backend retains egress for SMTP and storage. Actuator uses an independent operator credential and stays behind the gateway boundary. A private job queue in PostgreSQL survives API restarts. Redis is ephemeral. A host failure affects all colocated services. Use [paired backups](backup.md) and a separate recovery host.
