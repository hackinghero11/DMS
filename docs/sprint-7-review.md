# Sprint 7 independent review

20 December 2026. Scope covered the working tree including the earlier Sprint 6 review, Flyway V1–V11, deployment configuration, Spring Security, organization and document services, both storage adapters, the React sharing-policy and document clients, and regression and performance tests. This is a code review with isolated verification on synthetic data. It does not certify production security.

## Findings

### High — Redis waits delayed membership and permission revocation

**Affected code.** Organizations.displayPolicy, OrganizationStore and PostgresOrganizations. The class-level transaction retained FOR SHARE on the organization across Redis GET and SET calls. Every organization write needs an incompatible lock. Slow Redis could delay removal of access and consume pool connections during the wait. No privilege bypass was demonstrated.

**Reproduction.** sprint7RedisWaitDoesNotBlockMembershipRevocation pauses the Redis adapter. A second transaction attempting to lock the organization returned PostgreSQL 55P03 before the fix. This tests actual database lock availability without assuming a network latency.

**Remediation.** Suspend transactions on the display-only path. Check enabled account, active membership and catalog revision in fresh snapshots before and after Redis access. Reject a removed member and perform a fresh member-scoped policy read on revision change. The test now completes the removal during the pause and the pending response returns 404. sprint7PolicyChangedDuringCacheHitUsesFreshValue changes policy during a hit and checks the new value. Link issuance and redemption still read authoritative SQL.

### Medium — Background verification held document and object locks during storage I/O

**Affected code.** DocumentStorage.maintain, compact and PostgresContent. The same transaction selected the pending document and both physical references for update and streamed a potential replacement. A slow canonical read could delay purge or edits. A writer waiting on that document while holding the tenant lock could in turn delay other tenant operations.

**Reproduction.** sprint7StorageReadDoesNotLockPendingPurge blocks the local adapter before reading a canonical file. A separate transaction received 55P03 on the pending document. The corrected test acquires both document and physical row locks and queues deletion before letting verification finish. It verifies the surviving reference and bytes.

**Remediation.** Reserve the candidate using its existing five-minute due time and commit. Read and hash outside the database transaction. Lock and recheck the pending payload, eligible status and exact canonical target before any reference transfer. Expired reservations can lead to repeated verification, but stale comparisons cannot increment counts twice. Increment the merge metric after commit. A damaged-canonical regression also checks the retry counter and recovery after the last damaged reference is released.

### Medium — Shared metadata could rewrite historical payload identity

**Affected code.** V10, dms.stored_content and dms.documents. The runtime role can update rows, and ON UPDATE CASCADE propagated edits to fields intended to be immutable. The provider-routing test even relied on that behavior. The issue requires database write access or defective persistence code. No HTTP edit route was found.

**Reproduction.** sprint7PhysicalIdentityCannotRewriteTwoPublishedPayloads changed the size on a shared test row. PostgreSQL accepted the change and both 12-byte payloads reported 13 bytes. The disposable fixture was corrected before applying the new migration.

**Remediation.** V12 rejects changes to physical identity and immutable reservation metadata with SQLSTATE 23514. Storage state, retry times, counts, ordinary names and validated content redirects can still change. The routing test now writes using the alternate provider and switches the application default back. The populated upgrade test checks that checksum and reservation-key updates are denied. Keep paired backups and investigate any pre-existing inconsistencies. Triggers cannot establish the integrity of historical bytes or protect against an operator disabling them.

### Low — Incomplete k6 runs could appear successful

**Affected code.** performance/workload.js. The threshold only observed completed validations. An exception before the next observation could leave the error rate at zero. A local offline control recorded one successful observation and raised an exception. The old script exited 0 with just one operation.

**Remediation.** Require 1,332 completed measurements, zero HTTP failures and zero invalid responses. The same offline control now exits 99. Adjust the count alongside future workload changes. The original recorded runs each reported 1,332 operations.

## Other review results

- Security and isolation. Verified the management route allowlist and independent credential check, session enforcement, tenant-scoped active grants, hidden ancestor projection, authorized page boundaries, version downloads and periodic stream checks. No new route returning provider keys, counts or checksums of unauthorized files was identified. Existing HTTP controls still apply across provider selection and consolidation.
- Layering and client behavior. HTTP adapters still use DTOs. Organization and document commands own their transaction boundaries. The display-policy UI consumes a boolean. Backend checks are independent of that flag. No frontend or public API changes were necessary.
- Consistency. Version numbering and grants remain serialized by organization writes. Pending and retired claims use SKIP LOCKED. Provider deletion is idempotent and requires zero references and no live reverse mapping. Tombstones, delayed retries and temporary duplicate space still need monitoring.
- Resource usage. Provider deletes and upload writes can still occupy database connections. Timers for opening files exclude subsequent transfer duration. A slow read can delay the other scheduled jobs in one process. Broad inheritance, offset pagination and the organization write lock remain scaling limits. The cache targets only a small display flag. Its cost benefit is unproven.
- Regression risk. Keep membership and revision changes transactional. Include grant-bearing trees, large unique files, sustained contention and slow providers in capacity tests before a production sizing decision. The controlled lock tests do not simulate a network partition or a whole-cluster crash.

## Verification and decision

**Ready for the next sprint after remediation.** I identified no critical findings. The four reproduced issues were fixed. All 50 local integration tests, the MinIO document suite and six Chromium workflows passed. The Linux storage tests covered the one Windows skip. The reviewed single-instance and two-instance k6 runs each completed 1,332 operations with zero observed errors. Storage and reverse-reference counts matched in both runs. This satisfies the Sprint 7 development criteria. It does not establish production capacity, independent failure-domain safety or a completed penetration test.

The [verification record](PROGRESS.md#sprint-7-independent-review) tracks all runs and the release decision.
