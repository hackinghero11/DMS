# Folio threat model and security review

Reviewed the HTTP adapters, application transactions, authorization queries, V5 upgrade, storage paths and React explorer. This is a source review with automated integration checks. The security boundary is a trusted application and private data plane. Members, directory administrators, URL parameters and browsers may be hostile. The protected assets include file existence, ancestor names and identifiers, membership-specific search and paging outputs, historical bytes and the power to delegate.

## Authorization test matrix

Cases run through authenticated HTTP in `DocumentFlowIT`. Directory and session tests complement them. Run the [verification commands](PROGRESS.md) against isolated dependencies.

| Threat or change | Expected outcome and coverage |
| --- | --- |
| Same-tenant peer, organization OWNER or ADMIN probes a private item | Deny metadata, versions, downloads, changes and ACLs. No roles confer content access. |
| Foreign tenant, forged folder ID or foreign subject | Reject direct requests, moves and grants across tenant boundaries, even for a member of both. |
| Valid version ID paired with another visible document | Require the version to belong to that exact authorized document. Deny historical downloads on mismatch. |
| Private ancestor and readable child | Project a root entry, null parent and truncated path. Direct breadcrumb and list probes against the private parent fail. |
| Search for a private title or request one-row pages | Filter before filename match, sort, lookahead and offset. No false next page, hidden identifiers, storage fields or unfiltered totals. |
| Reader requests elevated permissions or a write | Deny self-promotion, viewing assignments, renaming, archive, upload and delegation without applicable rights. |
| Team or department changes | Active assignments combine. Losing team membership removes team WRITE while department READ survives. Losing the department removes both. |
| Organization-wide access | Permit active members only. Membership removal stops direct reads and downloads. |
| Existing directory manager adds themselves | Reject assignment with 403. Another manager must enroll them. |
| Nested grants and moves | Owner-only moves change inherited rights immediately. Direct access survives. Sharing authority stays local. A writer cannot move into, out of or between trees. |
| Delegation laundering | Block passing on inherited DELETE, granting SHARE or MANAGE_PERMISSIONS, targeting groups and editing grants issued by another actor. |
| Concurrent grant and revocation | Race two authenticated requests behind a barrier in three rounds. Either order leaves zero downstream grants and denies download. |
| Sensitive operations | Verify persisted grant revocations and actual actor on document rename and download. Assert owner attribution separately for shared uploads. |
| Archive, replay and storage failures | Preserve immutable version identity, retry safety, hidden archived history and cleanup of failed writes. Exercise both providers. |

## Findings and decisions

- Private parent IDs could escape through metadata or a move response. Visible-parent projection is shared by lists and single-item queries. Renaming a document preserves its physical folder even when the parent is hidden.
- A duplicate-name error could disclose hidden siblings. A collaborator needs a visible parent to rename a folder. Creating nested folders could probe the 32-level bound, so only the tree owner can create subfolders. Shared WRITE still permits file uploads.
- Combining rights blindly for delegation could convert temporary group authority into a lasting personal grant. The delegation check uses a second mask containing only the direct owner-issued grant. Revocation and membership removal close dependent grants.
- A user able to manage group membership could enroll themselves. The service rejects that operation. Administrators still control other identities and invitations. Colluding or compromised directory managers remain a risk for group grants.
- A correct permission check alone cannot recall in-flight bytes. Rechecks bound the authorization window. See [remaining risks](limitations.md). Sprint 5 adds scoped audit browsing. Exceptional administrative content access remains unavailable.

## Sprint 5 threat model

Browser requests cross a same-origin ingress into Spring Security. Application services rely on PostgreSQL for user identity, membership, ACLs and event persistence, Redis for counters and private providers for file bytes. With scanning enabled, an additional operator-controlled service receives complete files. Trust the database operator, application host, storage credentials and scanner only within these boundaries.

