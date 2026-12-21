# Progress log

## Sprint 8 independent review

20–21 December 2026. Reviewed the uncommitted Sprint 8 work against d298135. See [findings, evidence and remediation](sprint-8-review.md) and the [updated recovery procedure](backup.md). No Critical findings. Fixed two High, one Medium and one Low. No migration, API contract, permission rule or live session behavior changed.

- **High** — recovery originally copied infrastructure credentials and a live session population. The baseline recovered the same signing key and two active sessions. Drills now generate independent secrets and revoke copied sessions, share links, invitations and account links in the restored database before startup.
- **High** — a backup with a mismatched database role passed archive validation. The tool now matches the captured settings to the source, uses that same input for S3, and checks writer identity and restart time. The original mismatch now fails before writer shutdown with no output archive.
- **Medium** — automatic retention could change the restored fixture before verification. Paused storage maintenance in the isolated copy. Five overdue archives remained available in the drill and production cleanup still defaults on.
- **Low** — hidden storage requests caused repeated aggregate queries. Mounted the usage component only on the unfiltered root. A regression test counted six requests before correction. The first rerun had five passing browser cases and one failure from including the root refresh. After synchronizing on folder creation, zero hidden requests were observed and the refreshed root showed the uploaded size.

| Executed locally | Final result |
| --- | --- |
| `& .\backend\src\test\verify-governance-upgrade.ps1 -Project folio-review8-it` | Populated V5–V13 rollback fixture passed with new NULL inheritance and negative quota checks. Clean installs also succeeded. |
| `.\mvnw.cmd -ntp -B -Pintegration verify` in backend | BUILD SUCCESS. 8 units discovered, 7 passed, 1 Windows symlink skip. All 57 integration tests passed with no skips or errors, including 40 documents, 12 identity and 5 organization cases. Added shared-editor attribution, quota, authorized retry and revocation regression coverage. |
| `docker run --rm --network none --user 10001:10001` with read-only JUnit launcher and compiled classes on eclipse-temurin:21-jre-noble | 2 filesystem tests passed, including the Windows skip. These repeat the local storage unit cases. |
| `.\mvnw.cmd -ntp -B -Pintegration '-Dit.test=DocumentFlowIT' failsafe:integration-test failsafe:verify` | All 40 document tests repeated successfully on isolated MinIO, 0 failures, errors or skips. |
| `npm.cmd --prefix frontend run build` and `npm.cmd --prefix frontend test` with DMS_TEST_WEB_PORT=18088 and DMS_TEST_MAILBOX=http://127.0.0.1:28088 | TypeScript and Vite passed with dependency directive warnings. 6 Chromium tests passed through the rebuilt release Nginx frontend, 0 failed or skipped. |
| `node --test ops/recovery.test.mjs` | 4 passed, 0 failed or skipped. Added to the verification workflow. Remote configuration checks use synthetic inputs. |
| `node ops/recovery.mjs` save, save-s3, validate and restore on folio-review8-demo, then `node ops/demo.mjs verify` and `node ops/demo.mjs mixed` | Local and mixed recovery passed on isolated projects. Zero live source sessions or consumable account, sharing or invitation links before canary logins. Fresh owner and peer logins, inherited access, search, three revisions, restored local and MinIO content passed. Confirmed pending source records and overdue archives survived independently. |
| `docker compose --env-file .env.demo -p folio-review8-tls -f compose.release.yaml -f compose.https.yaml -f compose.tls-test.yaml up -d --build --wait --wait-timeout 180` | Local production profile healthy. SPA and CSRF returned 200, management returned 404. Confirmed HSTS, Secure HttpOnly Strict CSRF cookie and default cleanup enabled. |
| `node --check` and `git diff --check` | Operator script syntax and tracked whitespace checks passed. |

**Decision** — ready for the next engineering sprint and controlled evaluation. The hosted workflow, remote storage, public certificates, Linux VM reboot, ARM64, real mail, live cutover and sustained capacity remain unverified. No new k6 throughput measurements, external deployment or dedicated security testing in this review.

