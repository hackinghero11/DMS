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

## Sprint 4 schema

V4 adds a nullable verification timestamp and a legacy login flag to users. Only preexisting accounts receive the legacy flag. An account link is keyed by user and purpose, with a unique token hash, expiry, last request and next delivery time. A partial index feeds the retry worker. The runtime role can close rows by clearing their token and schedule. Password resets use the new session revocation reason `PASSWORD_RESET`.

V5 backfills version one for each available Sprint 3 document using its existing storage row and key. Each additional version gets a private payload row in `documents` with status `VERSION`. The document's displayed filename can change independently of any version's original filename. A composite foreign key binds each version to its parent document, storage record and submitter membership in the same organization. Version number is unique within the parent. An accepted request key is unique per organization, document and submitting member.

```mermaid
erDiagram
    USERS ||--o{ ACCOUNT_LINKS : receives
    USERS ||--o{ ORGANIZATION_MEMBERSHIPS : holds
    DOCUMENTS ||--|{ DOCUMENT_VERSIONS : contains
    DOCUMENTS ||--o{ DOCUMENT_VERSIONS : supplies_immutable_payload
    DOCUMENTS ||--o{ SHARE_LINKS : controls
    ORGANIZATION_MEMBERSHIPS ||--o{ SHARE_LINKS : issues
    ORGANIZATIONS ||--o{ RESOURCE_GRANTS : scopes
    FOLDERS o|--o{ RESOURCE_GRANTS : protects
    DOCUMENTS o|--o{ RESOURCE_GRANTS : protects
    ORGANIZATION_MEMBERSHIPS ||--o{ RESOURCE_GRANTS : issues
    ORGANIZATION_MEMBERSHIPS o|--o{ RESOURCE_GRANTS : receives
    TEAMS o|--o{ RESOURCE_GRANTS : receives
    DEPARTMENTS o|--o{ RESOURCE_GRANTS : receives
    ORGANIZATION_MEMBERSHIPS ||--o{ DOCUMENT_VERSIONS : submits
```

V6 introduces `resource_grants`. A row targets exactly one folder or document and one USER, TEAM, DEPARTMENT or ORGANIZATION. Generated typed subject columns and composite tenant foreign keys enforce alignment with the target, issuer and directory. Organization subjects must equal the tenant. A unique index treats nulls as equal, so concurrent writes share a single row per resource and subject. Partial indexes cover live subjects and delegates. A zero mask is a revoked row. Other masks include READ (1), optionally WRITE (2), DELETE (4), SHARE (8) and MANAGE_PERMISSIONS (16). Version-only EDIT (32) is accepted with READ on documents for compatibility.

V6 backfills active direct member grants as owner-issued READ or READ + EDIT. It retires the V5 view and retains the renamed `legacy_document_grants` table as historical data only. Stop old application instances before upgrading. V5 clients can continue to use the HTTP aliases on the upgraded server. Take a paired backup before migration. Do not run a V5 server against V6.

`dms.resource_access(tenant,actor)` resolves eligible subjects, groups matches with bitwise OR and traverses active same-owner folders to depth 32. Only the low three bits propagate. It emits a single visible row per resource with a masked parent and a separate owner-issued personal mask for delegation. `dms.visible_documents(tenant,actor)` joins the latest version. Neither function is a definer-rights entry point. The backend supplies the authenticated actor. Membership deactivation clears named recipient and outgoing delegated grants in the same transaction. Group and organization grants remain dynamic.

The organization lock serializes grant updates, publication and archival with membership changes. Storage writes hold only their reservation lock. Publication rechecks permissions after I/O, allocates the next version number and records the event. Concurrent identical requests return one accepted version. Unused reservations enter the existing cleanup queue. Archived roots are excluded from the visibility functions, which also hides their entire history.

## Flyway and recovery

Add domain tables with the sprint that owns each capability. Keep ordered, immutable versioned migrations under `backend/src/main/resources/db/migration/`. Keep Flyway validation on and `clean` disabled. Use a dedicated migration role and restrict the application role to required data operations.

Use additive schema changes and expand, backfill, then contract when deployment overlap or existing data requires it. Apply migrations to an empty PostgreSQL instance and exercise upgrades from representative snapshots. Test constraints, access-aware queries, concurrent updates, and query plans against PostgreSQL. Pair database recovery with binary storage recovery and reconcile version references before reopening downloads.

## V7 governance

Back up the database and private objects together, stop old backend instances and run the updated application with the Flyway role. V7 uses `CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public`. Where extensions are operator-managed, preinstall it in the application database in `public` and allow the migration role to use it. Keep extension creation privileges away from the runtime user. Plan a maintenance window for index builds and table changes.

- `documents.classification` has a four-value check and defaults to INTERNAL. `tags` is a bounded text array, initially empty. Both fields belong to the document across versions. A table check prevents nested high-classification documents. A grant trigger checks new positive rights against the locked document. The owner service handles revoking existing incompatible grants during classification.
- Partial indexes on available documents cover tenant and classification, owner with creation date, modified date and type. GIN indexes cover lowercase filename trigrams and tag containment. The visibility function still controls result membership. Check plans with representative tenant volumes before relying on index usage.
- `organization_events` retains the original UUID, action, subject and time. Tenant and actor may be absent for identity or unattributed events. New events have a server request UUID. Legacy rows retain null request IDs and default SUCCESS. Generated resource type distinguishes documents, folders, organization and global security events. Register new resource action categories in this mapping before adding writers. Tenant/action and tenant/actor timeline indexes support filters. Statement triggers reject mutation and truncation.

## V8 lifecycle

