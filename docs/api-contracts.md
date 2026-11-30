# HTTP API contracts

## Sprint 1 authentication

Routes are relative to `/api/v1/auth`. Use same-origin requests. The server returns credentials and protected responses with `Cache-Control: no-store`. Send the CSRF token from `GET /csrf` as `X-CSRF-TOKEN` on all four POST routes. Browser refresh and logout use the refresh cookie. Use `Authorization: Bearer <accessToken>` for the two protected GET routes.

| Method and path | Request and response |
| --- | --- |
| `GET /csrf` | `200` with `{ token }` and the CSRF cookie if one is needed. Works before and after login. |
| `POST /register` | JSON `{ email, password }`. `204` for a valid registration submission, including a duplicate. A duplicate keeps the original account and password. |
| `POST /login` | JSON `{ email, password }`. `200` with `{ accessToken, expiresAt }` and a refresh cookie. `401` for invalid credentials. |
| `POST /refresh` | No body. `200` with `{ accessToken, expiresAt }` and a replacement refresh cookie. Missing, expired, revoked, invalid, or replayed tokens return a generic `401` and clear the cookie. |
| `POST /logout` | No body. `204` revokes the session represented by the refresh cookie if present and expires the cookie. Repeating logout returns `204`. |
| `GET /me` | `200` with `{ id, email }` for the current enabled user. |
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

All paths below are relative to `/api/v1/organizations/{organizationId}` and require a bearer JWT. Lists, searches and mutations operate on the caller's own files and folders in an active membership. Root is represented by a null folder ID, or by omitting the folder query parameter.

| Method and path | Request and response |
| --- | --- |
| GET /folders | Optional `folder` lists child folders at that location. Returns a page. |
| GET /folders/breadcrumbs | Optional `folder` returns the path from the topmost folder to the selected folder. Root returns an empty array. |
| POST /folders | Body `{ name, parentId }`. Returns `201` and the folder. |
| PUT /folders/{id}/name | Body `{ name }`. Returns the renamed folder. |
| PUT /folders/{id}/parent | Body `{ folderId }`. Returns the moved folder. Use null for root. |
| DELETE /folders/{id} | Returns `204` for an empty folder. Active children and uploading or available files make the folder nonempty. |
| GET /documents | Optional `folder`, `q`, and `sort`. A nonblank `q` performs a literal case-insensitive filename substring search across the caller's own folders in the organization. |
| POST /documents | Multipart field `file` and optional `folder` query parameter. Returns `201` and available metadata after validation and storage. |
| GET /documents/{id} | Returns available document metadata. |
| PUT /documents/{id}/name | Body `{ name }`. Returns updated metadata. The new extension must match the detected type. |
| PUT /documents/{id}/folder | Body `{ folderId }`. Returns updated metadata. Use null for root. |
| GET /documents/{id}/content | Streams the document with its validated media type, Content-Length, attachment and no-sniff headers, and no-store. |
| DELETE /documents/{id} | Returns `204` after the document is hidden. Physical deletion can retry asynchronously. |

Folders contain `id`, nullable `parentId`, and `name`. Document metadata contains `id`, nullable `folderId`, `filename`, `originalFilename`, `contentType`, `sizeBytes`, `sha256`, `createdAt`, `modifiedAt`, and `status`. Available metadata omits the provider and key.

List responses use `{ items, nextOffset }`. The default limit is 25 and the maximum is 100. Offset is bounded from 0 to 1,000,000. Document sort values are `NAME` by default, `NEWEST`, `OLDEST`, and `SIZE` for largest first. Folder listing sorts by name. UUIDs break sort ties.

`400` covers invalid inputs or empty files. `404` hides unavailable or unauthorized resources. `409` covers a nonempty folder, duplicate sibling folder name, cycle, or excess depth. `413` covers size limits, `415` covers unsupported content, and `503` covers storage failure. The [storage guide](storage.md) covers configuration and retries.

## Planned versions and sharing APIs

The [sprint plan](sprint-plan.md) assigns document implementation milestones.

### Transport and authorization

- Browser API routes use `/api/v1`, same-origin HTTPS, and bearer access JWTs backed by active sessions. Use JSON for metadata and problems, multipart for uploads, and an attachment body for downloads. Use `Cache-Control: private, no-store` for protected responses.
- Return UUIDs as JSON strings, timestamps as UTC RFC 3339 strings, and count fields as bounded integers. IDs supplied in the URL are selectors. The authenticated session supplies the actor. Authorization follows the [security design](security.md) independently of client navigation.
- Authenticate mutations using the bearer header. Cookie-authenticated session routes enforce CSRF independently.

### Operations

In this table, `{o}` is a organization ID, `{d}` a document ID, `{v}` a version ID, and `{u}` a user ID. Paths are relative to `/api/v1`.

