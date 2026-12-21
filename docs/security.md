# Security design

## Identity and browser boundary

Sprint 1 implements local email and password registration. It canonicalizes an ASCII email to lowercase. BCrypt with cost 12 hashes passwords. The registration password minimum is 12 characters and the server enforces BCrypt's 72-byte UTF-8 limit. Existing and newly registered addresses receive the same `204`, and an existing account's password is preserved. Wrong passwords and unknown or disabled accounts receive the same generic `401`. Unknown-account login still performs BCrypt verification against a dummy hash.

Spring Security validates HS256 access JWTs, including the signature, issuer, audience, expiry, and UUID subject and session claims. The default lifetime is five minutes. Every protected request rechecks that the PostgreSQL session is active and belongs to an enabled account. Logout and refresh replay therefore invalidate access tokens on subsequent requests. The signing key is a required runtime secret with at least 32 random bytes encoded in base64.

The browser keeps access tokens in memory. Refresh tokens contain 32 random bytes, are stored as SHA-256 hashes in PostgreSQL, and are delivered only in a host-only `HttpOnly`, `Secure`, `SameSite=Strict` `__Host-dms-refresh` cookie. Each login creates a session with a fixed seven-day lifetime by default. Signing in from a browser with an existing refresh cookie revokes that previous session. Each refresh consumes the presented token and issues a new one within the original lifetime.

Use a single origin for the React app and API. Spring Security validates CSRF on cookie-authenticated mutations. The browser retrieves a masked token from `GET /api/v1/auth/csrf` and sends it in `X-CSRF-TOKEN`. The expected value is held in a separate host-only, `HttpOnly`, `Secure`, `SameSite=Strict` cookie. Protected responses use `no-store`. If a cookie-route POST receives a CSRF rejection, the browser fetches a fresh CSRF token and retries once. The security filter rejects that first attempt before the controller executes. The loopback `local` profile allows HTTP cookies and uses unprefixed names for them. For deployment, terminate TLS at the ingress, apply HSTS and restrictive security headers there, and serve `frontend/dist` with an SPA fallback for browser routes and an API proxy for `/api`. [Spring Security CSRF reference](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)

Login and registration use independent atomic Redis counters with a fixed window per network peer. Defaults allow 10 attempts per minute per operation. A limited request receives `429` with `Retry-After`. When Redis is unavailable, these operations fail closed. Forwarded IP headers are ignored in the default configuration. Behind an ingress, the basic limiter shares the proxy's quota unless a trusted proxy configuration supplies the verified client address.

Refresh has a separate 180-request peer limit. Transfers share account budgets across tenants, with 60 uploads (including versions) and 120 downloads per window. They use the same configurable `DMS_AUTH_RATE_WINDOW` (default one minute). Set independent ingress byte and request limits. Cross-origin access is disabled by default. API responses set Referrer-Policy to no-referrer and disable camera, microphone and geolocation through Permissions-Policy. Configure browser headers separately on the SPA origin.

### Concurrent refresh and logout

Both operations serialize on the PostgreSQL session row. For two requests using the same valid token, one rotation commits and the second detects its consumed hash, revokes the session, and returns `401`. The winning request can have returned `200` by then. Its replacement refresh token and access JWT fail on subsequent requests. A different session remains valid. A failed or lost refresh response can require signing in again. The browser coalesces refreshes within a tab and uses the Web Locks API to serialize cookie operations across tabs where supported. [RFC 9700 refresh token rotation](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14.2)

### Sprint 1 limits

Sprint 4 adds email verification and password recovery. MFA remains pending. Rate limiting is basic and per network peer. The signing configuration uses one active key. Expired session and token rows are retained until an operational cleanup policy is established. Consumed hashes are needed through the session lifetime to detect replay. Browsers without Web Locks can require sign-in again after simultaneous multi-tab refreshes.

## Organization management

