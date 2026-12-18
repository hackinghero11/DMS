# Security design

## Identity and browser boundary

Sprint 1 implements local email and password registration. It canonicalizes an ASCII email to lowercase. BCrypt with cost 12 hashes passwords. The registration password minimum is 12 characters and the server enforces BCrypt's 72-byte UTF-8 limit. Existing and newly registered addresses receive the same `204`, and an existing account's password is preserved. Wrong passwords and unknown or disabled accounts receive the same generic `401`. Unknown-account login still performs BCrypt verification against a dummy hash.

Spring Security validates HS256 access JWTs, including the signature, issuer, audience, expiry, and UUID subject and session claims. The default lifetime is five minutes. Every protected request rechecks that the PostgreSQL session is active and belongs to an enabled account. Logout and refresh replay therefore invalidate access tokens on subsequent requests. The signing key is a required runtime secret with at least 32 random bytes encoded in base64.

The browser keeps access tokens in memory. Refresh tokens contain 32 random bytes, are stored as SHA-256 hashes in PostgreSQL, and are delivered only in a host-only `HttpOnly`, `Secure`, `SameSite=Strict` `__Host-dms-refresh` cookie. Each login creates a session with a fixed seven-day lifetime by default. Signing in from a browser with an existing refresh cookie revokes that previous session. Each refresh consumes the presented token and issues a new one within the original lifetime.

Use a single origin for the React app and API. Spring Security validates CSRF on cookie-authenticated mutations. The browser retrieves a masked token from `GET /api/v1/auth/csrf` and sends it in `X-CSRF-TOKEN`. The expected value is held in a separate host-only, `HttpOnly`, `Secure`, `SameSite=Strict` cookie. Protected responses use `no-store`. If a cookie-route POST receives a CSRF rejection, the browser fetches a fresh CSRF token and retries once. The security filter rejects that first attempt before the controller executes. The loopback `local` profile allows HTTP cookies and uses unprefixed names for them. For deployment, terminate TLS at the ingress, apply HSTS and restrictive security headers there, and serve `frontend/dist` with an SPA fallback for browser routes and an API proxy for `/api`. [Spring Security CSRF reference](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)

Login and registration use independent atomic Redis counters with a fixed window per network peer. Defaults allow 10 attempts per minute per operation. A limited request receives `429` with `Retry-After`. When Redis is unavailable, these operations fail closed. Forwarded IP headers are ignored in the default configuration. Behind an ingress, the basic limiter shares the proxy's quota unless a trusted proxy configuration supplies the verified client address.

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

Start from denial. A valid, enabled account with an active membership in the URL organization is required on every operation. Organization OWNER and ADMIN manage the directory. Neither role overrides a resource ACL. Ownership is a separate immutable user ID. New root resources belong to the actor and start private. The root itself has no sharable identifier. A file uploaded into someone else’s writable folder belongs to that tree’s owner. Submission and audit records identify the actual actor. See the [administrative recovery policy](recovery-policy.md).

| Authority | Allowed operations |
| --- | --- |
| No applicable grant | No listing, path, count, search hit, metadata, bytes, ACL or mutation. |
| READ | Discover this resource, see metadata, browse visible children, read and download all document versions. All grants imply READ. |
| WRITE | Rename a document, add versions or upload documents to a folder. A non-owner may rename a folder only when its immediate parent is visible. |
| DELETE | Archive a document and its history or deactivate an empty folder. No recursive delete. |
| SHARE | Inspect direct assignments. Give READ to other active individuals and change or revoke those grants. |
| MANAGE_PERMISSIONS | Inspect direct assignments. Delegate any subset of the READ, WRITE and DELETE directly conferred on this resource by the owner to this individual. Only the delegate’s own outgoing assignments are editable. |
| Resource owner | All five permissions, structure changes, grants to groups, granting sharing authority to individuals and replacing or revoking any direct assignment. |
| Legacy EDIT | READ plus adding versions. Retained for V5 clients. It confers no rename or delegation authority. |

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
| Availability loss or dependency outage | Bound upload, download, scan, and session work. If session state, authorization state, or required audit recording is unavailable, deny sensitive operations with a generic service failure. A rate-limit backend outage fails closed for protected upload and download. Scanner outages keep bytes quarantined and trigger bounded retries. |

Provider and framework references for the file boundary. [OWASP File Upload Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html) · [Amazon S3 presigned URL behavior](https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html)

## Secrets, audit, and deployment

Supply secrets through a secret manager, workload identity, or runtime secret mounts. Developer credentials are generated outside tracked files. Fail startup on missing required secrets or unsafe production configuration. Give migration, application, storage, and scanner identities only the access their tasks require. Keep private service endpoints and separate privileges across environments. Scan dependencies, repository history, and container images before release.

Audit actor, organization, action, outcome, timestamp, and request correlation. Record uploads, scan outcomes, access changes, and archive changes atomically with their state changes. Commit a download-start event before sending protected bytes. Treat interrupted downloads as operational telemetry. Keep audit insert-only for the runtime role and restrict the audit feed to active members with a future audit permission. The feed shows minimized event details and omits stored object information and document IDs for callers without current permission to view the document. Filter by organization before paging. Keep credentials, session IDs, raw document content, filenames, and untrusted free text out of security events and routine logs. Restrict access to denial telemetry and record known IDs only where authorized for that telemetry.

## Further release verification cases

- Exercise missing sessions, invalid identity assertions, CSRF failures including multipart upload, disabled users, inactive organizations, and session invalidation.
- Compare unknown and forbidden target responses. Verify that list, search, versions, audit projections, and downloads disclose only the fields and rows their policy permits.
- Exercise revoked grants, direct document and version requests with mismatched organization or parent IDs, and revocation between upload start and commit. Verify authorization again when an idempotent request is replayed.
- Simulate unsafe files, storage write failures, scanner outages, duplicate worker claims, partial promotion, and failure to write a required audit event. Verify that no unchecked bytes are exposed.
