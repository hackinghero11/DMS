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
- Downloads use authenticated attachments. Supporting browsers can stream directly to a chosen file. Other browsers use a bounded Blob fallback. The stored SHA-256 is computed during ingestion and downloads check object length. At-rest checksum scrubbing and automatic storage migration are future work.

See the [API contract](api-contracts.md#sprint-3-folders-and-documents) and [architecture](architecture.md#document-lifecycle).

## Optional ClamAV scanning

Default local development leaves `DMS_CLAMAV_HOST` empty. To require scanning, provision an operator-controlled clamd, keep definitions current, and set `DMS_CLAMAV_HOST` to its private hostname reachable from the backend and `DMS_CLAMAV_PORT` to its TCP port (default 3310). Recreate the backend with the Compose commands in the [workspace guide](frontend.md#start-on-windows). No daemon or public scanner port is included. This protocol sends file bytes without built-in encryption or authentication. Use an isolated trusted network or authenticated encrypted tunnel, restrict inbound access, prevent content logging and never use a public endpoint.

Set StreamMaxLength, MaxFileSize and MaxScanSize for the permitted uploads and expanded content. Enable alerts for limits exceeded and validate the scanner's behavior on oversized, encrypted and complex files. Provision CPU and memory limits separately. See the [clamd protocol](https://docs.clamav.net/manual/Usage/ClamdProtocol.html).

For new documents and versions, the bounded private staging file serves as quarantine. After validation the backend sends framed INSTREAM chunks. Only a complete clean reply proceeds to reserve a database row or write to local or S3 storage. A detection returns 422. Invalid replies, failed connections, timeouts and saturated capacity return 503. The adapter allows four concurrent scans per backend, a 3-second connect timeout, 15-second read timeout and scheduled socket closure after 30 seconds. DNS resolution depends on host settings. Temporary files are cleaned on request exit with host cleanup needed for crashes. There is no durable scan queue, automatic retry or retrospective scan of previous files.
