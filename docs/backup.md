# Coordinated backup and recovery

Use the repository revision that produced the running release. Run from its root on a trusted Docker host with Node 24, Compose v2 and tar. The script supports the standard release layout with one backend, a local named volume, PostgreSQL 18, the generated database roles and the V10+ content catalog. Other layouts require an adapted and rehearsed procedure.

## Before the window

- Schedule downtime. Drain requests, freeze configuration changes, stop external writers, prevent simultaneous deploys and automated restarts, and ensure only one backend and scheduler use these stores. Disable lifecycle rules that could remove live objects. The script checks a single release container and named mount. It cannot detect arbitrary external writers.
- Keep a copy of the exact commit, image identifiers, custom deployment files, DNS and firewall settings, external identity policies, SMTP credentials and encryption key escrow in an approved separate recovery store. The archive includes the supplied environment file, metadata and objects. Treat it as containing all credentials in that file. It excludes external provider policies, Redis cache, Caddy state and Docker images. Preserve certificate state separately or plan for reissuance.
- Keep the source env file accurate, with no shell overrides. Use the generated role names or simple unquoted identifiers of up to 63 ASCII characters beginning with a letter or underscore. Use only letters, digits, underscores, periods and hyphens after the first character. Before pausing the writer, the tool compares the role names, application database connection, database passwords, Redis password, signing key, management token and origin with the release configuration. For save-s3 it checks the bucket, endpoint and region. It allows separate scoped backup credentials. Check optional settings such as SMTP manually. This preflight cannot discover a second writer outside Compose. Store archives outside the source tree and document volume, on a protected disk. Use an encrypted private temporary filesystem. Plaintext settings, dump and object copies exist during processing. Budget at least three times the source size plus capacity for isolated restore. A killed process can leave private temporary files and a stopped writer. Check both before retry.
- One archive uses AES-256-GCM, a random 12-byte nonce and a 16-byte authentication tag. The tar must fit below 64 GiB minus 32 bytes. Object manifests are buffered with a 32 MiB command limit. For larger collections use coordinated snapshots or a tested streaming backup product. Test before reaching either limit.

## Create and validate

Generate a key once with `openssl rand -hex 32` redirected into a private secret store. Escrow a second copy separately. Losing this key loses the archive. Never log it or include it in the archived env file. Example Linux commands assume a private, already mounted backup destination and a key supplied as one line.

```sh
set -eu
umask 077
export FOLIO_BACKUP_KEY="$(cat /run/secrets/folio-backup-key)"
archive="/mnt/backup/folio-$(date -u +%Y%m%dT%H%M%SZ).folio.enc"
node ops/recovery.mjs save "$archive" folio-prod .env.prod
node ops/recovery.mjs validate "$archive"
sha256sum "$archive" > "$archive.sha256"
unset FOLIO_BACKUP_KEY
```

Use `save-s3` in place of `save` for any live S3 objects, including a mixed installation. Supply the matching bucket, endpoint, region and AWS access key pair, plus a valid session token if required, in the protected input settings. The CLI helper requires explicit credentials even if Java normally uses a role. Use temporary scoped read credentials where possible, provision new credentials at recovery and remember the supplied file is archived. For non-AWS endpoints ensure DMS_S3_ENDPOINT is set. External provider transfers remain unverified.

The backend stops while the helper validates SHA-256 for referenced local objects, dumps dms in pg_dump custom format and copies the local volume. S3 mode first copies and verifies referenced keys using a private AWS CLI container, one object at a time. Local mode refuses live S3 references. Only live S3 bytes are necessary for restore. Unpublished or retired remote keys, bucket history, tags and policies are outside this backup. The tool attempts to restart the original writer even on failure. Verify health and the ability to read existing files before resuming traffic. Never treat a partial file as a completed backup.

Validation authenticates the archive before extraction, lists the local tar and checks the pg_restore catalog. A full restore verifies referenced object hashes. Reject any failing archive and try the previous known-good generation. Transfer only encrypted archives and checksums to an approved off-host destination such as a restricted Google Drive folder. Store the key elsewhere. Verify checksums and archive authentication after transfer. Retain multiple generations under your retention and deletion policy. A nightly schedule allows up to one day of loss only if each backup succeeds. Measure recovery time with real-sized rehearsals.

