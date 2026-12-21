# Folio release candidate notes

20 December 2026 · Proposed tag **v1.0.0-rc.1**. Suitable for controlled local evaluation. The tag has not been created. No release, push or cloud deployment occurred.

## What changes

- A source-built Java 21 API and compiled React client run on a single host with an Nginx same-origin proxy, optional Caddy HTTPS gateway, internal PostgreSQL and Redis, persistent document volume, health checks, bounded logs, resource limits and graceful shutdown.
- V13 adds an optional tenant quota and two indexes. Release Compose defaults to 5 GiB per organization. The API reports owner usage and maximum upload size. Logical charging includes archive and version payloads. The free-space guard is local only. All existing provider references, sessions, authorization checks and migration files remain in place.
- The explorer adds owner totals, clearer capacity feedback and accessible progress. Narrow-screen actions fit the tested 390 px view. Registration and password links require an HTTPS origin in the production profile.
- New operator tools generate private settings, seed fictional data, exercise inherited-access performance, report aggregate storage and create, authenticate and restore encrypted backups.

Follow the [upgrade and rollback checklist](deployment.md#upgrade-and-rollback) before startup on existing data. For a new isolated evaluation see [the demo](demo.md). See the [independent review](sprint-8-review.md), [verification evidence](PROGRESS.md#sprint-8-release-engineering), [performance measurements](performance-8.md) and [limitations](limitations.md).

## Change inventory

Includes the deployment and validation work already present in the working tree at the start of this sprint.

| Area | Paths and purpose |
| --- | --- |
| Infrastructure | compose.release.yaml, compose.https.yaml, compose.tls-test.yaml, compose.demo.yaml, compose.demo-minio.yaml, compose.aws.yaml and compose.backend.yaml. Both applications' Dockerfile and .dockerignore, frontend/nginx.conf, ops/Caddyfile, .gitignore and .github/workflows/verify.yml. |
| Backend | DocumentController, DocumentModels, Documents, DocumentStore, PostgresDocuments, DocumentStorage, StorageConfiguration, UploadPayload, ApiExceptions and AccountMail. New V13__storage_budget.sql. |
| Tests | DocumentFlowIT, AuthFlowIT, UploadPayloadTest, verify-governance-upgrade.ps1 and frontend/tests/documents.spec.ts. |
| Client | frontend/src/documents.tsx, frontend/src/style.css and frontend/preview-demo.mjs. |
| Operations | ops/init.mjs, ops/demo.mjs, ops/storage.sql, ops/recovery.mjs, ops/recovery-config.mjs, ops/recovery.test.mjs, performance/release.js and performance/release.mjs. |
| Documentation | README, engineering index, PROGRESS, requirements, sprint plan, architecture, database, storage, frontend, API contracts and limitations. New deployment, R2, backup, demo, performance-8 and release guides plus two Sprint 8 screenshots. |

## Release gates and roadmap

1. Run the updated GitHub Actions workflow on the candidate commit. Verify a fresh checkout and an upgrade on a copy of the intended installation. Record actual image digests. Several images use moving tags and the backend build pulls package updates. Source builds are repeatable procedures without bit-for-bit reproducibility guarantees.
2. Rehearse Linux host reboot and staging on the selected architecture. Verify persistent mounts, SMTP delivery, public TLS renewal, backup storage, credentials, provider behavior and alarms. ARM64, public DNS, live SMTP, a real clamd, AWS, R2, external MinIO, Vercel and off-host cutover remain untested. Local MinIO is AMD64.
3. Test real file sizes, concurrent uploads, folder depth, repeated baseline measurements and longer failure scenarios. Resolve the observed throughput difference if repeatable. Set a capacity budget, alert policy, backup frequency and measured recovery objectives. A single VM has no automatic failover. The coordinated backup requires downtime and temporary plaintext space.
4. Before broad public exposure address the proxy-shared authentication rate budget, external registration policy, host secret management, abuse controls and recovery of sessions and links. Schedule the separate application security assessment in a future authorized cycle. No penetration test, dedicated assessment, certification or production-readiness claim is part of Sprint 8.
