# HTTP API contracts

## Sprint 1 authentication

Routes are relative to `/api/v1/auth`. Use same-origin requests. The server returns credentials and protected responses with `Cache-Control: no-store`. Send the CSRF token from `GET /csrf` as `X-CSRF-TOKEN` on every authentication POST route. Browser refresh and logout use the refresh cookie. Use `Authorization: Bearer <accessToken>` for the two protected GET routes.

| Method and path | Request and response |
| --- | --- |
| `GET /csrf` | `200` with `{ token }` and the CSRF cookie if one is needed. Works before and after login. |
| `POST /register` | JSON `{ email, password }`. `204` for a valid registration submission, including a duplicate. New accounts require email verification. A duplicate keeps the original account and password. |
| `POST /login` | JSON `{ email, password }`. `200` with `{ accessToken, expiresAt }` and a refresh cookie. `401` for invalid credentials. |
| `POST /refresh` | No body. `200` with `{ accessToken, expiresAt }` and a replacement refresh cookie. Missing, expired, revoked, invalid, or replayed tokens return a generic `401` and clear the cookie. |
| `POST /logout` | No body. `204` revokes the session represented by the refresh cookie if present and expires the cookie. Repeating logout returns `204`. |
| `GET /me` | `200` with `{ id, email, emailVerified }` for the current enabled user. |
| `GET /session` | `200` with `{ userId, createdAt, expiresAt }` for the currently authenticated session. |

The request email is ASCII with a maximum of 254 characters. Registration passwords require at least 12 characters and at most 72 UTF-8 bytes. IDs are UUID strings and timestamps are UTC ISO 8601 strings. Problems use `application/problem+json` with `type`, `title`, `status`, and an opaque `requestId`. Clients can expect `400` for malformed or invalid input, `401` for failed authentication, `403` for failed CSRF checks, `415` for an unsupported body type, `429` with `Retry-After` when throttled, and `503` when a required dependency fails. [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html)

Set `DMS_OPENAPI_ENABLED=true` to serve `/v3/api-docs` and `/swagger-ui.html`. The generated contract includes the CSRF header and bearer scheme.

## Sprint 2 organizations

Paths below are relative to `/api/v1/organizations`. All routes require a bearer access JWT backed by an active session. Organization mutations authorize via the bearer header. The CSRF-protected authentication cookie routes keep their own contract above.

| Method and path | Request and success response |
| --- | --- |
| GET / | Page of the caller's active organizations. |
| POST / | Name body `{ name }`. Returns `201` with the created organization and the caller's OWNER role. |
| GET /{o} | Returns the organization and the caller's role. The browser uses this route to resolve its current organization. |
| POST /{o}/invitations | Body `{ email }`. Returns `201` with `{ token, expiresAt }` for private delivery. |
| POST /invitations/accept | Body `{ token }`. Returns the joined organization on `200`. |
| GET /{o}/members | Page of active enabled organization members. |
| PUT /{o}/members/{u}/role | Body `{ role }`. Returns `204`. |
| DELETE /{o}/members/{u} | Deactivates membership and assignments. Returns `204`. |
| GET, POST /{o}/departments | List a page or create a department with `{ name }`. Creation returns `201`. |
| PUT, DELETE /{o}/departments/{d} | Rename with `{ name }` and return the unit, or deactivate with `204`. |
| GET, POST /{o}/departments/{d}/teams | List a page or create a team with `{ name }`. Creation returns `201`. |
| PUT, DELETE /{o}/departments/{d}/teams/{t} | Rename with `{ name }` and return the unit, or deactivate with `204`. |
| GET /{o}/departments/{d}/members and /{o}/departments/{d}/teams/{t}/members | Page of assigned active enabled members. |
| PUT /{o}/departments/{d}/members/{u} and /{o}/departments/{d}/teams/{t}/members/{u} | Body `{ active }` assigns or unassigns. Returns `204`. |

`{o}`, `{d}`, `{t}`, and `{u}` are organization, department, team, and user UUIDs. Organization responses carry `{ id, name, role }`, member items carry `{ userId, email, role }`, and units carry `{ id, name }`. Names are trimmed and limited to 120 characters. Lists return `{ items, nextOffset }` with UUID ordering, a default limit of 25, a maximum limit of 100, and offsets from 0 to 1,000,000. Lists reflect current state on each request.

