# Sprint 7 performance and operations report

20 December 2026. This is a short, local, closed-loop experiment. The comparison uses the working Sprint 6 review tree with schema V9 before any Sprint 7 application changes, then the Sprint 7 build with V11. The original tree included uncommitted review changes. A checkout of the older Sprint 6 commit alone is not that exact baseline.

## Environment and workload

- Windows host, Intel Core i7-13700HX, Docker Desktop engine 29.9.2 reporting 24 CPUs and 16,608,346,112 bytes of memory (15.47 GiB). Maven ran on host JDK 26 with release 21. The measured service ran in eclipse-temurin:21-jre-noble. PostgreSQL 18.7, Redis 8.10.1, grafana/k6:1.4.2, private local Docker volume, SMTP captured by Mailpit. No remote AWS, TLS ingress or ClamAV. One application instance, default 10 Hikari connections, stock transfer limits.
- Fresh disposable Compose project per measured build. One synthetic verified account and tenant, 1,000 owned root folders, 20 owned 64 KiB plain text uploads of identical bytes, no inherited ACL matches. Run ANALYZE and 20 warm-up cycles of metadata, list and search. The fixture marks only the generated account verified via SQL and seeds folders directly. Never run it on a deployment with real users.
- Four virtual users each perform 100 iterations with no sleep. All iterations list 10 rows at offset 5, search for report with limit 10, and retrieve the same document. Every 13th iteration uploads a different 64 KiB text payload common to all writers. Every fourth downloads and compares the seeded body. Both schedules start at zero. This produces 400 listings, 400 searches, 400 metadata reads, 32 uploads and 100 downloads, or 1,332 operations. Responses are checked for status and expected length, identity, page size or exact bytes. Only the k6 phase is timed.
- Latencies are k6 response durations in milliseconds (sending, waiting and receiving). Throughput counts the mixed operations per second including client work. The two error rates cover HTTP failures and invalid responses. CPU and memory usage below are short Docker stats observations. CPU can exceed 100% on multiple cores. These observations are neither peaks nor time-weighted averages.

## Results

| Operation | V9 original p50 / p95 / p99 ms | V9 replay p50 / p95 / p99 ms | V11 p50 / p95 / p99 ms |
| --- | --- | --- | --- |
| List | 7.42 / 17.46 / 30.10 | 13.53 / 28.86 / 48.14 | 12.41 / 26.31 / 43.34 |
| Filename search | 8.62 / 19.00 / 30.23 | 16.17 / 28.03 / 35.43 | 12.86 / 26.74 / 37.58 |
| Metadata | 6.47 / 12.80 / 17.87 | 11.61 / 22.54 / 28.76 | 10.95 / 22.61 / 34.41 |
| Upload | 43.01 / 94.53 / 123.81 | 75.92 / 169.14 / 182.48 | 66.23 / 120.79 / 184.25 |
| Download | 19.19 / 31.36 / 43.56 | 32.48 / 54.31 / 66.45 | 24.63 / 42.31 / 79.22 |

| Observation | V9 original | V9 replay | V11 |
| --- | --- | --- | --- |
| Mixed requests/s | 355.59 | 209.13 | 235.49 |
| HTTP failures / invalid responses | 0% / 0% | 0% / 0% | 0% / 0% |
| Backend CPU / MiB | 275.05% / 571.2 | 255.72–399.17% / 487.8–517.5 | 393.36–470.92% / 445–481.5 |
| PostgreSQL CPU / MiB | 177.44% / 83.8 | 180.48–196.29% / 77.15–78.25 | 134.12–143.29% / 77.88–82.43 |
| Paired samples | 1 | 3 | 3 |
| Logical documents / physical payloads | 52 / 52 | 52 / 52 | 52 / 2 |

The original measurement preceded the code changes. The same preserved V9 image (65797b94cdc5) was replayed on fresh volumes immediately before V11 (dde871514a57) because host timings had changed. Both baselines are shown. The large spread on identical code argues against interpreting a single difference as a general speedup. The back-to-back V11 run handled 12.6% more operations per second than the V9 replay. All five medians fell versus the replay, while metadata p95 was about flat and all p99s except listing rose. Backend CPU observations were higher. V11 throughput remained below the initial measurement.