| Boundary and threat | Preventive control | Remaining exposure |
| --- | --- | --- |
| Authentication and recovery. A stolen cookie, replay or forged browser request starts a session | Short access lifetime, active-session lookup, strict host cookies, CSRF checks, serialized one-time rotation, password-reset revocation, generic login errors and peer limits | XSS in the app origin can act as the user. No MFA. Shared ingress addresses can exhaust the peer quota. |
| Authorization. A collaborator relabels a file, delegates excessive privileges or moves it under a shared folder | Owner-only governance, live ACL checks on writes, serialized grant revocation, high-level root constraint, direct-grant trigger | Owners can deliberately downgrade. Existing copies and activity during a permitted access window remain exposed. |
| Tenant isolation and discovery. A member of two tenants probes hidden names or infers IDs from search, counts or audits | Active tenant membership, organization-qualified joins, parameter binding and current visibility before lookahead. Generic hidden-resource responses. No search suggestions | Availability and latency can vary by workload. Search terms can appear in external ingress logs unless redacted. |
| File handling. A misleading type, malicious version or slow sender exhausts resources or publishes unsafe content | Body limits, filename and signature checks, account counters, private staging, optional bounded clean verdict and reauthorization before publication | Header validation alone cannot establish content safety. Definition freshness, scan limits, ingress quotas and temporary space remain operational controls. |
| Storage. Local path substitution, exposed buckets or scanner interception disclose private bytes | Generated keys, symlink checks, private mounts, private S3 adapter, authenticated application downloads and repeated access checks | Privileged host changes, bad bucket policies and network exposure of unencrypted clamd can bypass application controls. |
| Audit. An administrator probes a private event, edits history or exports unrelated records | Explicit owner check and scoped SQL for every export page, fixed action vocabulary, no guessed target IDs, append-only trigger, no write endpoint | Privileged tampering, export redistribution, denial-event floods and logging gaps during database outage require independent monitoring and retention. |

Use the [security assessment and manual cases](security-assessment.md) for verification scope and deployment decisions.

## Sprint 6 lifecycle and link review

| Risk | Enforcement and test evidence |
| --- | --- |
| Replacing history or pairing a foreign version with an accessible document | Tenant, document and version join, write authorization and organization lock. Restoration verifies bytes against the historical digest, rechecks authority and appends a new version. V9 blocks in-place history edits. Concurrent uploads, replay and historical byte checks run on local storage and MinIO. |
| Archived data resurfaces through search, activity or a changed destination folder | Only AVAILABLE resources participate. Recovery checks owner and deadline, clears grants and returns to private root. Tests delete the original folder and check activity and download denial after recovery. |
| Cleanup races recovery or misses a collaborator's upload | Conditional archive transition plus row locking. The UI supplies archivedAt so stale confirmations cannot act on a new deletion. Cleanup follows version payload references within the organization, irrespective of submitting user. Failed storage deletes remain queued. Backups and versioned object stores need operator lifecycle rules. |
| Expiry or metadata-only access bypass | Live SQL evaluation before tree traversal. All downloads check the effective download flag, including previous revisions. An independent allow source still applies. Delegate deadlines are capped at the authority deadline. |
| Token theft, forwarding or stale link | Random hashed capability, bounded lifetime, optional BCrypt password, TLS requirement, Redis rate limits and generic rejection. Verify membership or the explicit external policy and PUBLIC on each redemption. Revision triggers revoke old links. Issuance rechecks the document snapshot after hashing. Same-tab fragment changes reset the reader. The first response bytes wait for a post-read authorization check. Forwarding, screenshots and compromised clients remain risks. |
| Cross-tenant activity disclosure | The feed joins currently visible resources, omits recipients and personal identifiers, and pages only matching events. External visitors have no actor ID in tenant audit output even when signed into a separate organization. |

Only the two capability POST endpoints accept external presentations. No link consumer can browse the organization or enumerate files, issue ACLs or restore versions by presenting a link. No independent penetration test was performed.

## Sprint 7 operations

| Risk | Control and residual exposure |
| --- | --- |
| Duplicate-content probing | Each upload validates and writes independent bytes. Only asynchronous workers compare checksums inside a tenant and provider. Prevent dashboard, log or billing access to physical sizes and hit rates. Shared-resource timing noise remains possible. |
| Lost reference, corruption or racing cleanup | A composite FK, canonical uniqueness, locked rows, verification before redirect and a zero-reference anti-join protect live objects. Shared bytes increase the impact of later corruption. Keep tested paired backups. |
| Stale membership or cache poisoning | Check current membership before display access. Revisioned actor keys bound stale entries. Link issuance, redemption and resource reads always query current rights. Enforce rate limits even during Redis failure. |
| Operator credential disclosure | Disable access by default, restrict the two management routes, use TLS, restrict network reachability, rotate the token and redact it in infrastructure. Aggregate operational data is sensitive across tenants. |
| Worker overload | Separate durable jobs into bounded transactions, skip busy candidates, retry failed storage and monitor due rows. Slow verification can delay later scheduled work. Locks are released before reading the target and both references are checked again under lock before redirect. Physical deletes still hold a connection. Provider timeouts and capacity are operational dependencies. |
