# Database design

## Implemented in Sprint 1

`V1__identity_and_sessions.sql` creates three tables in the `dms` schema. Flyway keeps its history in `dms_migrations` under the migration role. The Compose runtime role can select, insert, and update application tables, and has no access to the Flyway history schema.

| Table | Fields and invariants |
| --- | --- |
| `dms.users` | UUID `id`, unique lowercase `email`, BCrypt `password_hash`, `enabled`, and `created_at`. Registering an existing address leaves the row unchanged. |
| `dms.auth_sessions` | UUID `id`, `user_id` FK, `created_at`, fixed `expires_at`, and paired nullable `revoked_at` / `revoke_reason`. Reasons include `LOGOUT`, `TOKEN_REUSE`, and `REPLACED`. |
| `dms.refresh_tokens` | 32-byte SHA-256 `token_hash` primary key, `session_id` FK, `issued_at`, and nullable `consumed_at`. A partial unique index allows one unconsumed token per session. Consumed hashes retain lineage for replay detection. |

Refresh and logout serialize on the session row at PostgreSQL `READ COMMITTED` isolation. Refresh looks up the token's session, locks it, and reads consumption state in a fresh statement. Token consumption and replacement commit together. On replay, session revocation commits before the API returns `401`. Redis holds authentication rate-limit counters with expiry.

## Implemented in Sprint 2

Flyway V2 creates the organization, invitation, membership, hierarchy and organization event tables. See the [organization ER diagram](organizations.md#er-diagram) for keys, constraints and lifecycle rules.

## Implemented in Sprint 3

Flyway V3 creates `folders` and `documents`. A folder references an organization membership. Access requires that membership to be active. Folders reference parents using a composite organization, owner, and folder key. An active sibling name is unique case-insensitively. A document references a folder using the same composite key. Null folder IDs represent the private root. Database constraints block self-parenting and cross-tenant links. The application serializes moves and rejects longer cycles.

Document rows include the folder, owner, immutable original filename, displayed filename, detected content type, byte count, SHA-256, timestamps, status, provider, and UUID object key. A unique provider/key pair identifies the bytes in private storage. Indexes support owner/folder listing and cleanup. Tombstoned folders and documents keep their foreign-key history.

## Planned version and sharing schema

PostgreSQL owns identity mapping, membership, access grants, version metadata, processing state, and the security audit trail. Use server-generated UUIDs for externally referenced IDs, `timestamptz` for instants, and exact byte counts in `bigint`. Required columns are non-null unless marked optional. Document bytes stay in private storage.

| Entity | Key fields and constraints |
| --- | --- |
| `document_versions` | PK `(organization_id, document_id, id)`, `version_number`, `uploaded_by`, `filename`, `detected_media_type`, `size_bytes`, `sha256`, `state`, `created_at`, optional `staged_key`, `released_key`, and `available_at`. Composite FKs to document and uploader membership. Unique `(organization_id, document_id, version_number)`. Require positive version and byte counts and a 32-byte digest. |
| `document_grants` | PK `(organization_id, document_id, grantee_user_id)`, `permission`, `granted_by`, `updated_at`. Composite FKs to document, grantee membership, and granting membership. Permission is `READ` or `EDIT`. |
| `upload_requests` | PK `(organization_id, actor_id, operation_scope, idempotency_key)`, lease token and expiry, state, `created_at`, `expires_at`, and fingerprint and result references required after acceptance. Actor references membership. Use a composite FK for the committed document and version. The operation scope distinguishes document creation from adding a version to a specific document. |
| `document_jobs` | `id` PK, `(organization_id, document_id, version_id)` FK to version, `kind`, `state`, `attempts`, `run_after`, optional `claim_token` and `lease_until`. Unique `(organization_id, document_id, version_id, kind)` for `SCAN` and `CLEANUP`. |
| `audit_events` | `id` PK, `organization_id` FK, `actor_kind`, optional `actor_id`, `action`, `outcome`, `request_id`, `occurred_at`, optional `document_id` and `version_id`. Historical target identifiers survive permitted future disposition. Validate the event scope at insertion and omit unauthorized target references from the audit feed. |

Existing user and membership rows preserve historical references. Account disabling and membership revocation change status. An inactive membership makes its grants unusable. Reprovisioning a revoked membership must remove its existing grants in the same transaction so reenrollment cannot restore previously granted access. Composite foreign keys block cross-organization relationships. Active state and permissions still need checks at query and command time. [PostgreSQL constraints](https://www.postgresql.org/docs/current/ddl-constraints.html)

## State, concurrency, and indexes

- `PENDING_SCAN` requires a staged key. `AVAILABLE` requires a unique released key and `available_at`. `REJECTED` records a definitive content rejection and `FAILED` records a terminal processing failure. Keep the staged reference until cleanup succeeds. After publication, preserve the released key, digest, byte count, and version number. Keep released bytes immutable.
- Claim an upload idempotency key before staging. Only the current reservation holder may commit the validated fingerprint and version result. A reclaimed reservation uses a new token and a separate staging key.
- Use the lock order of users, organizations, memberships, then documents. Within a category, lock multiple rows by ascending key. Protected mutations recheck account, membership, and grant state under these locks. Allocation of the next version number and the unique constraint run under the document lock. Archive and promotion serialize on the document row. If archive wins, the worker finishes without publishing and schedules cleanup.
- Claim due jobs in ordered batches using PostgreSQL row locks with `SKIP LOCKED`. Persist the lease and claim token in a short transaction, then release locks before external I/O. Finalize only for a live matching lease. Use immutable storage keys and retry-safe writes and deletion. Reconcile both staged and released orphans against current database references and live leases.
- Index membership discovery by `(user_id, status, organization_id)`, document paging by `(organization_id, status, created_at DESC, id DESC)`, grants by `(organization_id, grantee_user_id, document_id)`, and available versions by `(organization_id, document_id, version_number DESC)` with an `AVAILABLE` predicate. Index due jobs by `(state, run_after, id)` and audit paging by `(organization_id, occurred_at DESC, id DESC)`. Keep title search parameterized and bounded, and measure query plans before adding a search-specific index.
- Scope reads to organizations with active memberships, then apply document and version visibility in SQL. The application enforces access policy, with database constraints protecting relationship integrity. Any future proposal for row-level security must define connection pooling and background worker context and test both.
- Archive retains metadata, grants, and private bytes while routine queries exclude the document. Set audit retention, storage retention, and deletion eligibility before enabling production lifecycle jobs. Keep automated purge of archived documents out of the initial release.

## Flyway and recovery

Add domain tables with the sprint that owns each capability. Keep ordered, immutable versioned migrations under `backend/src/main/resources/db/migration/`. Keep Flyway validation on and `clean` disabled. Use a dedicated migration role and restrict the application role to required data operations.

Use additive schema changes and expand, backfill, then contract when deployment overlap or existing data requires it. Apply migrations to an empty PostgreSQL instance and exercise upgrades from representative snapshots. Test constraints, access-aware queries, concurrent updates, and query plans against PostgreSQL. Pair database recovery with binary storage recovery and reconcile version references before reopening downloads.