The V8 migration backfills `document_versions.version_id` from the original object UUID and preserves all historical IDs and storage paths. New uploads still have distinct objects. A restore allocates a new version ID and sequential number, keeping the selected immutable `object_id`. A same-organization, same-document composite foreign key binds `restored_from` to that exact payload. The existing primary key prevents duplicate version numbers. The organization write lock serializes number allocation. Publication still checks the upload idempotency key and current rights. Restore references previously published bytes without copying or rescanning them.

`documents.archived_at` and `purge_at` support indexed owner queries and due work. New deletions capture the configured deadline. Legacy archives have no automatic purge. A conditional update resolves concurrent recoveries and purges. Workers lock due rows using SKIP LOCKED. Purge clears filenames, tags, folder associations and link password hashes and queues all payloads, including those submitted by other users. Delivery failures keep retryable cleanup state. Tombstones retain technical references, size, checksum, classification, version relationships, timestamps and audit evidence. This is application deletion with physical provider cleanup, without claims about forensic erasure or backup expiry.

`resource_grants` gains expires_at and allow_download. The revised SQL function aggregates download access across all valid sources, propagates it with folder data permissions and uses internal mask bit 64 on the output only for metadata-only access. Existing bit values and API permission names are preserved. `organizations.external_sharing` defaults false. `share_links` stores unique digests, timestamps, policy flags and optional password hashes with composite references to the document and issuer. Triggers prevent stale links from surviving revision, classification, name, state or membership changes. Stop older application instances before applying V8. Validate a populated upgrade using `backend/src/test/verify-governance-upgrade.ps1` only against a disposable Compose database.

## V9 version history protection

The runtime role received UPDATE on new tables through the bootstrap default privileges. V9 revokes UPDATE on `dms.document_versions` from public and non-owner grantees and adds a statement trigger rejecting UPDATE, DELETE and TRUNCATE. Restores still insert new rows. Purging changes the referenced object rows in `dms.documents` and schedules storage cleanup. V9 leaves version identifiers and historical associations unchanged.

Apply through Flyway with the migration role. Check custom role provisioning for conflicting grants. The guard does not prevent a privileged operator from changing the schema or storage, or a compromised writer from inserting false rows. Preserve paired backups. The rollback-only upgrade fixture also tests the trigger as the migration role.

## V10 and V11 physical content and authorized reads

```mermaid
erDiagram
    ORGANIZATIONS ||--o{ DOCUMENTS : scopes
    ORGANIZATIONS ||--o{ STORED_CONTENT : isolates
    DOCUMENTS ||--|{ DOCUMENT_VERSIONS : publishes
    DOCUMENT_VERSIONS }o--|| DOCUMENTS : references_payload_row
    DOCUMENTS }o--o| STORED_CONTENT : content_key
    STORED_CONTENT {
        uuid organization_id PK
        string provider PK
        uuid object_key PK
        string sha256
        bigint size_bytes
        bigint refs
        string state
        timestamp due_at
    }
```

V10 preserves the unique documents.storage_key reservation and backfills one PENDING reference per AVAILABLE, ARCHIVED or VERSION row. Unpublished and pre-upgrade DELETING reservations keep direct cleanup. The composite foreign key requires the tenant, provider, content key, SHA-256 and byte length to agree. One physical provider key belongs to only one tenant. The partial unique content_canonical index arbitrates competing promotions per organization, provider, digest and length. The content_work and expired_link_work indexes order due jobs. document_content_refs supports reverse lookups and the final anti-join before deletion. V10 also introduces organizations.catalog_revision and an audit insert trigger to invalidate display entries in the mutation transaction.

V11 preserves resource_access for mixed projections. scoped_access skips recursion on document-only paths without a live matching folder grant. Folder ownership is constrained to the same owner as its contents. Direct recipients see a hidden parent as null, owners retain the actual folder, and a live folder grant invokes the full inheritance walk. visible_documents, historical downloads and link downloads resolve content_key. Neither key is serialized to the client. Stop older binaries before upgrade and allow time and WAL space for the payload backfill and index builds. A rollback requires a consistent pre-upgrade database and object backup.

## V12 payload identity

V12 adds two BEFORE UPDATE triggers. The shared physical tuple (organization, provider, object key, checksum and size) and each payload's original reservation identity, checksum, size and type cannot change. Earlier composite foreign keys use ON UPDATE CASCADE. Rejecting identity changes before that action prevents one update from altering multiple historical payloads. Renames, lifecycle transitions, reference accounting and redirection of content_key to a matching object still work. A provider switch changes the destination of future writes. An administrator cannot migrate data by editing a provider field. The triggers do not detect preexisting corruption, replace storage integrity checks or constrain privileged operators who disable them.

## V13 organization storage budgets

```mermaid
erDiagram
  ORGANIZATIONS ||--o{ DOCUMENTS : scopes
  ORGANIZATIONS ||--o{ STORED_CONTENT : isolates
  DOCUMENTS ||--o{ DOCUMENT_VERSIONS : root
  DOCUMENTS ||--o{ DOCUMENT_VERSIONS : payload
  STORED_CONTENT o|--o{ DOCUMENTS : backs
  ORGANIZATIONS {
    uuid id PK
    bigint storage_quota_bytes "nullable override"
  }
  DOCUMENTS {
    uuid organization_id FK
    uuid id
    bigint size_bytes
    text status
    uuid content_key
  }
  DOCUMENT_VERSIONS {
    uuid document_id
    uuid object_id
    uuid version_id
  }
  STORED_CONTENT {
    uuid organization_id
    uuid object_key
    bigint refs
    text state
  }
```

The diagram shows logical relationships and selected columns. The partial storage_budget index covers size by tenant for non-DELETED rows. The version_payload_lookup index supports counting each owned payload once via EXISTS, even after repeated restores. V13 preserves existing rows and earlier migration checksums. The organization row lock serializes reservations across service instances. See [charging rules](storage.md#storage-budgets).
