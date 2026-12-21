# Document storage and deployment

Start PostgreSQL and Redis using the [repository setup](../README.md). The same document API accepts either storage provider. Each upload records its provider and generated object key in PostgreSQL. Changing the deployment default routes new uploads to the new provider. Keep existing providers enabled, with the same filesystem root or S3 bucket, until their files have been handled separately.

## Local filesystem

The defaults are DMS_STORAGE_PROVIDER=LOCAL and DMS_LOCAL_STORAGE_ENABLED=true. Set DMS_LOCAL_STORAGE_DIRECTORY to a service-owned directory on local SSD, HDD, or an already mounted NAS. Give the service account access to the real directory and ensure untrusted OS users cannot modify the directory or its ancestors. Local object names are generated UUIDs. The adapter rejects symbolic links, redirects through linked ancestors, and non-regular files. Obtain a shared volume visible at the same path if deploying multiple application replicas with local storage.

To run the API with a named Docker volume, package the backend JAR from the backend directory and start the following from the repository root with the credentials from local setup. The development overlay publishes the API on loopback port 8080 and mounts document-files at /var/lib/dms. Run Vite on the host as usual.

```powershell
docker compose -f compose.yaml -f compose.backend.yaml up -d --build backend mailpit
```

## MinIO development deployment

Set DMS_MINIO_USER and DMS_MINIO_PASSWORD to locally generated values and export them into the shell. The MinIO overlay builds a development-only linux/amd64 image from a checksum-pinned upstream release and binds the S3 API to loopback port 9000. Create a private bucket with a compatible S3 CLI or API. The example below uses AWS CLI. The development root credentials are used only to provision and test the local service. [Upstream MinIO release](https://github.com/minio/minio/releases/tag/RELEASE.2025-09-07T16-13-09Z)

```powershell
docker compose -f compose.yaml -f compose.minio.yaml up -d --build --wait minio
$env:AWS_ACCESS_KEY_ID = $env:DMS_MINIO_USER
$env:AWS_SECRET_ACCESS_KEY = $env:DMS_MINIO_PASSWORD
$env:AWS_REGION = 'us-east-1'
$env:DMS_S3_BUCKET = 'dms-private'
aws --endpoint-url http://127.0.0.1:9000 s3api create-bucket --bucket $env:DMS_S3_BUCKET
$env:DMS_STORAGE_PROVIDER = 'S3'
$env:DMS_S3_ENABLED = 'true'
$env:DMS_S3_PATH_STYLE = 'true'
$env:DMS_S3_ENDPOINT = 'http://minio:9000'
docker compose -f compose.yaml -f compose.minio.yaml -f compose.backend.yaml up -d --build backend
```

For the backend running on the host, use DMS_S3_ENDPOINT=http://127.0.0.1:9000 instead. The HTTP integration suite creates a missing bucket only in the test setup. Use a disposable MinIO instance if running that suite.

## AWS S3 configuration

Set DMS_STORAGE_PROVIDER=S3, DMS_S3_ENABLED=true, DMS_S3_BUCKET, and AWS_REGION. Leave DMS_S3_ENDPOINT unset and path-style access disabled for standard AWS endpoints. Provision the bucket separately with Block Public Access and narrowly scoped object read, write, and delete permissions. The SDK uses the default credentials chain, which supports workload roles, temporary credentials, and AWS_ACCESS_KEY_ID / AWS_SECRET_ACCESS_KEY / AWS_SESSION_TOKEN. For versioned buckets, configure lifecycle retention separately because a normal delete may leave historical versions. Sprint 3 verifies MinIO. AWS S3 configuration is documented for deployment. [AWS SDK credentials chain](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/credentials-chain.html) · [AWS SDK endpoint settings](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/endpoint-config.html)

## Recovery and limits

- Uploads are staged on disk and validated before storage. The default cap is 50 MiB per file and 51 MiB per multipart request. Configure DMS_MAX_UPLOAD_SIZE and DMS_MAX_REQUEST_SIZE together and provision private writable staging space. Allowed types are PDF, PNG, JPEG and UTF-8 plain text. Signature and encoding checks always run. Configure the optional scanner below to add a clean-verdict requirement.
- Archived documents retain every published version until purge. After the deadline, recovery is denied even while the worker is offline. The worker queues up to ten due archives and processes up to ten storage deletions per cycle (30 seconds by default). Keep every historical provider available. Failed deletes retry after five minutes. Provider delete markers, backups and snapshots can retain bytes outside the application. Configure separate retention there. PostgreSQL tracks uploads and pending cleanup of failed reservations. The cleanup worker retries failed deletes and removes expired upload reservations. Recovery uses stored provider and key values. Leave DMS_STORAGE_CLEANUP_ENABLED enabled for normal operation. Neither provider is searched for arbitrary untracked files. A process crash can leave servlet or application temporary files that should be handled by the host's temporary-file retention policy.
- Downloads use authenticated attachments. Supporting browsers can stream directly to a chosen file. Other browsers use a bounded Blob fallback. The stored SHA-256 is computed during ingestion and downloads check object length. Version restore reads and verifies both length and SHA-256 before publication. A failing check leaves the existing head and links intact. Investigate the provider and recover damaged objects from a trusted paired backup. At-rest checksum scrubbing and automatic storage migration are future work.

See the [API contract](api-contracts.md#sprint-3-folders-and-documents) and [architecture](architecture.md#document-lifecycle).

## Optional ClamAV scanning

Default local development leaves `DMS_CLAMAV_HOST` empty. To require scanning, provision an operator-controlled clamd, keep definitions current, and set `DMS_CLAMAV_HOST` to its private hostname reachable from the backend and `DMS_CLAMAV_PORT` to its TCP port (default 3310). Recreate the backend with the Compose commands in the [workspace guide](frontend.md#start-on-windows). No daemon or public scanner port is included. This protocol sends file bytes without built-in encryption or authentication. Use an isolated trusted network or authenticated encrypted tunnel, restrict inbound access, prevent content logging and never use a public endpoint.

Set StreamMaxLength, MaxFileSize and MaxScanSize for the permitted uploads and expanded content. Enable alerts for limits exceeded and validate the scanner's behavior on oversized, encrypted and complex files. Provision CPU and memory limits separately. See the [clamd protocol](https://docs.clamav.net/manual/Usage/ClamdProtocol.html).

For new documents and versions, the bounded private staging file serves as quarantine. After validation the backend sends framed INSTREAM chunks. Only a complete clean reply proceeds to reserve a database row or write to local or S3 storage. A detection returns 422. Invalid replies, failed connections, timeouts and saturated capacity return 503. The adapter allows four concurrent scans per backend, a 3-second connect timeout, 15-second read timeout and scheduled socket closure after 30 seconds. DNS resolution depends on host settings. Temporary files are cleaned on request exit with host cleanup needed for crashes. There is no durable scan queue, automatic retry or retrospective scan of previous files.

## Physical content maintenance

Every successful upload or new version publishes a PENDING physical reference in the same transaction. The reference belongs to one payload row, independent of how many restore revisions point to that row. Archival preserves references. Permanent deletion releases each once on the transition to DELETED. Unpublished reservations use their original unique key for retryable cleanup.

1. Workers lock a due pending row and the corresponding payload with SKIP LOCKED. The first payload becomes CANONICAL. A simultaneous first promotion that loses the unique-index race rolls back and retries on a later tick.
2. For a matching organization, provider, SHA-256 and length, the worker records a five-minute retry deadline on the candidate and commits before streaming the canonical bytes for length and digest verification. If verification fails or the process exits, the independent copy remains readable and another worker can retry after that deadline. Repair persistent corruption from a paired backup.
3. After verification, a new transaction locks the pending document and reference and checks that the same target is still canonical. It abandons a stale comparison if either has changed. Otherwise it increments the canonical reference count, redirects the logical payload and retires the duplicate with zero references. A one-minute grace period gives readers time to open the previous location. A racing version restore can see a changed snapshot and require a retry.
4. Last-reference release on purge schedules retirement immediately. A worker locks due RETIRED rows, requires zero references and no referencing document, deletes idempotently and commits a DELETED tombstone. A crash after provider deletion can repeat the delete. Storage unavailability reschedules work in five minutes. Unexpected database failures roll back and retry next cycle.

The maintenance loop runs every `DMS_STORAGE_MAINTENANCE_INTERVAL` (default PT5S after completion). It revokes up to 100 expired active links and clears their password hashes, retires up to 100 objects and processes up to 100 pending payloads. Link resolution enforces expiry at query time even with the worker offline. Retention and reservation cleanup run every `DMS_STORAGE_CLEANUP_INTERVAL` (PT30S). `DMS_STORAGE_CLEANUP_ENABLED=false` disables both loops. Leave at least one worker enabled. Due rows, retries, free space and backup consistency need monitoring. Example operator query:

```sql
SELECT state, count(*), min(due_at) AS oldest_due
FROM dms.stored_content WHERE state IN ('PENDING','RETIRED') GROUP BY state;
```

Plan capacity for the full ingress volume and delayed cleanup. Deduplication saves retained bytes after convergence. It still incurs full transfer, temporary disk and provider writes plus verification reads. Provider deletes still occupy a database connection and row locks. Digest verification runs outside the transaction. A slow provider can delay later work. DELETED tombstones remain. S3 versioning or backup retention may preserve prior bytes after a successful delete. There is no cross-provider merge or untracked bucket scan.

## Storage budgets

One logical charge covers one uploaded payload, including every uploaded version and every archived payload. A restore revision reuses a payload and consumes no additional budget. Two identical uploads consume two charges even after consolidation. This keeps capacity independent of content equality. Pending reservations and deleting rows retain their charges until cleanup. Retention does not release space immediately.

V13 adds an operator override on each organization. NULL inherits `DMS_STORAGE_QUOTA_BYTES` (5 GiB in release Compose, unlimited in standalone Java). Zero explicitly permits unlimited usage. Negative values are invalid. To change an override, use a privileged psql session, supply the verified tenant UUID and check exactly one row was updated.

```sql
UPDATE dms.organizations SET storage_quota_bytes = 1073741824 WHERE id = :'tenant'::uuid;
```

Reducing a cap blocks new writes over the cap. It never purges existing content. Documents.upload stages and scans before taking the organization write lock, then checks replay, local capacity, budget and reservation together. The budget sum is proportional to tenant payload count. No mutable counter needs reconciliation. A missing or full local volume can return 503. The free-space test is an estimate taken before reservation. Concurrent tenants can use that space. Leave headroom for the servlet temporary file and staging copy, filesystem overhead, delayed retirements and backups.

Run the aggregate report from the repository root as the deployment operator.

```sh
docker compose --env-file .env.prod -p folio-prod -f compose.release.yaml exec -T postgres sh -ec 'psql -U "$POSTGRES_USER" -d dms' < ops/storage.sql
```

Compare published bytes plus reserved bytes against the effective budget. Physical bytes describe PENDING and CANONICAL payloads plus a separate retiring column. They exclude partial writes, provider-side versions, untracked objects and disk overhead. Check provider billing and disk directly as well. Never expose operator totals through tenant APIs. Watch `folio.storage.usable.bytes`, transfer failures and overdue jobs. Keep the default 512 MiB free-space floor or increase it for shared disks. The direct Java default floor is zero. S3 availability requires a separate provider check.

Uploads reserve for 15 minutes. Leave scheduled cleanup enabled after restarts. Check for stale UPLOADING and DELETING rows and repeated storage errors. Correct capacity, mounts and provider access before retrying. Avoid manual row deletion or adjusting reference counts. See [deployment](deployment.md) for resource settings.