| Method and path | Request and success response | Access and behavior |
| --- | --- | --- |
| `POST /organizations/{o}/documents` | Multipart `title` and `file`, plus `Idempotency-Key`. `202` with `UploadAcceptedDto` and a `Location` header pointing to the version detail. | Active `ADMIN` or `MEMBER`. Creates a document with a pending first version. |
| `GET /organizations/{o}/documents/{d}` | `200` with `DocumentDto`. | Require document visibility. |
| `POST /organizations/{o}/documents/{d}/versions` | Multipart `file` and `Idempotency-Key`. `202` with `UploadAcceptedDto` and `Location` for version detail. | Owner or active `EDIT` grant. Queues an immutable version. |
| `GET /organizations/{o}/documents/{d}/versions` | `200` with a page of `VersionDto`. | Enforce document and per-version visibility. |
| `GET /organizations/{o}/documents/{d}/versions/{v}` | `200` with `VersionDto`. | Verify organization, document, version parent, and per-version visibility. |
| `GET /organizations/{o}/documents/{d}/versions/{v}/content` | `200` attachment with trusted media type, sanitized `Content-Disposition`, and `X-Content-Type-Options: nosniff`. | Serve a complete body only for an authorized `AVAILABLE` version of an active document. Otherwise use the hidden-resource response. |
| `PUT /organizations/{o}/documents/{d}/grants/{u}` | `GrantRequestDto`. `204` for creating a grant or setting its permission. | Owner only. Target must be an eligible active member in the same organization and distinct from the owner. |
| `DELETE /organizations/{o}/documents/{d}/grants/{u}` | `204` after removing the grant or if the grant is already absent. | Owner only. Scope the deletion by organization and document. |
| `DELETE /organizations/{o}/documents/{d}` | `204` after archival. | Owner only. Subsequent document reads and repeated archive requests return the hidden-resource response. |
| `GET /organizations/{o}/audit-events` | `200` with a page of `AuditEventDto`. | Active organization member with a future audit permission. Apply audit field redaction to every event. |

### DTOs and paging

| DTO | Fields |
| --- | --- |
| `DocumentDto` | `id`, `organizationId`, `title`, `createdAt`, nullable `latestAvailableVersionId` |
| `VersionDto` | `id`, `documentId`, `versionNumber`, `filename`, `mediaType`, `sizeBytes`, `state` (`PENDING_SCAN`, `AVAILABLE`, `REJECTED`, `FAILED`), `createdAt`, nullable `availableAt` |
| `UploadAcceptedDto` | `documentId`, `versionId`, `state` (`PENDING_SCAN` at acceptance) |
| `GrantRequestDto` | `permission` (`READ` or `EDIT`) |
| `AuditEventDto` | `id`, `action`, `outcome`, `occurredAt`, `actorKind`, nullable `actorId`, nullable `documentId` subject to redaction |
| `Page<T>` | `items`, nullable `nextCursor` |

Default `limit` to 25 and cap it at 100. Use authenticated encryption for opaque cursors and bind them to the actor, organization where applicable, query, and ordering. Sort documents by `createdAt` then `id` descending, versions by `versionNumber` descending, and audit events by `occurredAt` then `id` descending. Reapply authorization at each page and reject invalid cursor parameters with `400`. Omit total counts in v1.

### Upload limits, retries, and errors

Require a UUID `Idempotency-Key` for upload requests. Bind it to actor, organization, operation, and a fingerprint of validated metadata and content. For a recorded replay, compute the fingerprint from the bounded request body and recheck authorization before returning the original `202` and `Location`. Reusing the key with different content, or while the first attempt is still processing, returns `409`. Sprint 3 defines and tests the key retention window, file type allowlist, byte limits, and client retry timing.

Return generic errors as `application/problem+json`, using `type`, `title`, `status`, and an opaque `requestId`. Use `about:blank` or a stable problem type. An optional `violations` array contains approved field names and stable codes for invalid input. Never return stack traces, provider errors, storage locators, or forbidden identifiers. [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html)

| Status | Contract |
| --- | --- |
| `400` | Malformed input, invalid cursor, or missing required upload key. |
| `401` | Missing, expired, or invalid application session on a protected API. |
| `403` | CSRF failure, or forbidden organization operation on a organization the actor is permitted to discover. |
| `404` | Generic undisclosed target. Return the same problem for missing, forbidden, or state-hidden resources. |
| `409` | Active or mismatched upload replay. |
| `413` | Upload exceeds the configured size bound. |
| `415` | Unsupported request or detected file media type when identified during ingestion. A later scan or validation rejection is represented by the version state. |
| `429` | Applicable rate limit exceeded. Supply `Retry-After` when a retry window is known. |
| `503` | Required dependency unavailable before response commitment. Terminate an interrupted download after commitment and record the operational failure. |
