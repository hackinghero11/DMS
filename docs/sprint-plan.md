# Sprint plan

Each sprint requires an explicit request to implement it. The order below reflects dependencies. The [progress log](PROGRESS.md) records what has actually run and shipped.

| Sprint | Implementation scope | Exit criteria |
| --- | --- | --- |
| 0. Engineering baseline | Inspect the repository and record requirements, architecture, database and security designs, HTTP contracts, sequencing, and progress. | Design documents agree on scope and access rules. Attempt available build and test entry points and record missing prerequisites. |
| 1. Foundation and authentication | Establish Java 21, Spring Boot, Maven, React TypeScript, Compose, Redis, PostgreSQL, Flyway, and CI. Deliver registration, login, BCrypt, JWT access tokens, rotated refresh cookies, session revocation, and a protected dashboard. Covers R1. | Backend verification, a clean migration, frontend build, and browser authentication pass. Tests exercise incorrect credentials, unauthorized routes, expiry, rotation, replay, concurrent refresh, logout, and CSRF. |
| 2. Organizations and identity hierarchy | Deliver organization creation and switching, expiring invitations, scoped roles, membership administration, departments, teams, and assignments. Covers R2 and prepares R6. | Cross-organization access, privilege escalation, and final-owner removal are denied. Organization administration records durable events. |
| 3. Private folders and documents | Deliver the owner-private file explorer, nested folder operations, document search, streamed transfers, provider selection, and failure cleanup. Covers R3. | The same document API passes against mounted local storage and MinIO. Cross-organization and same-organization nonowner requests are denied. |
| 4. MVP authorization and sharing | Preserve history, archival, SMTP verification, password reset and the redesigned interface. Extend grants to folders and documents, directory groups and the whole organization. Deliver Shared with me, constrained delegation, security review and MVP guides. Covers R4, R5 and the R1 extension. | The authorization matrix passes on both providers. Inheritance follows moves. Revocation, active memberships, search, paging, versions and direct requests preserve confidentiality. |
| 4.5. Frontend product experience | Redesign authentication, navigation, directory, sharing and file management while preserving Sprint 4 server behavior. | Build the client, exercise existing workflows and new interactions, review desktop and mobile screenshots and record limitations. |
| 5. Governance, search and security | Deliver R8 and extend R4–R6 with correlated security events, owner-scoped audit and export, classification rules, tags, indexed filters, transfer limits, optional quarantine scanning and a security assessment. | Check scoped reads, denials, revocation, migration compatibility and pre-publication rejection. Record release dependencies separately in the assessment. |
| 6. Document lifecycle and controlled sharing | Extend R4–R6 with immutable restore, owner trash and retention, timed grants, controlled link access and authorized activity. | Test preserved history, scoping, expiry, restricted downloads, revocation, password and policy checks, cleanup on both providers and browser recovery. |
| 7. Performance and operations | Measure authorized reads, bound page work, consolidate same-tenant payloads, run durable jobs and protect telemetry. | Compare equivalent workloads, verify provider integrity, cache isolation, revocation, migration, cleanup and operator access. |
| 8. Production engineering | Package a single-host deployment, operational budgets, synthetic demo, encrypted recovery and release validation. | Exercise isolated installations and recovery, run provider, browser and load tests, document [release gates](release.md). |

## Verification by layer

- Domain and application tests cover permission combinations, membership changes, state transitions, validation, retry handling, and auditing decisions.
- HTTP integration tests cover DTO and problem response contracts, cookie and CSRF behavior, authorization denial, pagination scope, and download headers.
- PostgreSQL integration tests use a disposable real PostgreSQL instance for Flyway replay and upgrades, foreign keys, session state, authorized queries, isolation, and locking. Exercise Redis rate limits against a real disposable service. Test storage against local and representative S3-compatible adapters.
- Frontend tests cover API error handling, session expiry, and document workflow states. Use browser tests for authorized and unauthorized flows using synthetic accounts and files.
- CI runs builds, tests, Compose checks and an npm dependency audit. Dedicated security assessment remains separate. Sprint closeout records exact commands, results, contract and schema updates, unresolved risks, and the pending next sprint.

See the [requirements](requirements.md) for acceptance criteria and the [security verification cases](security.md#further-release-verification-cases) for planned negative-path coverage.
