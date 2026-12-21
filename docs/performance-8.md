# Sprint 8 local performance report

Two experiments address different questions. Only the direct API replay uses the [Sprint 7 workload](performance.md). There was no external traffic, hosted VM, ClamAV daemon or remote storage in either run.

## Environment

Windows, Intel Core i7-13700HX, Docker Desktop x86_64 engine 29.9.2 with 24 logical CPUs and 16,608,346,112 bytes of RAM. Java 21 runtime, Flyway V13, local Docker volume, PostgreSQL 18.7, Redis 8.10.1, Hikari maximum 10, grafana/k6:1.4.2, local mail capture. Each row is one short closed-loop run. Percentiles below are HTTP duration in milliseconds, reported as **median / p95 / p99**. Throughput includes client work. Docker stats samples are observations and CPU can exceed 100% on multiple cores.

## Unchanged four-client workload

Rebuilt the host JAR and ran `performance/run.ps1` unchanged against a clean disposable folio-s7 project. Same 20 seeded documents, 1,000 unrelated folders, warmup, pagination, 64 KiB transfers and 400 iterations as Sprint 7. The development API is measured directly without the release CPU cap, reverse proxy or release default quota. V13 ran alongside idle test stacks. The original V12 measurement came from an earlier session.

| Operation | V12 review | V13 replay |
| --- | --- | --- |
| Listing | 6.73 / 16.40 / 26.51 | 7.70 / 15.58 / 28.91 |
| Filename | 6.82 / 13.87 / 17.20 | 7.81 / 15.46 / 19.84 |
| Metadata | 5.82 / 14.27 / 18.33 | 6.48 / 14.80 / 21.32 |
| Upload | 37.75 / 72.37 / 103.96 | 42.87 / 77.88 / 113.30 |
| Download | 12.97 / 26.57 / 39.35 | 14.51 / 25.24 / 41.79 |

V13 completed 1,332 operations at **386.17/s** versus V12 **429.14/s**, about 10% lower. Both runs had zero HTTP or response validation errors. Backend sample 529.22% CPU and 468.6 MiB, database 142.79% and 83.07 MiB. After convergence there were two physical files for 52 payload references. The harness verified the download. The direct metadata probe planned in 13.918 ms and executed in 1.092 ms with folder scans skipped. Multiple alternating runs on a quiet machine are needed to establish whether the change is reproducible.

Reproduce from PowerShell 7 at the repository root after building the JAR and generating private demo settings. Use only a fresh empty folio-s7 project. The harness inserts fixtures into its database.

```powershell
$env:DMS_BACKEND_PORT='18086'
$env:DMS_POSTGRES_PORT='46432'
$env:DMS_REDIS_PORT='47379'
$env:DMS_LOCAL_SMTP_PORT='41026'
$env:DMS_MAILBOX_PORT='48026'
docker compose --env-file .env.demo -p folio-s7 -f compose.yaml -f compose.backend.yaml up -d --build --wait
curl.exe --fail --silent --retry 40 --retry-all-errors --retry-delay 2 -o NUL http://127.0.0.1:18086/api/v1/auth/csrf
& .\performance\run.ps1
```

## Progressive inherited-access workload

Use a fresh [seeded local demo](demo.md) before enabling MinIO. Run `node performance/release.mjs` from the root once. The runner targets folio-rc8 only. It adds generated ten-level chains under the team-shared root via SQL, analyzes folders and sends ephemeral session data to k6 through stdin. Use a new fixture for repeats. No database reset occurs automatically.

The service uses the release container limits of two CPUs and 1536 MiB with 1 GiB database memory. Nginx serves requests over the private Docker network. Each worker executes 40 iterations of five peer reads through inherited READ access, an owner upload every tenth iteration and an exact-byte peer download every fourth. Reads cover folders, documents in the shared root, Survey filename search, INTERNAL classification and one metadata lookup. Uploads use the same 65,536 text bytes. Downloads use the restored 52-byte survey. The harness checks nonempty pages, identity, status, upload size, download content and exact operation count.

| Operation | 101 folders, 2 clients | 1,001 folders, 5 clients |
| --- | --- | --- |
| Folder list | 5.65 / 11.90 / 15.54 | 7.88 / 35.59 / 41.11 |
| File list | 7.90 / 19.08 / 25.16 | 12.62 / 40.33 / 48.02 |
| Filename | 9.21 / 11.59 / 14.65 | 8.80 / 30.33 / 36.95 |
| Classification | 8.99 / 10.96 / 13.05 | 9.32 / 35.73 / 40.17 |
| Metadata | 5.55 / 9.39 / 11.26 | 7.65 / 31.03 / 39.62 |
| Upload | 50.13 / 69.65 / 72.13 | 70.57 / 108.61 / 116.05 |
| Download | 13.82 / 27.57 / 32.59 | 18.04 / 57.78 / 67.90 |
| Completed and rate | 428 at 218.42/s | 1,070 at 351.29/s |
| HTTP and validation errors | 0 and 0 | 0 and 0 |
| API CPU and memory | 155.44%, 298.3 MiB | 198.32%, 302.6 MiB |
| DB CPU and memory | 64.00%, 87.88 MiB | 170.82%, 92.56 MiB |
| Active DB connections, six samples of ten | 2, 2, 2, 2, 1, 1 | 5, 5, 5, 5, 2, 2 |

### Storage and bottleneck investigation

The seed had five canonical objects, 179 bytes and six references. Seven seconds after the first stage the jobs had consolidated eight uploads into one additional canonical object. Six canonical objects totaled 65,715 bytes and 14 references, with 458,752 bytes awaiting deletion. After 20 further uploads the same six canonical objects held 34 references and 1,769,472 bytes awaited deletion. After the grace period and an additional 23-byte MinIO exercise, the tenant report showed **1,835,262 logical bytes and 65,738 live physical bytes**, no reservations and no retiring bytes. This intentionally duplicate-heavy corpus is unsuitable for predicting real savings.

Three later EXPLAIN ANALYZE BUFFERS probes for peer metadata in the larger tree expanded 1,001 rows in the recursive union. PostgreSQL scanned 1,001 folder rows on each of 11 recursive passes. Planning took 14.003–15.619 ms and execution 3.884–4.015 ms. The no-grant direct replay skipped both scans. These probes use SQL literals and do not measure JDBC prepared-plan reuse. Recheck hierarchy fanout and planning under representative data before changing access queries.

Larger-stage tail latencies rose while the API sample approached its CPU limit. The samples do not establish saturation or pool exhaustion. Folder count, concurrent clients, accumulated files and cache warmth changed together. A MinIO integration run competed for host resources. Only 8 and 20 uploads were timed. The short bursts cannot establish steady-state throughput, durability under host failure, large-file performance or a service level objective. The later disk-gauge lifetime and replay-order corrections were followed by the direct replay and functional tests. The two progressive stages were not repeated after those corrections.