After worker convergence the V11 run retained two 65,536-byte files for 52 independent documents versus 52 files in the V9 replay. Payload bytes fell from 3,407,872 to 131,072 (96.15%) in this deliberately repetitive dataset. This excludes metadata, temporary copies, tombstones and backups. Unique content will not see those savings.

## Two-worker consistency check

After the measured V11 run, a second backend joined the same database and file volume with `docker compose -p folio-s7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml run -d --no-deps --name folio-s7-worker backend`. Running the script again created a second organization with identical file contents. This was a consistency check on an already populated system, excluded from the latency comparison. Both schedulers were enabled. The test did not trace which instance claimed each job.

All 1,332 additional operations passed. Both tenants retained two canonical files each, with 104 total references and 100 zero-reference tombstones. The volume held four 65,536-byte files. The post-cleanup body check passed and the following operator query returned zero. Stop and remove the disposable worker before taking down the test project.

```sql
SELECT count(*) AS inconsistent_counts
FROM dms.stored_content c
WHERE c.refs <> (
    SELECT count(*) FROM dms.documents d
    WHERE d.organization_id=c.organization_id
      AND d.storage_provider=c.provider AND d.content_key=c.object_key
);
```

## Why these changes

1. The database probe in [run.ps1](../performance/run.ps1) runs EXPLAIN (ANALYZE, BUFFERS) on the id and filename projection of visible_documents for the selected tenant, actor and document. This isolates the authorization path, distinct from timing an entire API call. Original V9 planning/execution took 12.752/2.701 ms and replay took 17.564/3.461 ms. Both traversed 1,000 folders, taking 1.457 ms and 1.842 ms respectively in the recursive union. V11 measured 17.853/1.337 ms with zero recursive rows, 0.070 ms in the union and both folder scans marked never executed. Planning still dominates this standalone probe.
2. Within document searches and listings there was no JDBC loop fetching one record per item. There was repeated database work in the latest-version lateral lookup. For name or date order without MIME filtering, PostgresDocuments now computes a materialized authorized page with the existing lookahead and stable ID tie-breaker, then resolves the latest payload only for those rows. Size order and MIME filters still resolve payloads before pagination for correctness. Offset remains backward compatible and can be expensive at depth. No total-count query was added.
3. The common current download previously queried visibility twice for metadata and location. A single projection also checks the download bit. The tenant lock and initial membership test now share a statement. The second role check still runs after acquiring the lock. The full tree remains necessary for folder grants and mixed projections. Matching membership, revocation, classification and deadlines stay in PostgreSQL. No entitlement or document response cache is used.
4. Existing search and version indexes remain in place. New partial indexes support canonical uniqueness and the ordered pending-content and expired-link queues. Reverse content references support worker joins and the anti-join before deletion. Adding a broad folder index would not remove the baseline traversal of all 1,000 roots.
5. The default pool stays at 10. Four clients do not establish a need for a larger pool. DMS_DB_POOL_SIZE controls the per-instance maximum and checkout waits at most five seconds. Budget application replicas, operator and migration headroom against PostgreSQL max_connections. Monitor active, pending and timeout meters before tuning. A slow provider can hold job connections. Organization writes still queue behind one another.
6. Only display of the external-sharing flag uses Redis. V11 read the revision under a shared lock. The [Sprint 7 review](sprint-7-review.md) changed the display path to check membership and revision around Redis access without holding a tenant lock. Hits still avoid fetching the setting. This small flag is a conservative cache target. A Redis lookup may cost as much as the indexed SQL lookup. The benchmark does not exercise the policy endpoint or attribute throughput changes to caching.

## Reproduction

Use PowerShell 7 at the repository root, Docker Compose and private local credentials as described in the [README](../README.md). Reserve the disposable project name folio-s7. Keep the same benchmark files when comparing builds. Rebuild the JAR for each build. Use empty volumes for each run. The harness targets loopback and the specific Compose network and passes its short-lived JWT to k6 via stdin. Keep debug tracing off.

