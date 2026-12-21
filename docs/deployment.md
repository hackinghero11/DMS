# Folio deployment and operations

Use the [Windows development instructions](frontend.md#start-on-windows) or the [local demo](demo.md) for evaluation. This runbook targets one Linux VM. All commands start in the repository root. Use a dedicated Docker host and a clean shell. Exported variables override Compose settings. Keep secrets out of terminal recordings and avoid printing resolved Compose configurations.

## A. Single Linux VM

1. Choose an AMD64 or ARM64 distribution with persistent block storage. Install Docker Engine with BuildKit, Compose v2.24.4 or newer, git, tar, OpenSSL and Node 24 for the operator scripts. Use a trusted operator account with Docker access. Docker access is equivalent to host administration. Confirm `docker info`, `docker compose version` and `node --version`. No host Maven or JDK is required.
2. For a small evaluation start with two CPUs, roughly 4–6 GiB memory and ample disk for builds, logs, PostgreSQL, uploads and backup staging. These are sizing estimates. Avoid running the compiler concurrently with a busy service on a small host. The main release build has no forced architecture. Verify all base images on your target before rollout. The demo MinIO overlay is AMD64 only.
3. Reserve a hostname and point DNS to this VM. Check both A and AAAA records. Allow inbound TCP 80 and 443 through the provider firewall and host, restrict SSH to operators and deny other public ports. Permit required egress for DNS, time, ACME, registry, SMTP and object storage. Use persistent disks mounted before Docker starts.
4. Check out the exact reviewed revision. Generate settings once. Preserve the original file on upgrades.

```sh
sudo systemctl enable --now docker
umask 077
node ops/init.mjs prod
chmod 600 .env.prod
${EDITOR:-vi} .env.prod
```

Set `DMS_PUBLIC_ORIGIN` to the final HTTPS origin such as `https://files.example.org` without any path or trailing slash. Replace all placeholder addresses. Set the relay hostname, login, password and approved sender. Production enables authenticated STARTTLS with certificate verification, typically on 587. Verify sender DNS, outbound SMTP access and delivery before inviting users. The prod profile rejects HTTP origins. The loopback demo override is never appropriate here.

```sh
folio() { docker compose --env-file .env.prod -p folio-prod -f compose.release.yaml -f compose.https.yaml "$@"; }
folio config --quiet
folio up -d --build --wait --wait-timeout 240
folio ps
curl -fsS https://files.example.org/api/v1/auth/csrf -o /dev/null
```

Substitute the actual domain in curl. Keep the same project name and file order. Caddy requests and renews certificates, redirects HTTP and sends HSTS. The certificate and configuration volumes persist. Nginx serves the SPA and streams /api requests with buffering disabled. Only a local diagnostic web port is published alongside the gateway. PostgreSQL and Redis have no host ports. Backend and gateway health checks complement an external HTTPS check. Exercise registration, verification, refresh, upload, download, role denial and logout with a synthetic tenant. Verify automatic restart after a controlled host reboot before accepting traffic.

The release services use `unless-stopped`. Docker starts them again after daemon restart unless intentionally stopped. A stopped service needs `folio up -d --wait`. Unhealthy containers are not automatically restarted by Docker. Monitor dependency readiness after reboot. Use `folio stop` for maintenance. Spring allows 45 seconds per graceful phase within a 60-second container stop budget. Drain long transfers first. The local log driver rotates three 10 MB segments per service. Preserve audit data in PostgreSQL.

### Environment reference

| Settings | Use |
| --- | --- |
| DMS_DB_USER, DMS_DB_PASSWORD, DMS_MIGRATION_USER, DMS_MIGRATION_PASSWORD | Runtime and Flyway credentials. The initializer bootstraps PostgreSQL with the migration account. Changing the env file alone cannot rotate existing DB roles. Restrict access to both. |
| DMS_JWT_SIGNING_KEY, DMS_REDIS_PASSWORD, DMS_MANAGEMENT_TOKEN | Generated distinct secrets. Preserve across restarts. Management requests use the separate token internally. Redis is ephemeral with 160 MB maxmemory and no eviction. |
| DMS_PUBLIC_ORIGIN, DMS_MAIL_FROM, DMS_SMTP_HOST, DMS_SMTP_PORT, DMS_SMTP_USER, DMS_SMTP_PASSWORD | Canonical links, HTTPS site and delivery settings. |
| DMS_DB_POOL_SIZE, FOLIO_API_CPUS | 10 connections and 2 CPUs by default. JVM uses 50% max heap and assumes 2 active processors. Leave capacity for native buffers and temporary storage. |
| FOLIO_API_RAM, FOLIO_DB_RAM, FOLIO_REDIS_RAM, FOLIO_WEB_RAM, FOLIO_GATEWAY_RAM | Limits default to 1536m, 1g, 256m, 128m and 128m respectively. Size database shared memory, Redis ceiling and JVM settings together. |
| FOLIO_PORT, FOLIO_INBOX_PORT | Loopback HTTP diagnostic port and demo-only inbox. Generated defaults 18088 and 28088. |
| DMS_MAX_UPLOAD_SIZE, DMS_MAX_REQUEST_SIZE | 50MB and 51MB. Allow multipart overhead. Application ceiling 256MB. Nginx body ceiling 257m. API tmpfs is 384m. Allow two temporary copies per concurrent upload. Increase memory and tmpfs before raising limits. |
| DMS_STORAGE_QUOTA_BYTES, DMS_MIN_FREE_BYTES, DMS_TRASH_RETENTION_DAYS | 5368709120 logical bytes per tenant, 536870912 free local bytes and 30 days for new archives. See [charging](storage.md#storage-budgets). |
| DMS_STORAGE_CLEANUP_ENABLED | Defaults to true. The isolated recovery copy pauses storage jobs for inspection. Keep enabled during normal operation. |
| DMS_CLAMAV_HOST, DMS_CLAMAV_PORT | Blank disables scanning. Point to a private reachable clamd on 3310. Maintain signatures and match stream limits. Scanner failure blocks new writes. See [scanner setup](storage.md#optional-clamav-scanning). |
| DMS_STORAGE_PROVIDER, DMS_S3_ENABLED, DMS_S3_BUCKET, DMS_S3_ENDPOINT, DMS_S3_PATH_STYLE, AWS_REGION, AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY, AWS_SESSION_TOKEN | See configuration B. |

Use a managed secret source to render a private file or inject runtime variables. Never put secrets in Vite variables. The backup tool needs a matching private settings file. Its simple readers expect one literal unquoted key=value per line for generated keys and object credentials. Avoid shell sourcing secrets. Ensure Compose interpolation does not change literal values.

### Free-tier operation

For Oracle Cloud Ampere or another low-cost VM check [current allowances, capacity and reclamation rules](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm) first. Check instance architecture, public IP, boot and data disks, snapshots, requests, network egress and mail charges individually. Create budget notifications. Do not assume eligibility or zero cost. Back up outside the host. Restrict who can register during public demonstrations. A shared proxy can exhaust peer-based login or registration limits. The application intentionally ignores forwarded IPs. Plan trusted ingress and abuse controls before broad public use.

For a 20 GiB document allowance, one possible conservative policy is four controlled tenants at 3 GiB each, leaving 8 GiB for transient usage. Set `DMS_STORAGE_QUOTA_BYTES=3221225472` and a substantial local floor. Account separately for database growth, images and backup staging. The app allows creating organizations, so this is no global cap. Alert on aggregate consumption and pause ingress before exhausting capacity. Avoid colocating a local object store with the same local files merely to save disk.

## B. External private storage

Keep the local volume even when adding S3. Set `DMS_STORAGE_PROVIDER=S3` and `DMS_S3_ENABLED=true` in the production file, then rerun `folio up -d --wait`. All providers use a private pre-created bucket with object read, create and delete permissions. The Java SDK uses its credential provider chain. Prefer an instance role where supported. Otherwise inject the access key pair and optional session token. Never enable public access. The optional compose.aws.yaml overlay requires a bucket and region and selects S3 by default. The base file alone accepts all listed settings.

| Target | DMS_S3_ENDPOINT | AWS_REGION | DMS_S3_PATH_STYLE | Verification |
| --- | --- | --- | --- | --- |
| MinIO | Trusted private HTTPS service URL without bucket | Actual configured region | true | Local HTTP AMD64 demo, integration and recovery exercised. External TLS untested. |
| AWS S3 | Leave empty | Bucket region | false | Documented only. Enable Block Public Access. |
| Cloudflare R2 | `https://<ACCOUNT_ID>.r2.cloudflarestorage.com` | auto | true | Documented only. See [R2 setup](r2.md). |

To resume local writes set the default back to LOCAL while keeping S3 enabled, credentials valid and bucket unchanged. The database records LOCAL or S3 plus key for each payload. A single S3 configuration represents all existing S3 references. Never repoint a populated S3 adapter at a different bucket or provider. Test a fresh upload, a historical version and an old local file after any change. There is no automatic migration.

## C. Separate Vercel frontend

Treat this as an unverified option for small-file evaluation. Prefer A for large transfers. Build frontend with Node 24, `npm ci`, `npm run build` and output `dist`. Configure the project root as frontend. Set the backend public origin to the browser-facing HTTPS domain for account links. Give the backend gateway its own TLS hostname using a Compose override for gateway.environment.DMS_PUBLIC_ORIGIN. Ensure the two hosts cannot form a proxy loop. Serve the backend through the same private-services arrangement.

Use [external rewrites](https://vercel.com/docs/routing/rewrites) before SPA fallback. Example settings in the hosting project, with the actual backend hostname substituted, follow.

```json
{
  "rewrites": [
    { "source": "/api/:path*", "destination": "https://api.example.org/api/:path*" },
    { "source": "/(.*)", "destination": "/index.html" }
  ]
}
```

Keep the browser on relative /api paths. Preserve Authorization, Cookie, all Set-Cookie headers, CSRF headers, content disposition, status and no-store. Maintain host-only Secure HttpOnly Strict cookies. Never cache API paths or log tokens. Replicate the Nginx response headers on the static host. Check direct SPA links, CSRF, refresh across tabs and logout. Validate actual multipart size limits, proxy timeout, buffering, cancellation and download streaming on the selected plan against [hosting limits](https://vercel.com/docs/limits). A proxy timeout or buffering can interrupt large uploads or delay downloads. Do not route binary traffic through a function or bypass the API with a public bucket.

## Upgrade and rollback

1. Identify the running project, images, settings, role names, providers and mounted volumes. Preserve the original secrets. Stop traffic and take a verified [coordinated backup](backup.md). Older development stacks need their own matching pg_dump and storage snapshot. The release backup script requires the release layout and V10+ content schema.
2. Test on an isolated copy first. Verify PostgreSQL 18 and pg_trgm availability, migration privileges, disk space and object access. Do not reuse data directories across PostgreSQL major versions. Stop all old writers before migration. Use the same Compose project and volume names. For a previous development stack, keep its documented commands or restore a copy into a separate release project. Changing the project name starts empty volumes.
3. Build the reviewed revision, then run `folio up -d --build --wait --wait-timeout 240`. Flyway applies through V13. Check migration history and health, then smoke test old documents, history, sharing, uploads and restore. Monitor failed jobs before reopening traffic. The default quota may block writes in already large tenants. Configure overrides before reopening.
4. On failure keep writes stopped. Preserve failed state for diagnosis. Restore matching code, settings, DB and objects into fresh isolated volumes. Verify them before switching traffic. Never run an older writer on upgraded tables, edit applied SQL or use `down -v` on a live project.

## Troubleshooting

- **Unhealthy startup or 502** — use `folio ps`, `folio logs --tail=80 backend` privately and check mounts, role credentials, origin and Flyway state. Never post resolved settings or raw logs. Check DNS, public firewall, time and Caddy certificate storage. A green gateway check tests its local admin API only.
- **Mail or login** — verify relay authentication and TLS, public origin, cookie domain and time. Check Redis health and shared peer limits. Redis loss can block login and transfers. Restarting resets ephemeral counters.
- **Storage** — check `df -h`, inode use, `docker system df`, volume ownership by UID 10001, API tmpfs, provider reachability and the [usage report](storage.md#storage-budgets). A 507 indicates logical capacity. A 503 can mean scanner, provider, dependency or volume failure. A 413 may originate at either proxy or API.
- **Operator metrics** — query from inside the backend. Substitute `folio.storage.errors`, `folio.jobs.retry` or `hikaricp.connections.active` for the metric below. Some meters appear only after use. Monitor elapsed time since last validated backup and alert on recurring jobs past due.

```sh
folio exec -T backend sh -ec 'printf "X-Management-Token: %s\n" "$DMS_MANAGEMENT_TOKEN" | curl -fs -H @- http://127.0.0.1:8080/actuator/metrics/folio.storage.usable.bytes'
```