`404` covers hidden organizations, members or hierarchy resources and unusable invitations. `403` covers a disallowed operation by an active member. `409` covers duplicate active unit names, missing team assignment prerequisites, and removal or demotion of the final eligible owner. See the [role matrix and ER diagram](organizations.md).

## Sprint 3 folders and documents

All paths below are relative to `/api/v1/organizations/{organizationId}` and require a bearer JWT. All operations require active membership. Sprint 4 extends file visibility through the grants described below. The same policy covers folders. Root is represented by a null folder ID, or by omitting the folder query parameter.

| Method and path | Request and response |
| --- | --- |
| GET /folders | Optional `folder` lists child folders at that location. Returns a page. |
| GET /folders/breadcrumbs | Optional `folder` returns the path from the topmost visible folder to the selected folder. Root returns an empty array. |
| POST /folders | Body `{ name, parentId }`. Returns `201` and the folder. |
| PUT /folders/{id}/name | Body `{ name }`. Returns the renamed folder. |
| PUT /folders/{id}/parent | Body `{ folderId }`. Returns the moved folder. Use null for root. |
| DELETE /folders/{id} | Returns `204` for an empty folder. Active children and uploading or available files make the folder nonempty. |
| GET /documents | Optional `folder`, `q`, and `sort`. A nonblank `q` performs a literal case-insensitive filename substring search across the caller's visible documents in the organization. |
| POST /documents | Multipart field `file` and optional `folder` query parameter. Returns `201` and available metadata after validation and storage. |
| GET /documents/{id} | Returns available document metadata. |
| PUT /documents/{id}/name | Body `{ name }`. Returns updated metadata. The new extension must match the detected type. |
| PUT /documents/{id}/folder | Body `{ folderId }`. Returns updated metadata. Use null for root. |
| GET /documents/{id}/content | Streams the document with its validated media type, Content-Length, attachment and no-sniff headers, and no-store. |
| DELETE /documents/{id} | Returns `204` after archival. The document and all versions are hidden. Bytes remain until expiration or confirmed purge. |

Folders contain `id`, nullable `parentId`, and `name`. Document metadata contains `id`, nullable `folderId`, `filename`, `originalFilename`, `contentType`, `sizeBytes`, `sha256`, `createdAt`, `modifiedAt`, `classification`, `tags`, and `status`. Available metadata omits the provider and key.

List responses use `{ items, nextOffset }`. The default limit is 25 and the maximum is 100. Offset is bounded from 0 to 1,000,000. Document sort values are `NAME` by default, `NEWEST`, `OLDEST`, and `SIZE` for largest first. Folder listing sorts by name. UUIDs break sort ties.

`400` covers invalid inputs or empty files. `404` hides unavailable or unauthorized resources. `409` covers a nonempty folder, duplicate sibling folder name, cycle, or excess depth. `413` covers size limits, `415` covers unsupported content, and `503` covers storage failure. The [storage guide](storage.md) covers configuration and retries.

## Sprint 4 account email

All four POST routes under `/api/v1/auth` require the CSRF cookie and header. Valid requests to either request endpoint return the same empty `204` for known, unknown, disabled and ineligible addresses. A mail worker handles delivery. Registering a new user queues verification. Login before verification returns the generic `401`. The additive `emailVerified` boolean on `GET /me` distinguishes upgraded accounts that still need enrollment.

| Path | JSON body | Effect |
| --- | --- | --- |
| `/verification/request` | `{email}` | Queue a verification email for an unverified account. |
| `/verification/confirm` | `{token,password}` | Verify both the mailbox and current password. |
| `/password/request` | `{email}` | Queue a password reset. Legacy accounts first verify their email. |
| `/password/reset` | `{token,password}` | Set a new password under the registration policy, mark the email verified and revoke all sessions. |

Successful confirmations return `204`. An invalid, expired, consumed or wrong-purpose link returns `400`. Both requests and confirmations are rate limited. A GET of an email link opens the form. Only an explicit POST consumes a token.

