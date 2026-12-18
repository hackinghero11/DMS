# Sprint 4 threat model and security review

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
- A correct permission check alone cannot recall in-flight bytes. Rechecks bound the authorization window. See [remaining risks](limitations.md). No audit browsing or exceptional administrative access was introduced.
