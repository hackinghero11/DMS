# Sprint 8 independent engineering review

Reviewed the working tree against d298135, including untracked release configuration and tools. The sprint was still uncommitted. This is a source review and functional verification using isolated data. No external deployment, penetration test or dedicated vulnerability assessment was performed.

## Findings and resolutions

### High · Recovery copies shared source credentials and session authority

**Code** — `ops/recovery.mjs` restore, `JwtAccessTokens`, `SecurityConfiguration` and `Sessions`. The original restore copied the JWT signing key, management token and service passwords and left sessions and consumable links active. The first isolated copy had the same signing key and two live sessions before anyone signed into it. A session check against a snapshot cannot see subsequent source revocations. Reusing these credentials unnecessarily joins two trust boundaries.

**Remediation** — keep only the role names required by pg_restore. Generate independent infrastructure passwords, operator token and signing key for every drill. In a single transaction in the recovered database, revoke sessions, clear account links and queued mail, close invitations and revoke sharing links before application startup. Preserve document ownership, durable grants, history and the encrypted original. Keep the copy private because user passwords still work. Exercise fresh canary logins separately from checking restored session state.

**Verification** — the repaired local and mixed restores both had zero live sessions, account links, sharing links and open invitations before canary login. The mixed fixture included pending account mail, an invitation and a sharing link. The original retained them. Independent role secrets were checked without printing values. Fresh logins, inherited reads, history, search and content checks succeeded.

### High · A valid encrypted archive could contain another deployment's settings

**Code** — `ops/recovery.mjs` save and objectCopy. The tool checked a container name and volume but copied the supplied file without binding it to the writer. It also read S3 settings a second time from the caller's path. A backup using a deliberately different runtime role completed and passed archive validation. Authentication of the archive cannot determine whether its roles or provider match the database. A mismatch can prevent grant restoration or select the wrong storage.

**Remediation** — verify the captured settings against the writer and database before downtime. Check the database target, role names, credentials, management token, origin and object-store location. Require explicit remote backup credentials while allowing scoped credentials separate from Java's. Read the captured settings for the transfer. Stop and restart by container ID and check that its identity and start time remain unchanged through the snapshot. Continue fencing external writers operationally.

**Verification** — repeating the wrong-role exercise failed before shutdown, left the start time unchanged and produced no archive. Regression tests cover missing settings, role syntax, wrong endpoints, buckets, regions, missing credentials and independent drill configuration. Valid local and mixed recovery and wrong-setting refusal are separate from the archive structure check. Repeat full drills regularly.

### Medium · Retention could remove restored content during inspection

**Code** — `compose.release.yaml`, `ops/recovery.mjs` and `DocumentStorage.reconcile/maintain`. Both scheduled storage loops default to enabled. The release stack had no switch to pause them in the recovered API. An old archive can already contain overdue trash, so starting a verification instance can change the very data being verified.

**Remediation and verification** — pass the existing cleanup setting through Compose, default true, and set false only in the generated drill. Five overdue synthetic archives were present before backup and still present in the running recovered copy. The production-profile smoke check confirmed cleanup remains enabled. Keep the immutable backup as the source for a live recovery. Never promote the rehearsal directly.

### Low · Invisible storage totals triggered repeated aggregate queries

**Code** — `frontend/src/documents.tsx` Explorer invoked useResource unconditionally, but rendered the storage note only on the unfiltered My files root. Each remount and revision requested an owner aggregate via Documents.usage and PostgresDocuments.ownedBytes. The browser test recorded six requests across navigation and edits, including a root refresh in the original measurement window.

**Remediation and verification** — mount StorageNote only when displayed. Keep usage failure independent of the document listing. Synchronize the browser assertion with the completed root refresh. The final test observed zero nested requests, then confirmed the correct byte count when returning to root. No access decision moved to the client.

## Other reviewed behavior

- **Architecture and scope** — the controller maps the authenticated identity into the document scope. The transactional application service checks live membership and the repository uses bound organization and actor parameters. The owner aggregate counts payload rows through EXISTS, so an editor's version belongs to its root owner, and a restored revision does not double-charge. No schema or REST change was necessary for this review.
- **Transactions and races** — the quota test and reservation execute under the organization write lock. Reservations remain charged during I/O and deletion. Concurrent requests for the last slot produce one 201 and one 507. A shared editor's exact version retry at capacity succeeds. New bytes are denied, and a retry after revocation is denied before replay. A second organization remains independent. The disk estimate is taken outside the lock and cannot reserve global free space.
- **Integrity and exceptions** — V13 preserves NULL inheritance and rejects negative budgets. The provider suites cover unavailable storage, quarantine, stale authorization, cleanup and deduplication. Temporary copies need disk space, and a process killed during backup can leave a stopped writer or plaintext staging directory. Inspect both after interruption. The backup helper supports the documented single-writer layout only.
- **Performance and operations** — remaining budget and usage sums scale with payload count. The browser check measures request count. No new throughput or load claim is made. The [earlier measurement](performance-8.md) remains subject to contention and replay variation. No architecture or index change was justified by this review.
- **Test limits** — browser tests use Chromium, including a mocked share-navigation case. Deployment checks used local Linux containers on AMD64, Mailpit and local MinIO. The remote provider matching tests use synthetic settings. They do not verify live provider behavior.

## Decision

No Critical finding. Both High findings, one Medium and one Low were corrected. The [verification log](PROGRESS.md#sprint-8-independent-review) supports moving to the next engineering sprint for controlled evaluation. The [public release gates](release.md#release-gates-and-roadmap) remain open.