## Sprint 4 permissions and discovery

Use bearer authentication under `/api/v1/organizations/{org}`. Substitute `documents` or `folders` for `{kind}`. A valid but unknown, inaccessible, inactive or wrong-tenant resource returns the same generic `404`. An invalid session returns `401`. Malformed UUIDs, unknown enum values and invalid request bodies return `400`.

| Method and path | Contract |
| --- | --- |
| GET /folders/{id} | Current visible folder metadata. |
| GET /folders?shared=true | Non-owned visible folders at the projected root. Supply `folder` for children. |
| GET /documents?shared=true | Non-owned visible documents at that location. A nonblank `q` searches across visible shared documents. Normal sort and paging apply. |
| GET /{kind}/{id}/permissions | Owner, SHARE or MANAGE_PERMISSIONS. Direct assignments only. Returns `items`, `nextOffset` and the actor’s `delegable` rights for a user. Rows contain `subjectType, subjectId, label, permissions, editable, delegated, expiresAt, allowDownload` and compatibility fields `userId, email, permission`. |
| PUT /{kind}/{id}/permissions/{type}/{subject} | Add or replace one direct grant. Send JSON such as `{"permissions":["WRITE","READ"]}`. One to five distinct permissions. READ is implicit. Returns `204`. |
| DELETE /{kind}/{id}/permissions/{type}/{subject} | Revoke an editable direct grant. Returns `204` even if already absent. Other applicable sources remain. |

