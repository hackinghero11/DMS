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
    DOCUMENT_VERSIONS ||--|| DOCUMENTS : references_payload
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
