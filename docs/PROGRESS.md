# Progress log

## Sprint 6 · Lifecycle, recovery and secure sharing · 19 December 2026

Extended the existing scoped, immutable version and storage flows. A restore adds a fresh version ID and number referring to the selected immutable payload. Owner-only recycle bin recovery always returns to private root. Confirmed purge and retention expiry queue the entire history through provider-specific cleanup. The default for new deletions is 30 days. Existing archives have no automatic deadline.

Implemented expiring and metadata-only grants, link creation and revocation, optional BCrypt passwords, membership checks and an explicit organization OWNER policy for anonymous PUBLIC links. Added owner policy settings, version recovery, link access, recycle bin and a current-visibility activity feed in React. See [API](api-contracts.md#sprint-6-lifecycle-and-sharing), [schema](database.md#v8-lifecycle), [security](security.md#sprint-6-sharing-and-recovery), [threat model](threat-model.md#sprint-6-lifecycle-and-link-review) and [walkthrough](frontend.md#sprint-6-walkthrough).

### Verification report

Used only the isolated `folio-s6` Compose project with synthetic users and files, loopback PostgreSQL 26432, Redis 27379, SMTP 21026, Mailpit 28026, backend 18086, MinIO 29006 and browser 15176. Supplied credentials at runtime. Used JDK 26 targeting Java 21, Java 21 in Docker and the existing Node toolchain.

| Command | Observed result |
| --- | --- |
| `docker compose -p folio-s6 -f compose.yaml -f compose.minio.yaml up -d --wait postgres redis mailpit minio` | Services started. Clean install applied eight migrations. Confirmed eight successful Flyway version records. |
| `& .\backend\src\test\verify-governance-upgrade.ps1 -Project folio-s6` | Populated V5 through V8 rollback fixture passed, preserving old version IDs and grants, legacy archives, disabled external policy and audit protections. |
| From backend, `.\mvnw.cmd -B -ntp -Pintegration verify` | 35 integration tests passed (19 document, 11 identity, 5 organization). Four unit tests passed and the Windows symlink test skipped. Both filesystem tests passed under JUnit Platform in a separate Java 21 Linux container with read-only mounts and networking disabled. |
| From backend, `.\mvnw.cmd -B -ntp -Pintegration '-Dit.test=DocumentFlowIT' failsafe:integration-test failsafe:verify` | All 19 document tests passed with S3 path-style access to isolated MinIO, test bucket folio-s6-test and Redis DB 1. |
| Focused `-Dit.test=DocumentFlowIT#links*` verification | Reran on both providers after the final audit privacy change. Each passed, including the outsider ID assertion. |
| `npm.cmd --prefix frontend run build` and `npm.cmd --prefix frontend audit --audit-level=moderate` | TypeScript and Vite passed with nonblocking module directive warnings. No known npm findings. No separate lint script. |
| `docker compose -p folio-s6 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml up -d --build backend` and `npm.cmd --prefix frontend test` | The final Java 21 container started, and all five Chromium workflows passed in 1.4 minutes. |

For browser verification set DMS_PUBLIC_ORIGIN=http://127.0.0.1:15176, DMS_TEST_WEB_PORT=15176, DMS_TEST_MAILBOX=http://127.0.0.1:28026 and DMS_DEV_API_TARGET=http://127.0.0.1:18086. Browser and provider suites ran sequentially. The document workflow compared recovered bytes and exercised a second browser with a password-protected external link, then revoked the link and checked rejection.

Intermediate tests caught missing optional link flags (400) and a test client missing anonymous CSRF credentials (403). Defaults now fail closed. The test explicitly checks 403, then presents a genuine CSRF cookie and header. Review also found that signed-in external visitors could have their UUID exposed in another tenant's audit view. External events omit visitor identity.

Release considerations include forwarding and copying, expiry of inactive owners’ trash, asynchronous provider deletion, metadata tombstones, backup and bucket retention and the absence of legal holds. No real AWS deployment, external mail delivery, live antivirus run or penetration test was performed. Follow [Windows startup](frontend.md#start-on-windows) after paired backups and stopping older application instances. The isolated stack and its three synthetic volumes were removed. No normal installation was upgraded during verification. Checked 137 internal Markdown links. A working-tree scan for common secret formats found no matches.

## Sprint 5 · Governance, search and security · 19 December 2026

Implemented V7, owner-managed classifications and tags, indexed search over the existing visibility model, an organization OWNER audit dashboard and bounded JSON export. Added correlated session, identity, denial and governance events, scan controls, transfer and refresh limits, API headers, and runtime package fixes. Updated [architecture](architecture.md), [database](database.md#v7-governance), [API](api-contracts.md#sprint-5-governance-and-audit), [threat model](threat-model.md), [security assessment and manual VAPT plan](security-assessment.md) and [workspace walkthrough](frontend.md#sprint-5-walkthrough).

### Startup and verification

Follow [Start on Windows](frontend.md#start-on-windows) with the private environment file. Back up the database and private objects together before upgrading. Stop older backends and confirm pg_trgm is available. Scanning is optional and disabled by default. See [private scanner setup](storage.md#optional-clamav-scanning). All tests below used synthetic data. The disposable Compose project and its three test volumes were removed after verification. No migration or deployment was run against the normal user stack.

The isolated Compose project was `folio-s5` with PostgreSQL 25432, Redis 26379, Mailpit SMTP 21025, Mailpit web 28025, backend 18084, web 15173 and MinIO 29000 on loopback. Test credentials were supplied at runtime. In particular the browser backend used Mailpit and its public origin was `http://127.0.0.1:15173`. The host JVM used the isolated database URL, Redis, SMTP and temporary local directory. The S3 run used a private test bucket, path-style local endpoint, disposable MinIO credentials and Redis database 1.

| Command or check | Result |
| --- | --- |
| `docker compose -p folio-s5 up -d --wait` and isolated backend verification | PostgreSQL, Redis and Mailpit. Clean Flyway V1–V7 succeeded with seven recorded migrations. |
| `& .\backend\src\test\verify-governance-upgrade.ps1 -Project folio-s5` | Rollback-only populated V5 → V6 → V7 check passed. Retained READ, EDIT and revoked rights, INTERNAL defaults, empty tags and append-only UPDATE and DELETE triggers. Corrected SQL dollar quoting in an intermediate test harness. |
| From backend, `.\mvnw.cmd -B -ntp -Pintegration verify` | JDK 26 targeting Java 21. 31 integration tests passed (15 documents, 11 identity, 5 organizations). Four unit tests passed, one symlink check skipped on Windows. Both local filesystem tests passed separately with JUnit Platform in Java 21 Linux using read-only class mounts and no network. |
| `docker compose -p folio-s5 -f compose.yaml -f compose.minio.yaml up -d --wait --build minio` then from backend `.\mvnw.cmd -B -ntp -Pintegration '-Dit.test=DocumentFlowIT' failsafe:integration-test failsafe:verify` | All 15 document and authorization tests passed against MinIO on the final code. |
| `docker compose -p folio-s5 -f compose.yaml -f compose.backend.yaml up -d --build backend` | Java 21 container started and the CSRF bootstrap responded. |
| `npm.cmd --prefix frontend run build` | TypeScript and Vite passed. Nonblocking module directive warnings. No separate lint script. |
| `npm.cmd --prefix frontend test` using DMS_TEST_WEB_PORT=15173, DMS_TEST_MAILBOX=http://127.0.0.1:28025 and DMS_DEV_API_TARGET=http://127.0.0.1:18084 | Dedicated final Chromium run passed all 5 workflows in 57.4 seconds. Coverage includes saved classification and tags, advanced filtering, mobile audit details and a JSON download. |
| `npm.cmd --prefix frontend audit --audit-level=moderate`, `docker scout cves local://folio-s5-backend:latest` and `--only-fixed` | No npm findings. Seven updated Ubuntu packages. Final scan of 373 packages reported 0 critical, 0 high, 26 medium and 3 low. No additional fixes listed. |
| Working-tree text checks, Markdown targets and `git -c core.safecrlf=false diff --check` | Common credential patterns produced no matches. Local links and diff checks passed. |

Compose configuration validation passed with `docker compose -p folio-s5 -f compose.yaml -f compose.backend.yaml config --quiet`. A local curl check against /api/v1/organizations returned 401 for an unauthenticated GET and an unrelated-origin preflight. The preflight had no Access-Control-Allow-Origin. GET included correlation, referrer, permissions, CSP, cache, MIME and frame headers.

An early Playwright selector timed out on Classification. Using the combobox's accessible name fixed it. Another run overlapped MinIO tests on shared dependencies and saw three session or email timeouts. The precise cause was not established. Run these suites sequentially. Local ClamAV protocol simulation and scanner test doubles verify publication behavior only. External SMTP, AWS, live ClamAV, enterprise load, recovery and independent penetration testing remain unverified.

## Sprint 4.5 · Frontend product experience · 19 December 2026

The old explorer kept creation forms and every row action visible, used the same layout for every item, and had no persistent workspace navigation. The redesign uses a shared workspace shell, responsive sidebar, account menu, scoped search, accessible native dialogs, metadata and history panels, keyboard menus, light and dark palettes, loading placeholders and action feedback. Organization management, invitation flows, direct grants, credential screens and account email forms use the same controls. Lucide supplies consistent icons and Inter is bundled locally. React, TypeScript, Vite, existing authentication endpoints, permissions, provider handling and download authorization remain in place.

The explorer accepts queued drag-and-drop and picker uploads, opens folders through authorized breadcrumbs, and supports grid and list layouts. Bulk move operates on owned documents. Removal uses existing archive and empty-folder operations. Batches report partial failures. Scope changes discard selections, search state and mounted data. Only theme, layout and sidebar preferences are written to local storage. Same-origin session changes signal other open tabs without sharing credentials.

### Visual checks

Reviewed real Chromium screenshots at 1320 × 840 and 390 × 844 using synthetic accounts. Reduced card height so the second desktop row fits, separated size and date columns in list view, improved dark label contrast, centered mobile folder marks and emphasized the sharing target and primary action.

[Desktop grid](screenshots/files-desktop.png) · [Dark list](screenshots/files-dark.png) · [Mobile explorer](screenshots/files-mobile.png) · [Sharing](screenshots/sharing.png) · [Directory](screenshots/people.png) · [Sign-in](screenshots/sign-in.png) · [Mobile sign-in](screenshots/sign-in-mobile.png)

### Startup

Use the [setup guide](frontend.md#start-on-windows) for a fresh checkout. For the existing Windows development setup with a built Sprint 4 backend, local storage and private `.env`, start Docker Desktop and run from the repository root.

```powershell
docker compose -f compose.yaml -f compose.backend.yaml up -d --build --wait
if ($LASTEXITCODE) { throw 'Compose startup failed' }
$port = (docker compose -f compose.yaml -f compose.backend.yaml port backend 8080).Split(':')[-1]
$env:DMS_DEV_API_TARGET = "http://127.0.0.1:$port"
npm.cmd --prefix frontend ci
if ($LASTEXITCODE) { throw 'Dependency installation failed' }
npm.cmd --prefix frontend run dev
```

Open [Folio](http://127.0.0.1:5173). Local verification and recovery mail arrives in [Mailpit](http://127.0.0.1:8025).

### Verification and limits

- `npm.cmd --prefix frontend run build` passed TypeScript and Vite. Fixed a missing icon import and replaced an unavailable font subset entry with the package index. Vite reported nonblocking module directive warnings. There is no separate lint script.
- Ran the existing backend in the disposable `folio-ux` Compose project with PostgreSQL, Redis and Mailpit. Set `DMS_TEST_WEB_PORT=15173`, `DMS_TEST_MAILBOX=http://127.0.0.1:28025`, `DMS_DEV_API_TARGET=http://127.0.0.1:18084` and `FOLIO_SCREENSHOTS=1`. The original four browser scenarios passed with updated interaction selectors. Added checks for tab invalidation, permission refresh, persisted preferences, multi-upload, keyboard navigation, mobile selection, bulk operations and upload rejection.
- Intermediate browser runs timed out on a still-open actions dialog and a checkbox that unmounts on selection. Updated the interactions. An overlapping diagnostic run lost the preview server when its owning suite ended.
- Final dedicated preview run of `npm.cmd --prefix frontend test` passed all five Chromium workflows in one minute, including bulk move, removal, revoked access after refresh and cross-tab sign-out. The disposable project and its synthetic data volumes were removed. Checked Markdown links and `git diff --check`.
- Server source and migrations are unchanged. Backend integration and cloud deployment checks were outside this frontend sprint. Browser coverage is Chromium only. Search is scoped to the active organization and file view. Live remote revocation notices, atomic batches, cross-organization search and secure previews would require additional services or API contracts. See [workspace limitations](frontend.md#scope-and-limits). Sprint 5 remains pending.

## Sprint 4 MVP update · 18 December 2026

Implemented document and folder permissions for users, teams, departments and organization membership. Active membership gates every decision. SQL resolves ownership and direct plus inherited rights, masks private ancestry and scopes search, sort, history, pagination and downloads. The explorer includes Shared with me, a paged sharing dialog, effective rights and action controls. Basic permission, mutation and download authorization events use the existing restricted event table.

Security review tightened delegation to direct owner-issued authority, serialized dependent revocation, restricted moves and subfolder creation to owners, required a visible parent for collaborator folder renames and disallowed directory self-enrollment. Legacy EDIT retains version submission without rename rights. See the [threat model and authorization test matrix](threat-model.md), [permission contract](api-contracts.md#sprint-4-permissions-and-discovery), [MVP diagram](architecture.md#mvp-authorization-path), [administrative recovery policy](recovery-policy.md), [demo](mvp-demo.md) and [limitations](limitations.md).

| Check | Result |
| --- | --- |
| Isolated Compose project `dms-acl-check` with PostgreSQL, Redis and Mailpit | Docker Desktop started. Flyway applied V1 through V6 to an empty database. Verified all six success records. A separate rollback-only `psql -v ON_ERROR_STOP=1` fixture applied V1–V5, seeded active READ and EDIT and a revoked grant, applied V6 and checked resulting masks 1, 33 and 0. |
| Backend `.\mvnw.cmd -B -ntp -Pintegration verify` from backend | Initial 23 existing integration tests passed. Final suite passed all 28 (12 documents, 11 identity, five organization). Three unit tests passed. Windows skipped one symlink test due to OS privilege. Host JDK 26 compiled for Java 21. |
| Linux `LocalStorageServiceTest` via JUnit Platform Launcher and `docker run --rm --network none` | Both tests passed, including symlink rejection, on Temurin 21 with compiled classes mounted read-only. The first classpath preparation encountered an empty entry and was rerun after excluding it. |
| MinIO `.\mvnw.cmd -B -ntp -Pintegration '-Dit.test=DocumentFlowIT' failsafe:integration-test failsafe:verify` with S3 selected | All 12 passed. Verified both LOCAL and S3 rows in PostgreSQL. AWS was not exercised. |
| `npm.cmd --prefix frontend run build` | TypeScript and Vite production build passed. React Router module directive warnings remain. |
| `npm.cmd --prefix frontend test` | Four Chromium workflows passed against Java 21 Compose and Mailpit, including two profiles, direct permission edit and revocation, team and organization folder grants, role separation, history and recovery. |
| Documentation and working tree | Fixed a stale security section link. Checked local Markdown links, headings, fences and `git diff --check`. |

Removed the disposable Compose project and its test volumes. The existing laptop deployment and volumes were left untouched. External SMTP, hosted CI, production-scale performance and full backup restoration remain unverified in this update. Sprint 5 remains pending.

## Sprint 4 · 16 December 2026

Implemented immutable file history, owner-managed READ and EDIT grants, revocation and archive. Files start private. Shared files appear at the recipient's root. An organization role alone grants no file access. The Folio redesign includes a responsive workspace, organization directory, explorer toolbar and account forms. New registrations use mailbox verification. Password reset consumes an expiring link and revokes all sessions. Pre-upgrade accounts keep access and need mailbox enrollment before recovery.

| Verification | Observed result |
| --- | --- |
| Maven Wrapper `-B -ntp -Pintegration verify` | Passed. 23 PostgreSQL/Redis integration tests passed, including concurrent version publication, replay, authorized history and search, grant and membership revocation, archive, link purpose, expiry and concurrent consumption. Three unit cases passed and one Windows symlink case skipped. Host JDK 26 compiled with Java 21 release targeting. The Compose deployment runs the package on Java 21. |
| MinIO `-Pintegration -Dit.test=DocumentFlowIT failsafe:integration-test failsafe:verify` | All seven document integration tests passed with S3-compatible storage selected. |
| Flyway and upgrade | V1–V5 applied to an empty PostgreSQL database. A populated V3 fixture preserved the original object key, title and legacy login flag when migrated to V5. The running laptop database upgraded from Flyway V3 to V5. |
| Frontend `npm run build` | TypeScript and Vite production build passed with React Router directive warnings. Desktop and 390px mobile sign-in screens were inspected. |
| Chromium `npm test` | All four workflows passed on the final run. Tests covered emailed verification, reset, rejected replay in the same tab, session revocation and restoration across tabs, folder operations, historical downloads, read-only sharing, revocation and member administration at 390px. Earlier runs exposed same-tab fragment handling, CSRF rejection during cross-tab restoration and test interactions during navigation. Fixed the frontend behaviors and made the tests wait for the destination forms. |
| SMTP and HTTP | Verification and password-reset messages reached Mailpit over SMTP. The app, proxied CSRF endpoint and development inbox returned HTTP 200 on the laptop. External SMTP, AWS deployment and hosted CI were outside this run. |

The pre-upgrade dump was written to a temporary container path that Compose replaced. A post-upgrade custom-format database dump was saved on the PostgreSQL volume and its archive listing was validated. A full restore of that dump was outside this run. The existing document and database volumes were retained.

[API contracts](api-contracts.md#sprint-4-versions-and-sharing) · [Database model](database.md#sprint-4-schema) · [Account email](security.md#account-email) · [SMTP configuration](../README.md#verification-emails-and-password-recovery)

Sprint 5 remains pending, including malware scanning, the organization audit feed and release recovery drills.

## Sprint 3 · 29 November 2026

**Status:** Implemented and verified locally. Sharing, version history, and automatic storage migration remain pending.

The explorer provides private nested folders, breadcrumbs, upload progress, metadata, download, rename, move, delete, filename search, sorting, and pagination. Flyway V3 records metadata, provider, generated object key, and recovery state. The same API uses a named filesystem volume or MinIO. [Architecture and lifecycle](architecture.md#document-lifecycle) · [API contracts](api-contracts.md#sprint-3-folders-and-documents) · [Deployment guide](storage.md)

### Verification

| Check | Result |
| --- | --- |
| Java 21 Maven Wrapper `-Pintegration verify` | Build passed with 21 integration tests and three unit tests. The Windows symlink unit case skipped because link creation requires privileges. The Linux-container smoke test separately verified that the adapter refused a symbolic-link object and did not serve its target. |
| MinIO `-Pintegration -Dit.test=DocumentFlowIT failsafe:integration-test failsafe:verify` | All six document integration tests passed with MinIO selected. Tests exercised private objects, streaming integrity, invalid files, owner and tenant scope, and provider failures. |
| Flyway | Verified V2 to V3 using a database initialized by the packaged Sprint 2 app. V1 through V3 also applied to a separate empty database. |
| Frontend `npm ci --offline` and `npm run build` | Passed. An initial TypeScript return-type error was corrected. Vite emitted its existing React Router directive warnings. |
| Chromium `npm test` | All three flows passed against the named-volume backend and again against the MinIO-backed deployment. |
| Storage switch and OpenAPI | The same backend read an earlier LOCAL file after a restart with S3 as the default. A new MinIO file round-tripped separately. Generated folder, breadcrumb, and document paths were verified. |

The upstream MinIO registry returned HTTP 401 for both requested tags. The development image instead builds from the checksum-pinned official release binary. AWS S3 configuration is documented and was not exercised. Hosted CI execution remains unverified.

### Known limits

Upload checks cover signatures and valid UTF-8 text. Malware scanning, at-rest checksum scrubbing, and storage-wide orphan enumeration remain future work. The worker retries cleanup for files tracked by a reservation or deletion row.

## Sprint 2 · 29 November 2026

**Status:** Implemented and verified locally. Document management remains a later sprint.

The organization module adds owner-led creation, expiring invitations, multiple memberships, route-based organization switching, paginated directories, and department and team management. Owner-only role changes and the final-owner guard run under the organization transaction lock. Member deactivation closes stale invitations and deactivates hierarchy assignments. Existing authentication routes retain their contracts. The bearer resolver recognizes only bearer-authenticated endpoints, so supplying a bearer header does not bypass the cookie routes' CSRF protection. [Organization role matrix and ER diagram](organizations.md) · [API contracts](api-contracts.md#sprint-2-organizations)

### Verification

| Check | Result |
| --- | --- |
| Docker Compose config and startup | Passed. Disposable PostgreSQL 18.7 and Redis 8.10.1 services became healthy. |
| Java 21 Maven Wrapper `-Pintegration verify` | Passed. Two JWT unit tests, ten existing authentication integration tests, and five organization integration tests passed. |
| Flyway V1 to V2 upgrade | Passed. The existing Sprint 1 JAR initialized V1. The Sprint 2 build applied V2 and verified both migration checksums on subsequent startup. |
| Fresh Flyway install | Passed. The packaged Sprint 2 JAR applied V1 and V2 to a separate empty database. |
| Frontend `npm ci --offline` and `npm run build` | Passed. Vite emitted the existing React Router directive warnings. |
| Frontend `npm test` | Both Chromium flows passed. Covered Sprint 1 session restoration and the create, invite, join, switch, role change, department creation, and team creation flows. |
| OpenAPI smoke check | Passed. Verified generated auth, organization, invitation acceptance, and nested team paths. |

The first integration run exposed Spring Security's bearer CSRF exemption. The final suite verifies cookie-route CSRF enforcement even when a bearer header is supplied, and denial of organization writes without a bearer token. Organization tests also cover expiry, email binding, invitation replay, unauthorized roles, cross-organization IDs, assignment cascades, and concurrent last-owner protection. Hosted CI execution remains unverified.

### Known limits

Administrators deliver codes privately. Automated delivery and verified-email enrollment are pending. Organization events are recorded transactionally, with no read interface in Sprint 2.

## Sprint 1 · 29 November 2026

**Status:** Implemented and verified locally. Sprint 2 workspace functionality remains pending.

The repository inspection found the Sprint 0 documents and no existing backend, frontend, or authentication code. The Sprint 1 request changed the runtime target to Java 21 and chose email/password registration and browser authentication. PostgreSQL stores accounts and refresh-token families through Flyway V1. Redis limits sign-in and registration attempts. The React client supports registration, sign-in, a protected dashboard, session restoration, and sign-out. See the [API contracts](api-contracts.md) and [security design](security.md) for the endpoint and concurrency details.

### Builds and tests

| Check | Result |
| --- | --- |
| `docker compose config --quiet` and `docker compose up -d --wait` | Passed for the isolated test project. PostgreSQL 18.7 and Redis 8.10.1 became healthy. |
| `backend/mvnw.cmd --batch-mode --no-transfer-progress -Pintegration verify` | Passed on Microsoft OpenJDK 21.0.13.1 with Maven 3.9.11. Packaged the backend JAR. Two unit tests and ten HTTP integration tests passed against PostgreSQL and Redis. |
| Flyway V1 | Applied to a freshly initialized database. Subsequent startup validated V1 without reapplying it. The tests confirmed the application role lacks access to the migration history schema. |
| `npm ci --offline` and `npm run build` | Clean lockfile install and production build passed on Node 24.20.0 and npm 11.19.0. The first build exposed a Web Locks TypeScript typing issue, which was fixed. Vite emitted non-blocking React Router directive warnings. |
| `npm test` | One Chromium test passed with the packaged backend. Covered registration, failed and successful login, dashboard protection, cookie restoration across tabs, session check, logout, and no browser storage credentials. |
| Swagger/OpenAPI smoke check | Enabled docs for the smoke run and verified seven authentication routes, the required refresh CSRF header, and a successful Swagger UI response. |

Backend coverage includes duplicate registration, invalid credentials, invalid and expired access tokens, hash-only refresh storage, rotation, reuse, concurrent refresh, logout, unauthorized requests, CSRF enforcement, request validation, and Redis throttling. The GitHub Actions workflow was added. Hosted execution was outside this local run.

Markdown checks passed for ten files and 29 internal links. The isolated test containers, volume, and temporary credentials were removed after verification.

### Known limits

- Registration provides no email verification, MFA, or password recovery. The basic Redis rate limiter works per network peer and uses a shared quota behind a proxy unless trusted forwarding is configured.
- One deployment signing key is active at a time. Expired session and refresh-token cleanup needs an operational retention policy. Concurrent replay revokes the session and can force a new sign-in, including in browsers without cross-tab Web Locks or after a lost refresh response.

## Sprint 0 · 29 November 2026

**Status:** Documentation complete. Application builds and tests are pending the project scaffold.

The inspected working tree contained only `.git`. `master` had no commits and the index contained no tracked files. There was no application code, build manifest, Compose definition, or test suite. Sprint 0 added repository instructions and the engineering documents indexed in [docs/README.md](README.md).

### Build and test attempts

| Command | Observed result |
| --- | --- |
| `mvn.cmd --batch-mode --no-transfer-progress --offline verify` | Exit 1. Maven reported a missing `pom.xml` and stopped before compilation and tests. It also emitted `Access is denied.` |
| `npm.cmd run build` | Failed with `ENOENT` for the repository `package.json`. The command used a temporary npm cache and an explicit repository prefix. |
| `npm.cmd test` | Failed with `ENOENT` for the same manifest. No frontend tests ran. |
| `docker compose config --quiet` | Exit 1. Compose reported that no configuration file was provided. Docker also warned that the sandbox could not read the user's Docker configuration. |
| `docker compose build` | Exit 1 with the same missing Compose definition and configuration warning. No images were built. |

Tool version probes reported Java and `javac` 26.0.1, Maven 3.10.0, Node 24.20.0, npm 11.19.0, Docker 29.9.2, and Docker Compose 5.6.1. These observations describe the local environment. Sprint 1 will pin the project's toolchain.

### Documentation checks

PowerShell checks passed for nine Markdown files, 25 internal links including two heading anchors, heading and fence structure, whitespace, shared version states, workspace roles and document grants, and uniqueness across 16 API operation rows. Git status and the file inventory showed only the new Markdown files.

### Decisions and open items

- The Sprint 0 design proposes workspace isolation, enterprise OIDC with server-side browser sessions, explicit document grants, private storage with quarantined uploads, and app-mediated downloads. These are design decisions pending implementation.
- At Sprint 0 close, build and test entry points and the Java 26 support decision were pending. Sprint 1 superseded the earlier runtime and identity plans.
- Workspace provisioning, scanner selection, storage provider compatibility, upload limits, idempotency, and production recovery decisions were deferred to later sprints.