Types are USER (member user ID), TEAM (team ID), DEPARTMENT (department ID), and ORGANIZATION (the route’s organization ID). Use the paged organization directory for selectors. Group grants allow READ, WRITE and DELETE. Only owners can give SHARE or MANAGE_PERMISSIONS and only to individuals. See [permission rules](security.md#resource-authorization) for delegation and replacement behavior. A manager attempting to add themselves to a group via the directory receives `403`.

Folder and file DTOs add `owned` and `permissions` for effective access. The compatibility field `permission` summarizes access as OWNER, EDIT (can add versions) or READ. Use the array for new actions. A resource whose parent is hidden has a null parent or folder ID and appears at the visible root. The default lists include owned and shared items. No total or suggestions are returned. Moves and subfolder creation require ownership. File uploads into a shared folder require WRITE and belong to the folder owner. Rename requires WRITE and a visible parent for a non-owner renaming a folder. Deletion requires DELETE.

## Sprint 4 versions and sharing

Paths below are relative to `/api/v1/organizations/{org}/documents/{id}`. File content resolves to the most recent published version. All version routes require current document visibility.

| Method and path | Request and success response |
| --- | --- |
| GET /versions | Page of available versions, newest version number first. |
| GET /versions/{v} | Version metadata with `id, versionNumber, filename, contentType, sizeBytes, sha256, createdAt`. |
| GET /versions/{v}/content | Authorized attachment of that exact historical version. |
| POST /versions | Owner, WRITE or legacy EDIT. Multipart `file`, required UUID `Idempotency-Key`. Returns `201` and the published version. Use a file of the document's existing detected type. |
| GET /grants | Owner-only compatibility page of direct user grants with `userId, email, permission`. |
| PUT /grants/{user} | Owner-only `{permission:"READ" or "EDIT"}`. Sets access for another active, enabled organization member. Returns `204`. Returns `409` if an existing grant has an expiry or disallows download. Use the permissions endpoint to change those settings explicitly. |
| DELETE /grants/{user} | Owner-only revocation. Returns `204`, including an already absent grant. |
| DELETE (document path) | DELETE authorization archives the document and its entire history. Returns `204`. Subsequent reads and mutations return `404`. |

A version retry with the same actor, document, request key, filename and checksum returns the original version after reauthorization. A different payload for an accepted key returns `409`. Key bindings last for the retained version. Synchronous publication preserves the Sprint 3 multipart contract. Initial uploads continue to return `201`. When enabled, scanning runs synchronously before publication.

## Sprint 5 governance and audit

Paths below are relative to `/api/v1/organizations/{org}`. Supply a bearer token and the existing CSRF cookie/header for mutations. The response header `X-Request-Id` matches the UUID in API problems. Rate limits can return 429 with Retry-After. Uploads can return 422 for security policy rejection or 503 for unavailable checks. Treat both as unpublished.

| Request | Contract |
| --- | --- |
| GET /documents | Keep the existing sort, folder, shared, limit and offset options. Add `tag` (32), `owner` (254, email), `fileType` (80, detected MIME type), `classification`, `createdFrom`, `createdTo`, `modifiedFrom`, `modifiedTo`. |
| PUT /documents/{id}/governance | Owner replaces both fields with e.g. `{"classification":"CONFIDENTIAL","tags":["board","planning"]}`. Returns 200 and metadata. Non-owners receive 404. An incompatible folder, move or grant yields 409 for an otherwise authorized caller. |
| GET /audit | Requires active OWNER. Returns `{items,nextOffset}` newest first by event time and ID. Optional filters are exact `action` (1–40 uppercase letters or underscores), `actor` (UUID), and `outcome` (SUCCESS, DENIED, FAILURE). Active non-owners receive 403 and nonmembers 404. |
| GET /audit?export=true | Same filters, authorization and page shape, as an application/json attachment named folio-audit.json. Export pages independently. Concurrent events, including export events, can shift subsequent offsets. |

Both lists default to limit 25 (1–100) and offset 0 (0–1,000,000). Lookahead uses visible rows only. No facet counts, suggestions or owner directory are returned. Nonblank `q` or any advanced filter searches the whole authorized view, including descendants. Omit folder for a global search. A supplied folder still requires access. Conditions combine with AND. Filename matching is a case-insensitive literal substring. Tag and owner email use case-insensitive equality, MIME and level use exact equality. Dates are inclusive UTC calendar dates in YYYY-MM-DD. Reversed ranges, years outside 0001–9999 and control characters in search strings return 400.

Levels are PUBLIC, INTERNAL, CONFIDENTIAL and RESTRICTED. Send 0–12 tags with 1–32 ASCII letters, digits, spaces, underscores or hyphens each, starting with a letter or digit. Tags are trimmed, lowercased, deduplicated and sorted. Send [] to clear. See [classification policy](security.md#document-classification) before tightening a level.

Audit items contain `id`, `organizationId`, `actorId` (null for external visitors), `action`, `resourceType`, nullable `subjectId`, `occurredAt`, `outcome` and `requestId` (null on legacy entries). Example actions include ROLE_CHANGED, DOCUMENT_UPLOADED, DOCUMENT_CLASS_RESTRICTED, DOCUMENT_TAGS_CHANGED, DOCUMENT_GRANT_SET, DOCUMENT_GRANT_REVOKED, DOWNLOAD_AUTHORIZED and SCAN_BLOCKED. Tenant views omit global login and session activity and all inaccessible resource events.

## Sprint 6 lifecycle and sharing

Workspace endpoints below are relative to `/api/v1/organizations/{org}`. Use bearer authentication. Page responses use `{items,nextOffset}` with limit 1–100 (default 25) and offset 0–1,000,000. Hidden items and wrong-tenant IDs return 404. Request timestamps are ISO 8601 with an explicit UTC offset.

| Method and path | Input and result |
| --- | --- |
| POST /documents/{id}/versions/{v}/restore | No body. Owner, WRITE or legacy EDIT. Returns 201 with the new version. The source must belong to this available document. Consumes upload budget. Returns 503 if the historical object cannot be read or fails size or SHA-256 verification, 404 on lost access, 409 on conflicting changes and 429 on throttling. Each accepted request creates a revision. Check history before retrying after a lost response. |
| DELETE /documents/{id} | Existing DELETE right. Returns 204, hides all versions and ends direct and link sharing. |
| GET /trash | Owner’s unexpired archives ordered by deletion time. Items include id, filename, archivedAt and purgeAt (null for legacy archives). |
| POST /trash/{id}/restore | Owner only. Returns 200 with current metadata at the private root. Send the original archivedAt string in X-Archived-At to reject a changed archive with 404. No previous shares are reopened. |
| DELETE /trash/{id} | Owner only. Require `X-Confirm-Purge` equal to the document UUID. Returns 202 when irreversible deletion is queued. Missing or mismatched confirmation returns 400. Send X-Archived-At as for restore. For both actions, omitting this header retains the legacy behavior of acting on the current archive. |
| GET /activity | Current visible documents only. Newest first. Each row contains id (event), documentId, filename (current name), action and occurredAt. No recipients, issuer or link IDs. |
| PUT /{kind}/{id}/permissions/{type}/{subject} | Also accepts `expiresAt` (future, maximum ten years) and `allowDownload` (default true). Omit expiry to request an indefinite grant, subject to delegation limits. False is valid only with READ alone. Assignment pages return both fields. Delegation deadlines are compared at PostgreSQL timestamp precision. Preserve the original expiry when editing unrelated fields. Metadata returns the effective allowDownload flag. |
| GET or PUT /sharing-policy | Read as a member. Only OWNER can PUT `{"externalSharing":true}` or false. GET returns the same shape, PUT returns 204. Disabling revokes every external link. |
| POST /documents/{id}/links | Document owner. Send expiresAt within the next 30 days, optional external and allowDownload booleans (both default false) and optional password (12 characters minimum, 72 UTF-8 bytes maximum). Returns 201 with `{id,token}` once. Include the document's exact modifiedAt value in optional expectedModifiedAt to detect a stale dialog. Incompatible classification, policy, a stale timestamp or a document change during issuance returns 409. |
| GET /documents/{id}/links | Owner’s active links, paged. Fields are id, expiresAt, external, allowDownload and protectedByPassword. No retrievable secret. |
| DELETE /documents/{id}/links/{linkId} | Document owner. Revoke by management ID. Returns 204. |

Link readers POST JSON `{token,password?}` to `/api/v1/shares/inspect` for filename, contentType, sizeBytes and allowDownload, or `/api/v1/shares/content` for the authorized attachment. Present a valid member bearer for internal links. Anonymous readers must obtain the CSRF cookie and masked header token from `GET /api/v1/auth/csrf`. Missing CSRF protection returns 403. Missing or incorrect password, expired or revoked token, wrong membership and disabled downloads give a generic 404 for well-formed requests. Malformed inputs can return 400. Rate limits return 429. A link confers no workspace, history, search or ACL rights. See the [policy](security.md#sprint-6-sharing-and-recovery).

## Sprint 7 operations

Document, directory, link and sharing responses are unchanged. Aggregation is asynchronous. Upload always transfers and validates the full payload. No checksum probe, storage key, duplicate indicator, reference count, tenant revision or cache-hit header is available to application clients.

Only an operator with a separate `X-Management-Token` may use these GET routes on the backend outside /api/v1. The server denies requests by default. Configure `DMS_MANAGEMENT_TOKEN` with a unique random secret of at least 32 characters for access. A user session or organization role supplies no operator authority. Unauthenticated requests receive 401 or 403.

| Path | Response |
| --- | --- |
| /actuator/health | Aggregate status only. DOWN normally returns 503. Includes database, Redis and disk indicators when available. SMTP and remote bucket availability are outside this check. |
| /actuator/metrics | JSON meter names |
| /actuator/metrics/{name} | JSON measurements and available tags for a registered meter. Unregistered meters can return 404. |

HTTP responses carry a generated `X-Request-Id`. Match it to the structured `requestId` in the backend completion log. Never send the management credential through the browser, in a URL or to an application API. Keep these paths on a private listener or network behind TLS and redact the header at every hop.

## Sprint 8 capacity

`GET /api/v1/organizations/{org}/storage` requires a live bearer session and active membership. A successful response contains `{"ownedBytes":231,"maxUploadBytes":52428800}` in bytes. Only the caller's published payloads under owned live and archived documents count, including versions submitted by other editors. Repeat restores count once. Pending writes and other owners' files are excluded. Tenant usage, free space, deduplication and physical references remain private. Missing authentication returns 401 and unavailable membership returns 404.

New document and version POST requests can return 507 when the organization has insufficient logical capacity, 503 for storage unavailability and 413 for excessive size. Existing validation, authorization and version idempotency apply. A gateway can reject oversized requests before application error formatting.