## Sprint 8 release engineering

20 December 2026. Started from d298135 with existing uncommitted deployment, validation and test work. Inspected instructions, earlier sprint logs, migrations, application code, storage, frontend, workflows and benchmark harnesses. Preserved that work and the existing development stack. The plan was to stabilize packaging, add capacity accounting under existing locks, exercise isolated recovery, measure and document the release.

Implemented the [single-host stack and cloud options](deployment.md), [capacity rules](storage.md#storage-budgets), V13 migration and [owner API](api-contracts.md#sprint-8-capacity), [encrypted recovery](backup.md), [synthetic demo](demo.md), responsive usage feedback and an expanded GitHub Actions workflow. See [release notes and changed files](release.md), [architecture](architecture.md#sprint-8-single-host-release) and [ER diagram](database.md#v13-organization-storage-budgets).

### Local verification

Tests used fictional data, fresh projects, private generated credentials, a temporary filesystem and loopback ports. The integration stack used folio-it8 on PostgreSQL 36432, Redis 37379, Mailpit SMTP 31026 and HTTP 38026, and MinIO 39006. The Docker demo used folio-rc8. The original development settings and volumes were excluded. Counts below are final runs with repeated subsets shown separately.

| Command or check | Outcome |
| --- | --- |
| `.\mvnw.cmd -ntp -B -Pintegration verify` from backend | Build passed. Windows units 8 discovered, 7 passed, 1 symlink skip. Integration 56 passed, 0 failed, 0 errors, 0 skipped. Documents 39, identity 12, organizations 5. |
| Linux Java 21 JUnit launcher, `docker run --rm --network none --user 10001:10001` with read-only classes, tests and launcher | Both LocalStorageServiceTest cases passed, including the Windows skip. Separate repeat, no additional distinct tests. |
| `.\mvnw.cmd -ntp -B -Pintegration '-Dit.test=DocumentFlowIT' failsafe:integration-test failsafe:verify` with S3 default, path-style and isolated MinIO | 39 passed, 0 failed, 0 errors, 0 skipped. Includes simultaneous reservations, zero free space, usage isolation, version and archive accounting, provider switches, cleanup, redirect and deduplication failures, membership changes, sharing, audit and retention. |
| `& .\backend\src\test\verify-governance-upgrade.ps1 -Project folio-it8` | Populated V5 through V13 migration replay in a rollback transaction passed. Fresh release Flyway installations also passed. Earlier migrations unchanged. |
| `npm.cmd --prefix frontend run build` and npm audit | TypeScript and production bundle passed with third-party directive warnings. npm reported zero known vulnerabilities at check time. This is dependency hygiene only. |
| `$env:DMS_TEST_WEB_PORT='18088'`, `$env:DMS_TEST_MAILBOX='http://127.0.0.1:28088'`, `npm.cmd --prefix frontend test` | Chromium 6 passed, 0 failures or skips. Registration, verification, cross-tab session, logout, password recovery, directory management, file lifecycle, keyboard, drag and drop, mobile and share-fragment state. Share navigation uses a mocked response. |
| `node frontend/preview-demo.mjs` | Reviewed [desktop](screenshots/sprint8-1366.png) and [mobile](screenshots/sprint8-390.png). Corrected wrapping of the mobile folder action, balanced usage text and labeled progress. Checked final rendered results for overflow. |
| [Demo commands](../README.md#quick-start-on-windows-or-linux), `node ops/demo.mjs check`, [MinIO switch](demo.md#optional-local-object-store-exercise), `restart backend` followed by `up -d --wait` and check | Source-built images, fresh migrations, seeded registration and mail, both roles, restored content, search and history passed. Old local content remained readable after changing the default to S3 and restarting the API. |
| `docker compose --env-file .env.demo -p folio-tls8 -f compose.release.yaml -f compose.https.yaml -f compose.tls-test.yaml up -d --build --wait --wait-timeout 180` | Production profile on local Caddy TLS. Loopback 18443 returned 200 for SPA and CSRF, 404 for management. Verified HSTS and Secure HttpOnly Strict CSRF cookie. Redis stop returned health DOWN. Restart returned stack to healthy. Compose config checks passed for dev, TLS and AWS overlays. Nginx syntax and Caddy validation passed. |
| `node ops/recovery.mjs` with save, save-s3, validate, restore and settings, then `node ops/demo.mjs verify` and `node ops/demo.mjs mixed` | [Both synthetic drills](backup.md#reproduce-the-synthetic-drill) passed in independent random recovery projects. Two logins, inherited access, three revisions, restored bytes, search and the mixed S3 download passed. Recovered settings matched by file hash. A changed ciphertext byte failed validation. |
| `node performance/release.mjs` and `& .\performance\run.ps1` | [Full performance report](performance-8.md). 428 and 1,070 operations at 218.42 and 351.29/s. Original workload 1,332 at 386.17/s versus 429.14/s on the earlier V12 run. Zero HTTP and validation errors. 52 payload references converged to two files. |
| `node --check` for operator, load and screenshot scripts, `git diff --check`, `git check-ignore` | Local syntax, whitespace and exclusion checks passed. No env, backup, Maven target or frontend build output tracked. Hosted Actions has not run here. |

An early integration run failed one disabled-account test because its login helper required success when the assertion expected denial. Replaced that helper call with a raw request and retained the 401 assertion. A first TLS smoke attempt collided with the demo web port. The test override now uses 18090. Final runs include a disk-gauge lifetime fix, a check that a missing volume creates no reservation and an ordering correction so a version replay needs no new capacity.

Removed the six temporary Docker test projects and their synthetic volumes, generated settings and practice archives. No push, tag, public deployment, paid resources, real provider validation or dedicated security assessment. Recommended candidate **v1.0.0-rc.1** for controlled evaluation subject to the [remaining release gates](release.md#release-gates-and-roadmap).

## Sprint 7 independent review

20 December 2026. Reviewed the current working tree, including the existing Sprint 6 review changes. See the [review report](sprint-7-review.md) for impact, affected methods, reproduction and fixes. No previous migration was edited. V12 enforces immutable physical and reservation metadata. Policy display checks membership and revision before and after Redis. Digest verification now runs outside its locking transactions. The k6 gate requires all planned measurements.

| Command or check | Actual result |
| --- | --- |
| `docker compose -p folio-review7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml up -d --wait postgres redis mailpit minio` | Isolated test infrastructure on loopback ports 26432, 27379, 21026/28026 and 29006. Synthetic accounts, temporary filesystem, private injected settings. |
| `.\mvnw.cmd -ntp -B -Pintegration '-Dit.test=DocumentFlowIT#sprint7*' verify` from backend before fixes | Three regression tests reproduced the issues on V11. Two lock errors (55P03) and one unexpected successful size rewrite. SQL confirmed the changed size on two synthetic rows. Restored the fixture before upgrading. |
| `.\mvnw.cmd -ntp -B -Pintegration '-Dit.test=DocumentFlowIT#sprint7*+persistedProvider*+displayCache*+unavailableRedis*+simultaneousIdentical*+failedCanonical*' verify` | All eight focused checks passed after V11 to V12 upgrade. |
| `& .\backend\src\test\verify-governance-upgrade.ps1 -Project folio-review7` | Populated V5 through V12 rollback fixture passed. New checks reject shared checksum and original reservation key updates. |
| `.\mvnw.cmd -ntp -B -Pintegration verify` | Final local run passed 50 integration tests including all 34 document, 11 authentication and 5 organization tests. Windows passed five unit tests, skipped one symlink test. |
| `docker run --rm --network none --user 10001:10001` with read-only JUnit launcher and classpath mounts on eclipse-temurin:21-jre-noble | Both LocalStorageServiceTest cases passed including symlink protection. |
| `npm.cmd --prefix frontend run build`, `npm.cmd --prefix frontend audit --audit-level=moderate` | TypeScript and Vite passed with existing third-party use-client warnings. Registry reported zero known vulnerabilities. No lint script is configured. |
| Offline `grafana/k6:1.4.2 run --quiet --no-usage-report -` with one successful sample then a synthetic exception | Unmodified gate exited 0. Revised workload gate correctly exited 99. |
| `.\mvnw.cmd -ntp -B -Pintegration '-Dit.test=DocumentFlowIT' failsafe:integration-test failsafe:verify` | S3 path style, MinIO bucket folio-review7-test, Redis database 1. All 34 methods reported passing. The blocked local adapter check runs only with LOCAL as default. The provider-routing test used both adapters. No AWS deployment was tested. |
| `docker compose -p folio-review7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml config --quiet` | Compose validation passed. Removed only the disposable review stack and its synthetic volumes. |
| `docker compose -p folio-s7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml build backend` then `up -d --no-build --wait postgres redis mailpit backend minio`, `.\performance\run.ps1` | Clean Flyway V1 through V12, Java 21 image and local volume. All 1,332 operations completed with zero errors. SQL and filesystem agreed on 52 references to two objects. See the [performance report](performance.md#review-verification-on-v12) for latency percentiles, resource samples and limits. |
| `docker compose -p folio-s7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml run -d --no-deps --name folio-s7-review-worker backend` then `.\performance\run.ps1` | Second synthetic organization and two active schedulers. 1,332 operations completed with zero errors, four files of 65,536 bytes, 104 references and 100 retired objects marked DELETED. SQL returned zero mismatches. These checks do not trace how workers divided the jobs. |
| Local HTTP and ECS log checks | Random management credential received 401 for health, metrics and env. A generated request UUID and status matched the corresponding completion record. |
| `npm.cmd --prefix frontend test` with DMS_TEST_WEB_PORT=15176, DMS_DEV_API_TARGET=http://127.0.0.1:18086 and DMS_TEST_MAILBOX=http://127.0.0.1:28026 | All six Chromium tests passed in 1.1 minutes. Five exercised the backend and the share navigation case used mocked responses. |
| `git -c core.safecrlf=false diff --check` and Node Markdown validation | Whitespace, local link and heading targets and balanced fences passed. |

**Decision.** Sprint 7 meets the development acceptance criteria after remediation and is ready for the next sprint. No critical issue was identified. One high, two medium and one low finding were addressed. No frontend or public API changes were required. The verification uses small synthetic workloads, two schedulers on one host and controlled adapter stalls. Large grant trees, multi-host failover, long-duration load, AWS and backup restoration remain unverified. Physical deletion and upload writes can still occupy database connections. Keep the [upgrade precautions](database.md#v12-payload-identity) in force.

## Sprint 7 performance, storage and observability

20 December 2026. Extended the existing Sprint 6 review tree. V10 introduces tenant and provider scoped physical references and cache revision invalidation. V11 avoids unnecessary ACL recursion on document-only calls. The document list pages authorized candidates before version hydration where possible. Current downloads combine grant and payload selection. Read-only display caching is isolated from authorization. Maintenance covers expiry, safe retirement and checksum-verified consolidation. Actuator, ECS completion logs and bounded-tag meters provide operational visibility. The [performance report](performance.md) lists the fixture, configuration, commands, observations and limits.

All accounts and files were synthetic in the isolated folio-s7 Compose project. PostgreSQL used loopback 26432, Redis 27379, Mailpit 21026/28026, MinIO 29006 and the Java 21 service 18086. The Windows build used Java 26 targeting 21. Database, Redis, signing and MinIO credentials came from private runtime settings. Host integration tests used a separate temporary filesystem root. No frontend behavior changes in this sprint.

| Verification | Result |
| --- | --- |
| `& .\backend\src\test\verify-governance-upgrade.ps1 -Project folio-s7` | Populated V5 through V11 rollback test passed including physical backfill, visibility and history protections. Existing V9 test database upgraded through V11. |
| `.\mvnw.cmd -ntp -B -Pintegration verify` from backend | First full pass had 45 integration tests. Adding Redis outage coverage exposed duplicate Redis YAML timeout properties during an intermediate run. Removed the redundant entries. Final run passed 46 integration tests (30 document, 11 authentication, 5 organization). Five unit tests passed and Windows skipped one symlink test. |
| `docker run --rm --network none --user 10001:10001` with read-only classpath mounts, eclipse-temurin:21-jre-noble and the temporary JUnit Platform launcher in backend/target | Both LocalStorageServiceTest checks passed including the symlink case. |
| `.\mvnw.cmd -ntp -B -Pintegration '-Dit.test=DocumentFlowIT' failsafe:integration-test failsafe:verify` | All 30 final document tests passed on path-style MinIO with Redis database 1. The earlier set of 29 also passed. An aggregate SQL cross-check over the two test providers found zero mismatched physical reference counts. |
| `npm.cmd --prefix frontend run build` | TypeScript and Vite passed with third-party use-client directive warnings. |
| `docker compose -p folio-s7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml build backend` | Java 21 image built with the verified JAR. |
| `.\performance\run.ps1` on fresh single-instance stacks | All three measured runs completed 1,332 requests each with zero errors. The original V9 run gave 355.59 requests/s. Replaying that image immediately before V11 gave 209.13 versus 235.49 requests/s. Several p99 values rose. V11 applied 11 migrations on a fresh database. EXPLAIN ANALYZE showed both folder scans skipped. Local retained files fell from 52 to 2 on repetitive inputs. |
| `docker compose -p folio-s7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml run -d --no-deps --name folio-s7-worker backend`, then `.\performance\run.ps1` again | Two schedulers online, new tenant with the same bytes. Zero errors. Four physical files, 104 references, 100 deleted tombstones, no count mismatch and a successful post-consolidation download. |
| Local HTTP probes and filtered `docker logs folio-s7-backend-1 --tail 50` | With management disabled and a random credential, health, metrics and env returned 401. Verified response request ID and status matched the ECS completion record. Enabled operator access tested in DocumentFlowIT. |
| `npm.cmd --prefix frontend test` with DMS_TEST_WEB_PORT=15176, DMS_TEST_MAILBOX=http://127.0.0.1:28026 and DMS_DEV_API_TARGET=http://127.0.0.1:18086 | Six Chromium workflows passed in 1.4 minutes including the mocked share-navigation case. |
| `git -c core.safecrlf=false diff --check` and local Node Markdown validation | Whitespace, local link targets and Markdown fences passed. |

The new integration cases exercise simultaneous independent uploads, cross-tenant separation, version restore and purge accounting, preservation of healthy bytes on failed canonical verification, display invalidation, membership revocation, simulated Redis failure, protected health and metrics, and expired-link credential cleanup. Existing authorization and lifecycle cases continue on both providers. The measurements cover a small synthetic workload, with no AWS deployment, production sizing or disaster recovery claims.

## Sprint 6 review

Reviewed `4a38f7e` on 19 December 2026. The [review report](sprint-6-review.md) records causes, consequences, fixes, regression coverage and remaining risks. No existing Flyway file was changed.

Used disposable Docker Compose project `folio-review6` with the same loopback ports and Java toolchain as the Sprint 6 run below. Credentials were injected at runtime. All users, links and documents were synthetic. Maven commands ran from `backend`. Frontend and Docker commands ran from the repository root.

### Reproduction

- `./mvnw.cmd -B -ntp -Pintegration '-Dit.test=DocumentFlowIT#review*' verify` initially failed all four new checks. Restore accepted damaged bytes and link issuance accepted a concurrent replacement (both 201). Legacy grant PUT erased a restriction (204). The runtime UPDATE privilege was present. After changes, the five focused checks including lost write authority and restore throttling passed on the V8 to V9 upgrade.
- `./mvnw.cmd -B -ntp '-Dtest=DocumentStreamTest' test` initially missed a revocation during the first provider read. `./mvnw.cmd -B -ntp -Pintegration '-Dtest=JwtAccessTokensTest' '-Dit.test=DocumentFlowIT#reviewOldTrash*' verify` initially observed 202 for an obsolete purge confirmation. Both passed in the full rerun.
- `npm.cmd --prefix frontend test -- share-navigation.spec.ts` initially showed the first file after switching fragments. The same Chromium test passed after reader isolation and fragment cleanup.
- `./mvnw.cmd -B -ntp -Pintegration '-Dit.test=DocumentFlowIT#timedGrants*' verify` reproduced a later precision issue after the first full runs. Repeating an identical timed grant left the peer with 404 instead of 200. The SQL now compares timestamps at stored precision. The editor preserves unchanged fractional seconds.

### Verification

| Command | Result |
| --- | --- |
| `docker compose -p folio-review6 -f compose.yaml -f compose.minio.yaml up -d --wait postgres redis mailpit minio` | Healthy. Recreated only the isolated stack for clean replay. Flyway applied V1 through V9. |
| `& .\backend\src\test\verify-governance-upgrade.ps1 -Project folio-review6` | Populated V5 through V9 rollback fixture passed, including preserved IDs and protections for version history and audit events. |
| `.\mvnw.cmd -B -ntp -Pintegration verify` | Both full runs passed, including the final rerun after the expiry fix. All 41 integration tests passed (25 document, 11 authentication, 5 organization). Five unit tests passed on Windows, one skipped. |
| Java 21 Linux JUnit Platform launcher for `LocalStorageServiceTest` with `docker run --rm --network none --user 10001:10001` and read-only classpath mounts | Both tests passed, including the Windows-skipped symlink case. Used the local temporary test launcher under backend/target. |
| `npm.cmd --prefix frontend run build` and `npm.cmd --prefix frontend audit --audit-level=moderate` | TypeScript and Vite passed with dependency directive warnings. npm reported zero known vulnerabilities. No lint script is configured. |
| `.\mvnw.cmd -B -ntp -Pintegration '-Dit.test=DocumentFlowIT' failsafe:integration-test failsafe:verify` | All 25 tests passed with S3 path-style addressing, isolated MinIO bucket folio-review6-test and Redis DB 1. |
| `.\mvnw.cmd -B -ntp undefined` | All four affected tests passed on MinIO after the expiry fix, including renewal, real deadline change and concurrent revocation. |
| `docker compose -p folio-review6 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml up -d --build backend` | Java 21 container built, started and answered the CSRF endpoint with local storage and Mailpit. |
| `npm.cmd --prefix frontend test` and `npm.cmd --prefix frontend test -- auth.spec.ts:5 --repeat-each=3` | First run passed five of six. The second tab showed Session unavailable after the test injected a single CSRF rejection. The three isolated repeats passed without code changes. |
| `npm.cmd --prefix frontend test` final rerun | All six Chromium workflows passed in 1.4 minutes. Five used the Java 21 service and one mocked share navigation. |
| `git -c core.safecrlf=false diff --check` and local Node checks | Whitespace check passed. Verified 141 internal links and Markdown fences. A common secret-format scan of 121 tracked and new text files found no matches. |

### Readiness and remaining limitations

Sprint 6 meets its acceptance criteria in the tested development configurations and is ready for the next sprint after the four High and four Medium fixes. The first two-tab browser failure remains unexplained. A refresh denial was recorded near the failure. The repeats gave no reliable reproduction, so session and CSRF controls were left intact. Monitor this workflow in CI. Upgrade custom API clients to send archive and document timestamps. Private storage, privileged database access, backups, delayed cleanup and previously delivered bytes remain operational boundaries. No production load test, AWS deployment, live antivirus, external SMTP test or penetration test was performed.

Checked nine successful Flyway version records. Removed the isolated containers, network and three Docker volumes with `docker compose -p folio-review6 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml down --volumes`. The normal installation was left unchanged.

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
