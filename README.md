# Folio · Secure document management

Folio is a multi-tenant document workspace with version history, private-by-default files, live permission checks and an organization audit trail. This repository contains the web client, API, schema, deployment configuration and reproducible local exercises.

[Run the demo](docs/demo.md) · [Deploy on Linux](docs/deployment.md) · [Back up and recover](docs/backup.md) · [Release evidence](docs/release.md) · [Engineering index](docs/README.md)

![Folio explorer with the fictional Aurora Research workspace](docs/screenshots/sprint8-1366.png)

## Capabilities

- **Workspace** — verified accounts, rotating sessions, organizations, invitations, departments and teams.
- **Files** — keyboard and mobile navigation, uploads, private streaming, search, tags, classification, immutable revisions, restore and retention.
- **Sharing** — user and group grants, folder inheritance, expiring links, optional download rights and audit export. Directory administration alone grants no private file access.
- **Operations** — organization quotas, owner usage, per-tenant deduplication, durable cleanup jobs, protected metrics and coordinated encrypted backups.

Java 21, Spring Boot, Spring Security and JDBC run as one modular service. PostgreSQL 18 and Flyway own state. Redis supports throttling and policy display. The React and TypeScript client builds with Vite. Nginx serves the client and API on one origin behind Caddy. Documents live on a private volume or in configured S3-compatible storage.

## Quick start on Windows or Linux

Use a fresh terminal at the repository root with Node 24, Docker running Linux containers and Compose v2 with BuildKit. Reserve ports 18088 and 28088. Use the generated settings again on subsequent starts. Run the initializer and seed once only.

```sh
node ops/init.mjs demo
docker compose --env-file .env.demo -p folio-rc8 -f compose.release.yaml -f compose.demo.yaml up -d --build --wait --wait-timeout 200
node ops/demo.mjs seed
node ops/demo.mjs check
```

