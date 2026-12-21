# Requirements

## Initial release scope

Sprint 1 establishes email and password accounts and secure browser sessions. The organization is the tenant boundary. A user can belong to more than one organization, with membership and role evaluated independently for each. The [sprint plan](sprint-plan.md) assigns delivery and acceptance to individual sprints.

| ID | Requirement | Acceptance criteria |
| --- | --- | --- |
| R1 | Register, verify email, recover a password, sign in, restore a browser session, and sign out. | A valid JWT and active database session identify an enabled account. Refresh rotates the browser credential. Replay and logout revoke that session, and a disabled account loses access on subsequent requests. Registration alone grants no future organization access. |
| R2 | Create or join organizations and manage their identity hierarchy. | Users can switch among active memberships. Role checks protect invitations, memberships, departments and teams. Other organizations are hidden. |
| R3 | Manage private folders and files. | Active organization members can manage, upload, filter and download their own files. Only validated available files can be downloaded. The same API operates on local storage and MinIO. |
| R4 | Maintain version history and list or search by title. | Version numbers are unique and increment within a document. Released bytes are immutable. List, title search, and version queries apply active membership, document permissions, and visibility before pagination. |
| R5 | Share folders and documents with named members, teams, departments and the organization. | Apply live, additive rights before navigation, search, counts, version access, downloads and changes. Conceal restricted parents. Bound delegation and invalidate dependent shares with their authority. Organization roles alone confer no access. |
| R6 | Record and inspect security events. | Record authentication, revocations, membership, role, upload, scan, download authorization, grant, classification, modification, archive and denial events. Organization owners can filter and export a limited, currently authorized page. Authentication telemetry remains outside tenant feeds. |
| R7 | Deploy and recover the application safely. | Development runs with private services through Docker Compose. Release verification exercises migration from an earlier schema, restoration of database and bytes, and outage behavior. |
| R8 | Classify documents and search by metadata. | Document owners control tags and levels. Raising classification removes incompatible access and downgrading never recreates a grant. Filename, tag, owner, type, level and UTC date queries operate on visible rows before paging. |

Sprint 6 extends R4–R6. Version restoration appends history, archived files are recoverable only by the original owner before expiry, and permanent deletion queues all payloads. Controlled links expire and can be revoked. Public access requires explicit policy and PUBLIC classification. Activity is limited to currently readable files. OCR, inline previews, legal holds and native clients remain outside this sprint.

Sprint 7 requires a reproducible before-and-after workload, protected operational telemetry, database-backed authorization and concurrent, tenant-scoped storage consolidation. Merging must preserve independent permissions and version history. Deleting one reference must leave every remaining reference readable. See [performance verification](performance.md).

## Cross-cutting acceptance criteria

- Confidentiality. Authentication and resource authorization apply to every API and background path according to its actor. Tests cover cross-organization access, same-organization users without grants, inactive members, revocation, and attempts to infer a hidden resource through lists, filters, downloads, or errors.
- Integrity. Flyway owns the schema. PostgreSQL constrains organization relationships, and document state and security audit records commit together. Repeated or interrupted operations are recoverable without publishing duplicates or unchecked bytes.
- Resource usage. Bound upload bytes, multipart parts, scan time, concurrency, page size, and request rates. Record the initial type allowlist, size limits, and scanner budget before uploads are enabled. Exercise boundary conditions in automated tests.
- Operations. Measure request latency, queue age, scan outcomes, authorization failures, and storage failures without sensitive or high-cardinality labels. Set capacity, retention, recovery point, and recovery time objectives before production release and verify them with representative data.
- Compatibility. Version API contracts and use explicit DTOs. Support existing data through tested migration paths and coordinate breaking contract revisions with the frontend.

See the [security design](security.md) for the access matrix and the [API contract](api-contracts.md) for client behavior.

## Release engineering

Sprint 8 requires a repeatable same-origin deployment, persistent private storage, protected health and operational checks, safe capacity enforcement, isolated functional and recovery exercises and measured local workloads. A change of default provider preserves access through the original configured adapters. No deployment, publication or dedicated security assessment is implied by local acceptance. See [release gates](release.md) and [evidence](PROGRESS.md#sprint-8-release-engineering).