## Isolated restore

Use a clean, private recovery machine with the matching source and free loopback ports 18089 and 28089. Do not share the host or expose the HTTP inbox. Only use trusted authenticated archives. With the key available and the archive path set as above, run the following.

```sh
node ops/recovery.mjs validate "$archive"
node ops/recovery.mjs restore "$archive"
```

Restore generates a new random folio-dr project, separate settings and volumes. It refuses populated application schemas, restores PostgreSQL in a single transaction and checks referenced local bytes. S3 archives restore to a **new local AMD64 MinIO** bucket and check the recovered files before upload. Live provider credentials and SMTP are excluded from the restored application settings. The drill retains database role names and generates independent role passwords, Redis, management and JWT secrets. Before the API starts, a transaction in the isolated database revokes copied sessions and sharing links, closes open invitations and clears verification, reset and queued account mail state. Sign in again using a controlled canary account. Existing password hashes, documents, grants and audit data remain sensitive. Use a separate browser profile on a private host. Cookies can be shared across loopback ports.

The drill pauses retention, reservation cleanup, compaction and link cleanup with `DMS_STORAGE_CLEANUP_ENABLED=false` so overdue objects survive inspection. Do not use a drill for new production writes. Preserve the original archive separately. The drill is intentionally a sanitized copy. Never promote its settings or database directly to production.

Inspect the reported project with `docker compose ls`. Open [recovery Folio](http://127.0.0.1:18089) and sign in with a prearranged synthetic canary. Verify history bytes, current checksums, inherited access, expected denials, audit rows and search. Compare [aggregate counts](storage.md#storage-budgets) with the backup checkpoint, before enabling cleanup. Confirm no mail went outside [the local inbox](http://127.0.0.1:28089). A failed restore is disposable. Preserve logs privately and correct the cause before retrying into another new project.

For configuration recovery, `node ops/recovery.mjs settings "$archive"` writes a new private .env.recovered-* file without overwriting a deployment. Review and rotate credentials before using it. Do not publish the recovery stack. For live cutover provision fresh isolated production volumes and private storage, restore the original authenticated dump and volume into a separate target with writers stopped, replicate the verified object keys into an empty approved bucket and verify all hashes again. Reapply production configuration and current secrets, invalidate affected sessions and links according to incident policy, test TLS and real mail, then switch routing with the old writer fenced. Remote failover and live cutover require separate rehearsal.

## Reproduce the synthetic drill

Start the [fresh demo](demo.md), including the seed. In PowerShell 7 generate a temporary exercise key and use a new archive path. Retain the key in a secure separate store for any backup you need later.

```powershell
$env:FOLIO_BACKUP_KEY = node -e "console.log(require('node:crypto').randomBytes(32).toString('hex'))"
New-Item -ItemType Directory -Force backups | Out-Null
node ops/recovery.mjs save backups/demo.folio.enc folio-rc8 .env.demo
node ops/recovery.mjs validate backups/demo.folio.enc
node ops/recovery.mjs restore backups/demo.folio.enc
node ops/demo.mjs verify
```

Check each exit status. The verify script uses the private demo sign-in file from the original seed and checks owner and peer login, inherited access, search, three versions and restored text. To free the recovery ports, replace the following variable with the printed recovery project only. The command preserves its volumes.

```powershell
$dr = 'folio-dr-<printed-suffix>'
docker compose --env-file ".env.$dr" -p $dr -f compose.release.yaml -f compose.demo.yaml down
```

Next complete the [MinIO exercise](demo.md#optional-local-object-store-exercise). With the same key set, run the following. Use the extra marker only for the local demo.

```powershell
(Get-Content .env.demo) + 'DMS_DEMO_BUCKET_INIT=true' | Set-Content .env.mix
node ops/recovery.mjs save-s3 backups/mixed.folio.enc folio-rc8 .env.mix
node ops/recovery.mjs validate backups/mixed.folio.enc
node ops/recovery.mjs restore backups/mixed.folio.enc
node ops/demo.mjs mixed
```

Mixed verification also downloads the new S3 document and compares its exact text. Include `-f compose.demo-minio.yaml` before `down` when stopping a mixed recovery project. Keep or securely dispose of all isolated copies and temporary settings according to policy. Never remove production volumes.