See the [organization role matrix](organizations.md#administrative-permissions) for the implemented access checks. Roles are resolved from the database on every scoped request. Bearer credentials protect organization endpoints. Cookie-authenticated session routes enforce CSRF even if a bearer header is present.

## Account email

New registrations must confirm their mailbox and registration password before signing in. Existing Sprint 3 users retain their login and sessions. They must verify their mailbox before password recovery or acceptance of a new email-bound invitation. A never-activated new account may be claimed through a mailbox reset, which replaces the registration password. Every successful reset revokes all sessions and invalidates all account links.

PostgreSQL stores a SHA-256 digest of a 256-bit random, purpose-bound token. Verification links last 24 hours and resets last 30 minutes from delivery. Link consumption, password updates and session revocations share a transaction. Login and confirmation lock the account row. The browser removes the token from the URL fragment, keeps it in memory and sends it only with the CSRF-protected confirmation. A fixed public origin controls links. The worker retries transient SMTP failures after one minute for up to 24 hours. Repeated requests for the same address and purpose have a one-minute cooldown. [OWASP password recovery guidance](https://cheatsheetseries.owasp.org/cheatsheets/Forgot_Password_Cheat_Sheet.html)

## Uploads and downloads

Names reject separators and control characters. Uploads are bounded, validate signatures or UTF-8 text, and compute SHA-256 during disk staging. Downloads use attachment headers, a validated media type, no-store, and no sniffing. Storage paths and object URLs are absent from the API. The [storage guide](storage.md#recovery-and-limits) describes validation and recovery boundaries.

## Resource authorization

Start from denial. A valid, enabled account with active membership in the URL organization is required on every workspace operation. The isolated link endpoints below have a separate capability policy. Organization OWNER and ADMIN manage the directory. Neither role overrides a resource ACL. Ownership is a separate immutable user ID. New root resources belong to the actor and start private. The root itself has no sharable identifier. A file uploaded into someone else’s writable folder belongs to that tree’s owner. Submission and audit records identify the actual actor. See the [administrative recovery policy](recovery-policy.md).

| Authority | Allowed operations |
| --- | --- |
| No applicable grant | No listing, path, count, search hit, metadata, bytes, ACL or mutation. |
| READ | Discover this resource, see metadata, browse visible children, and see version metadata. READ defaults to download access across versions. An explicitly metadata-only grant cannot download. All grants imply READ. |
| WRITE | Rename a document, add or restore versions or upload documents to a folder. A non-owner may rename a folder only when its immediate parent is visible. |
| DELETE | Archive a document and its history or deactivate an empty folder. No recursive delete. |
| SHARE | Inspect direct assignments. Give READ to other active individuals and change or revoke those grants. |
| MANAGE_PERMISSIONS | Inspect direct assignments. Delegate any subset of the READ, WRITE and DELETE directly conferred on this resource by the owner to this individual. Only the delegate’s own outgoing assignments are editable. |
| Resource owner | All five permissions, structure changes, grants to groups, granting sharing authority to individuals and replacing or revoking any direct assignment. |
| Legacy EDIT | READ plus adding and restoring versions. Retained for V5 clients. It confers no rename or delegation authority. |

### Inheritance and revocation

- Combine matching permissions by union. There is no deny override. Direct document rights and matching ancestor grants both apply. Folder READ, WRITE and DELETE propagate to every active descendant, including future files and their complete histories. SHARE and MANAGE_PERMISSIONS apply only to the exact target. Keep a confidential exception outside a shared tree.
- USER matches the active individual. DEPARTMENT requires active membership and an active department. TEAM also requires the team and team assignment in that department to be active. ORGANIZATION matches every active member, including future members. Directory administrators control the roster and therefore influence explicit group grants. Managers cannot enroll themselves. Use named users for information that must remain independent of directory decisions.
- Neither the owner nor the caller can be a user grant target for that caller. Only owners can address groups or grant delegation. Delegates cannot re-delegate, use group or inherited rights to raise their ceiling, or alter another issuer’s assignment. One direct row per subject means replacing a grant is deliberate. Changing or revoking a delegate’s backing mask closes their dependent grants on that resource atomically. Repeating the same mask is safe.
- Revoke at the source. Removing one grant leaves other matching rights. Leaving the organization clears received user grants and outgoing delegated grants, and disables directory assignments. Rejoining can restore ownership and organization-wide grants. Existing owner-issued shares remain valid when an owner leaves. A suspended delegate’s grants are ineffective while that issuer is disabled.
- Only the owner may create subfolders or move a resource. The destination must also be theirs in the same organization. Re-evaluate the whole subtree at its new location. Direct assignments travel with their target. Old ancestor grants cease, new ones apply immediately. A directly shared child without a readable parent appears at the caller’s visible root. Its parent field is null. Breadcrumbs stop at the first hidden edge.

### Enforcement and audit

1. Spring Security validates the session. The application validates active membership, locks the organization row and checks membership again. Concurrent writers including moves, grants and directory changes serialize. The operation that obtains the lock later evaluates the resulting state. Revoking delegation either blocks issuance or removes the grant that just committed.
2. Parameterized PostgreSQL functions compute membership and rights before sort, limit, offset and lookahead. Version operations require both document and version IDs. Hidden and unknown targets use a generic 404. The service checks permission before checking target-specific conflicts. READ alone cannot enumerate grants. UI controls have no authority.
3. Reauthorize uploads before reserving and again at publication. Resolve private storage only for an authorized read, commit the download authorization event, and check the session and access before sending bytes and every MiB thereafter. A failed recheck interrupts the stream. Already delivered data cannot be recalled.
4. Basic events in `organization_events` record UUIDs for tenant, actor, event and target, action and time. The same transaction records folder creation, rename, movement and deletion, upload, new version, rename, move, archival, grant set and revocation. DOWNLOAD_AUTHORIZED denotes a permitted attempt, not proof of delivery. No raw file names, tokens, content or storage locators are logged by these events. See the [threat model and review matrix](threat-model.md).

## Additional production controls (pending where noted in the limitations report)

| Risk | Required control |
| --- | --- |
| Cross-organization or unauthorized use of a document or version ID | Constrain all queries by organization and authorization, use composite foreign keys, apply uniform hidden-resource errors, and cover direct and derived data in denial tests. |
| Malicious file, decompression bomb, or content spoofing | Use an explicit extension and detected-type allowlist, cap request and expanded sizes, reject unsafe names and types, quarantine uploads, and require a clean verdict on the stored bytes. Bound scanner time and resources. Deny download while a verdict is unavailable. |
| Storage escape or credential leakage | Use generated immutable storage keys, private buckets or directories outside the web root, role-scoped credentials, verified TLS, and encryption at rest for production data and backups. Reject path traversal and prevent symlink traversal in the local adapter. Keep object URLs and keys out of client responses. |
| Cached bytes or bypass after permission changes | Stream bytes through the authenticated API and return `Cache-Control: private, no-store`. Keep download and upload endpoints outside CDN or service worker caches. Clients receive no presigned bearer URLs. |
| Session theft, CSRF, or injection | Use the browser controls above, parameterized SQL, structured logging with sanitized fields, and React text escaping. Deliver files as attachments with sanitized filenames and no MIME sniffing. |
| Availability loss or dependency outage | Bound upload, download, scan, and session work. If session state, authorization state, or required audit recording is unavailable, deny sensitive operations with a generic service failure. A rate-limit backend outage fails closed for protected upload and download. Configured scanner outages reject the operation and discard staging. Clients can retry later. |

Provider and framework references for the file boundary. [OWASP File Upload Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html) · [Amazon S3 presigned URL behavior](https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html)

## Secrets, audit, and deployment

Supply secrets through a secret manager, workload identity, or runtime secret mounts. Developer credentials are generated outside tracked files. Fail startup on missing required secrets or unsafe production configuration. Give migration, application, storage, and scanner identities only the access their tasks require. Keep private service endpoints and separate privileges across environments. Scan dependencies, repository history, and container images before release.

A server-generated UUID correlates HTTP responses and events. Never log secrets, credentials, client paths, query strings, raw bodies, original filenames or scanner replies. Use the [assessment](security-assessment.md) for audit controls, operator obligations and remaining risks.

## Further release verification cases

- Exercise missing sessions, invalid identity assertions, CSRF failures including multipart upload, disabled users, inactive organizations, and session invalidation.
- Compare unknown and forbidden target responses. Verify that list, search, versions, audit projections, and downloads disclose only the fields and rows their policy permits.
- Exercise revoked grants, direct document and version requests with mismatched organization or parent IDs, and revocation between upload start and commit. Verify authorization again when an idempotent request is replayed.
- Simulate unsafe files, storage write failures, scanner outages, duplicate worker claims, partial promotion, and failure to write a required audit event. Verify that no unchecked bytes are exposed.

## Document classification

The document owner alone can change classification or tags in either direction. An organization role or grant, including MANAGE_PERMISSIONS, cannot do so. Workspace access at every level requires a valid session, active organization membership, available document and ordinary ACL visibility. Sharing links have their own narrower policy below. The current policy applies to the full version history.

| Level | Permitted sharing |
| --- | --- |
| INTERNAL | Default for new and existing documents. Existing explicit and inherited ACL rules apply. |
| PUBLIC | Eligible for an explicit external link only when organization policy allows. No automatic access or public storage URLs. |
| CONFIDENTIAL | Only at the owner's root. Owner-issued direct USER grants may carry data rights (READ, WRITE, DELETE or the compatible READ + EDIT). No delegation, group grants, SHARE or MANAGE_PERMISSIONS. |
| RESTRICTED | Only at the owner's root. Only the document owner has access. |

Move to root first. That move ends inheritance and leaves direct grants in place until the owner changes classification. The server rejects nested placement at the two higher levels. Within the organization write lock the classification operation revokes whole incompatible grants before changing the level. For example, a mixed READ + SHARE grant is removed in full. A downgrade never reinstates access. Revocation covers subsequent requests and transfer rechecks. Previously delivered copies remain beyond server control.

## Audit access

Active organization OWNER is the only audit role. The application checks this explicitly and the SQL query repeats it. A resource event must match current access from `resource_access` for the same tenant, resource kind and ID. This removes even the event itself for hidden, archived and deleted items. It also means newly authorized viewers may see earlier activity on those resources. Authentication, cross-tenant denials and unauthenticated attempts stay outside tenant dashboards. There is no cross-tenant audit HTTP API.

Successful session, organization, document, permission and classification changes and authorized download starts require their audit writes. Failed API requests are recorded separately after the response, with fixed categories, no supplied target ID and a tenant only for a verified active member. Denial logging failures report the correlation UUID only. Exports repeat all checks and append AUDIT_EXPORTED. Download authorization and export events establish that access was authorized. They cannot establish complete transfer.

The runtime has no audit edit or delete API. A database trigger rejects update, delete and truncate. Privileged operators can still alter triggers, forge records or replace a database, and a compromised writer can append false events. Protect exports, monitor storage growth and arrange independently retained and verified copies for regulated use.

## Sprint 6 sharing and recovery

- Resource grants keep their additive behavior. Expired grants are excluded in SQL before inheritance and paging. A delegated grant ends no later than the issuer's direct authority. Changing the issuer's rights or expiry clears dependent grants. Equivalent expiry instants at database precision preserve delegated access. Legacy grant PUT refuses to replace timed or details-only grants. The full permissions PUT remains a replacement, so clients must include the restrictions they wish to keep. READ alone supports details-only access, including version metadata. Downloads of current and historical bytes require at least one live download source. Another ACL or a separate valid sharing link can independently permit downloading. Download restrictions cannot prevent screenshots, copying displayed information or redistribution of previously received bytes.
- Only document owners can issue, enumerate and revoke links. All links are read-only and expire within 30 days. An internal link permits any active member of that organization holding the secret to access this file through the link endpoint. It works independently of direct ACLs. PUBLIC and INTERNAL support internal links. CONFIDENTIAL and RESTRICTED disallow all links.
- Anonymous access starts disabled. An organization OWNER must enable the policy, a document owner must mark the file PUBLIC and explicitly issue an external link, and the visitor must present its token and any required password. Disabling the policy permanently closes existing external links. A new revision, version restore, rename, classification change, archive or issuer membership removal closes document links. Moving a document keeps explicit links intact. Removing a recipient’s ACL does not revoke a separate capability. Review both lists.
- Each token uses 32 SecureRandom bytes encoded as unpadded base64url. PostgreSQL stores the SHA-256 digest. BCrypt cost 12 protects optional passwords. Send the password separately. Only the issuance response returns the token. Use HTTPS and `/share#<token>`. The client clears the URL fragment on entry and on same-tab fragment navigation. Changing links resets the password and file view and aborts any previous request. Keep secrets out of query strings, telemetry, access logs, browser storage and screenshots. Shared devices, browser history before removal, clipboard history and malicious extensions remain risks.
- Link creation uses a 30-request account budget and redemption uses a 30-request peer budget per configured rate window. Apply trusted ingress controls too. The issuer's document snapshot must still match after password hashing. Readers repeat capability checks after password verification and after the first storage read before sending headers or bytes, then at each MiB boundary. Revocation can leave bytes in flight within that window. Signed-in membership and session checks apply to internal links. Successful external link activity never exposes a visitor's account ID to a foreign organization. Application-mediated streams retain attachment, no-store and content-type protections.
- DELETE authorizes archival only. Active document owners alone see the recycle bin or authorize recovery and permanent removal. Restoration always returns to private root, even when the previous folder still exists. This avoids accidental inherited access after folder moves or new grants. Trash expiry and confirmation are enforced by the server. The workspace supplies the archive timestamp so PostgreSQL can match the precise deletion being confirmed. Older clients omitting that precondition can still act on a later deletion. Remaining audit and storage considerations are in the [storage guide](storage.md#recovery-and-limits).

## Sprint 7 operational boundaries

- The server checks active membership, enabled account and catalog revision on both sides of display-cache access using fresh PostgreSQL statements. If the revision changes, a final member-scoped database query supplies the flag. Revocation during a Redis wait yields 404. Only the external-sharing display flag uses Redis. Keys use `folio:display:v1:<org>:<actor>:<catalog_revision>` and a two-minute lifetime. Successful audited catalog, role, membership, link, ACL, classification, archive and document changes advance the revision in the same PostgreSQL transaction. Older keys expire without a deletion race. Download, link read, audit export and automatic expiry of already-hidden archives do not advance it. Keep mutation events transactional when adding new commands. Flush display entries after restoring an older database.
- Redis read errors fall back to the database for that flag. A cache write failure leaves the database result intact. Redis throttling failures still block rate-limited operations. A forged or stale display value cannot enable link issuance or redemption. Both check PostgreSQL independently. Treat Redis keys as internal identifiers and isolate Redis, its logs and backups.
- The upload path always validates and stores a fresh private object. It never decides whether to accept bytes based on another document. The worker compares within a tenant and provider only. ACLs, shares, history and retention belong to logical documents. Keep physical byte counts and merge metrics restricted to operators. Shared infrastructure can still exhibit contention. This design provides no guarantee of constant latency.
- Only health and metrics are exposed with a separate operator credential. Use network restrictions, TLS and a rotated high-entropy secret. The operator token is a static deployment-wide capability. No database or storage management actions are exposed. Keep logs and metrics private. The HTTP completion log carries status and the server-generated request identifier. It excludes query strings, paths, principal IDs and credentials. Review ingress and provider logging separately.

## Sprint 8 recovery boundary

The encrypted archive contains production metadata, user password hashes, session records and private settings. Access to both archive and key grants extensive administrative power. Escrow them separately. A recovery rehearsal starts in a new project with new infrastructure passwords, operator token and JWT signing key. Copied sessions, account links, invitations and sharing links are retired in a transaction before web startup. File ACLs and ownership remain intact. The original archive and source are unchanged by this sanitization. Existing user passwords still authenticate against a restored database. Use a controlled browser profile and a private recovery host. See the [recovery procedure](backup.md).

The authenticated storage endpoint returns only logical bytes for the active caller's own document roots. It reveals no remaining tenant capacity or physical deduplication statistics. An attempted upload can signal insufficient shared quota through 507. Keep organization-wide usage reports on the operator side.