Open [Folio](http://127.0.0.1:18088). Use the generated local sign-ins in `.env.demo-users` or register and verify in [Mailpit](http://127.0.0.1:28088). The demo uses HTTP on loopback. Keep it private. Stop with `docker compose --env-file .env.demo -p folio-rc8 -f compose.release.yaml -f compose.demo.yaml stop`. Keep the same project name to reuse data.

**Upgrading an existing installation?** Follow the [upgrade checklist](docs/deployment.md#upgrade-and-rollback) before running a newer backend. Never point a second stack at a live database or an existing bucket. The recommended candidate label is `v1.0.0-rc.1` pending release checks. No public cloud environment has been validated.

## Previous milestones

The Java 21 Spring Boot modular monolith and React TypeScript client provide account authentication, organization management, and private file management. Sign in, open **Organizations**, and choose **My files** in an organization to use the explorer.

Sprint 7 adds tenant-scoped background deduplication, optimized document reads and protected operations metrics. See the [performance report](docs/performance.md) and [storage operations guide](docs/storage.md#physical-content-maintenance). Take a consistent database and private storage backup and stop **all** older backends before upgrading through [Flyway V12](docs/database.md#v12-payload-identity). Older binaries cannot safely interpret shared payloads.

Sprint 6 adds **Recycle bin**, **Activity**, version restore, expiring grants and optional password-protected sharing links. Follow the [lifecycle walkthrough](docs/frontend.md#sprint-6-walkthrough) and review the [security policy](docs/security.md#sprint-6-sharing-and-recovery) before enabling external links. Anonymous links start disabled. New archives expire after 30 days by default. Set `DMS_TRASH_RETENTION_DAYS` (1–3650) before rollout. Existing archives keep their indefinite deadlines.

Sprint 5 adds **Filters**, classification and tags under file details, and an **Audit log** for organization owners. See the [security assessment](docs/security-assessment.md), [classification policy](docs/security.md#document-classification) and [optional private ClamAV setup](docs/storage.md#optional-clamav-scanning). Back up storage and PostgreSQL together and stop older backend instances before upgrading. V7 requires PostgreSQL `pg_trgm` in `public`. Have the database operator install it first if the Flyway role cannot. Follow the [Windows commands](docs/frontend.md#start-on-windows) to rebuild both applications.

Sprint 4.5 updates the React workspace. Run `npm.cmd --prefix frontend ci` after updating your checkout. See the [workspace guide](docs/frontend.md) for startup, screenshots and keyboard shortcuts.

The Sprint 4 MVP adds folder and document ACLs and a **Shared with me** view. Follow the [two-account demo](docs/mvp-demo.md) to test private paths, group sharing and revocation. See the [architecture summary](docs/architecture.md#mvp-authorization-path), [security review](docs/threat-model.md) and [known limitations](docs/limitations.md). Before upgrading an existing installation, back up PostgreSQL and private storage together and stop old backend instances. Flyway V6 replaces the V5 visibility view.

## Run locally

Install Java 21, Node 24 and npm 11, and Docker with Compose. The Maven Wrapper downloads the pinned Maven distribution on its first run. In PowerShell from the repository root, generate local credentials once and load them into your shell.

```powershell
if (-not (Test-Path -LiteralPath '.env')) {
    $settings = @('DMS_DB_USER=dms_app', 'DMS_MIGRATION_USER=dms_migrator')
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        foreach ($name in @('DMS_DB_PASSWORD', 'DMS_MIGRATION_PASSWORD', 'DMS_REDIS_PASSWORD', 'DMS_JWT_SIGNING_KEY')) {
            $bytes = New-Object byte[] 32
            $rng.GetBytes($bytes)
            $settings += "$name=$([Convert]::ToBase64String($bytes))"
        }
    } finally {
        $rng.Dispose()
    }
    $settings | Set-Content -LiteralPath '.env' -Encoding ascii
}
Get-Content -LiteralPath '.env' | Where-Object { $_ -match '^[A-Za-z_][A-Za-z0-9_]*=' } | ForEach-Object {
    $name, $value = $_ -split '=', 2
    Set-Item -LiteralPath "Env:$name" -Value $value
}
docker compose up -d --wait
Push-Location backend
.\mvnw.cmd spring-boot:run '-Dspring-boot.run.profiles=local'
```

In a second shell, from the repository root run `cd frontend`, `npm ci`, and `npm run dev`. Open [the local app](http://127.0.0.1:5173). The `local` profile binds the API to loopback and permits HTTP cookies for local development. Keep the generated `.env` private and reuse it with the initialized Compose volume. If using a different PostgreSQL host port, also set `DMS_DB_URL` to the matching JDBC URL. The frontend dev proxy target can be set with `DMS_DEV_API_TARGET`.

Set `DMS_OPENAPI_ENABLED=true` before starting the backend to enable [local Swagger UI](http://127.0.0.1:8080/swagger-ui.html) and `/v3/api-docs`. The generated docs are disabled by default.

## Verification emails and password recovery

Open the [local development inbox](http://127.0.0.1:8025) after registering. Open the verification link and enter your registration password, then sign in. Use **Forgot password?** on the sign-in page for recovery. If you already had a Sprint 3 account, select **My account → Verify account email** once to enable recovery. Mailpit captures local SMTP messages for all addresses. Anyone with access to this development inbox can read those messages. Keep its ports bound to loopback.

For real delivery configure a transactional SMTP relay using environment-provided `DMS_SMTP_HOST`, `DMS_SMTP_PORT` (typically 587), `DMS_SMTP_AUTH=true`, `DMS_SMTP_TLS=true`, `DMS_SMTP_USER`, `DMS_SMTP_PASSWORD`, the provider-approved `DMS_MAIL_FROM` and your frontend's HTTPS `DMS_PUBLIC_ORIGIN` without a trailing slash. Recreate the backend after configuration changes. Use the secure application profile behind HTTPS for a deployment. Keep relay credentials out of source control.

In **Organizations → My files**, owners can share with another member, revoke access, upload a version or archive a file. Shared files appear at the recipient's root. **Version history** includes downloads of each published revision.

## Verify

- From `backend`, run `.\mvnw.cmd -Pintegration verify` with the Compose services running and the same environment loaded. This builds the executable JAR and runs unit and HTTP integration tests against PostgreSQL and Redis. The `verify` goal without the profile runs unit tests.
- From `frontend`, run `npm ci` and `npm run build`. To run the authentication and organization browser tests, start the backend with the `local` profile, then run `npx playwright install chromium` and `npm test`. Playwright starts Vite automatically.

For provider selection, filesystem mounts, and MinIO or AWS setup, see the [storage guide](docs/storage.md). The [engineering documentation](docs/README.md) and [progress log](docs/PROGRESS.md) record design decisions and verification results.