```powershell
Push-Location backend
.\mvnw.cmd -B -ntp package
Pop-Location
$env:DMS_POSTGRES_PORT='26432'
$env:DMS_REDIS_PORT='27379'
$env:DMS_MAILBOX_PORT='28026'
$env:DMS_LOCAL_SMTP_PORT='21026'
$env:DMS_BACKEND_PORT='18086'
$env:DMS_PUBLIC_ORIGIN='http://127.0.0.1:15176'
$env:DMS_STORAGE_PROVIDER='LOCAL'
$env:DMS_SMTP_HOST='mailpit'
$env:DMS_SMTP_PORT='1025'
$env:DMS_SMTP_TLS='false'
$env:DMS_SMTP_AUTH='false'
$env:DMS_CLAMAV_HOST=''
$env:DMS_MINIO_USER='foliotest'
$env:DMS_MINIO_PASSWORD=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(36))
$env:DMS_MINIO_PORT='29006'
docker compose -p folio-s7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml up -d --build --wait postgres redis mailpit backend minio
curl.exe --fail --silent --retry 40 --retry-all-errors --retry-delay 2 -o NUL http://127.0.0.1:18086/api/v1/auth/csrf
.\performance\run.ps1
```

For the adjacent baseline replay, I tagged the original test container image locally as `folio-s7-backend:before-v10`. If that tag is present, substitute the following command for the Compose startup line on a fresh disposable stack. Never start the old binary against a database upgraded to V10 or later.

```powershell
'{"services":{"backend":{"image":"folio-s7-backend:before-v10"}}}' | docker compose -p folio-s7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml -f - up -d --no-build --wait postgres redis mailpit backend minio
```

The reviewed harness requires exactly 1,332 measured operations, zero HTTP failures and zero invalid results. The script waits up to two minutes after timing for consolidation and the duplicate grace period, then prints logical and referenced counts and local file count. With only this synthetic fixture on the disposable stack, the cleanup command is `docker compose -p folio-s7 -f compose.yaml -f compose.backend.yaml -f compose.minio.yaml down --volumes`. This destroys that project's data.

## Operational checks and limits

See [operator API](api-contracts.md#sprint-7-operations) and [worker monitoring](storage.md#physical-content-maintenance). Actuator includes HTTP, JVM and pool meters. Inspect `folio.storage.duration` by operation and provider, `folio.storage.errors`, `folio.content.merges`, `folio.jobs.retry` and `folio.cache.requests` by result. Open measures stream acquisition, excluding transfer and late stream errors. Counters describe attempts in a running process and are not a durable ledger. Use database state to confirm committed consolidation.

Each short run is sensitive to JIT, host activity, random IDs, Docker scheduling and cleanup timing. Upload p99 in particular has only 32 samples. No soak, saturation, deep offset, large file, broad inherited ACL, fault-injection cluster or WAN benchmark was performed. Repeat with production distributions, multiple runs, time-series resource samples and queue-age monitoring before sizing infrastructure.

## Review verification on V12

The [independent review](sprint-7-review.md) changed the locking boundaries, protected physical metadata and strengthened the pass criteria. A fresh folio-s7 database applied all 12 migrations. The reviewed Java 21 image (114b1681e84a) ran the same four-client, 1,332-operation workload using local storage. Both HTTP and validation error rates were zero. Mixed throughput was 429.14 operations/s. The single paired Docker observation was 521.83% CPU and 486.5 MiB for the service, 128.65% CPU and 77.21 MiB for PostgreSQL. The SQL probe planned in 14.061 ms and executed in 0.963 ms with both folder scans skipped. This separate run had no simultaneous baseline. Host variability precludes attributing the differences to the fixes.

| Request | p50 ms | p95 ms | p99 ms |
| --- | ---: | ---: | ---: |
| List | 6.73 | 16.40 | 26.51 |
| Search | 6.82 | 13.87 | 17.20 |
| Metadata | 5.82 | 14.27 | 18.33 |
| Upload | 37.75 | 72.37 | 103.96 |
| Download | 12.97 | 26.57 | 39.35 |

After the grace period the volume contained exactly two 65,536-byte files, PostgreSQL counted 52 live references and 50 deleted tombstones, and a download still matched the seeded bytes. The reverse-reference mismatch query returned zero.

Repeating the workload in a second tenant with a second scheduler online completed all 1,332 requests without errors. The volume contained four files for 104 references. After 100 duplicate retirements there were zero reverse-reference mismatches. Both applications used one shared local volume. This checks the final storage invariant and does not measure load balancing or prove a particular distribution of worker claims.
