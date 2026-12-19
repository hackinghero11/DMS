# Organization management

Sprint 2 uses the existing authenticated account UUID as its actor. An account can belong to multiple organizations. The frontend uses the organization route as its active context so a reload or a separate tab can retain its own selection. Each API request checks current membership using the organization in the route.

## Administrative permissions

| Action | OWNER | ADMIN | MEMBER |
| --- | --- | --- | --- |
| Read organization details, active member directory and active hierarchy | Yes | Yes | Yes |
| Enable external sharing or disable it and revoke external links | Yes | No | No |
| Read and export scoped audit pages | Yes, with current resource access | No | No |
| Issue a MEMBER invitation | Yes | Yes | No |
| Create, rename or deactivate departments and teams | Yes | Yes | No |
| Assign and unassign organization members in the hierarchy | Yes | Yes | No |
| Deactivate an active MEMBER | Yes | Yes | No |
| Deactivate an ADMIN or OWNER | Yes, subject to the last-owner guard | No | No |
| Grant or change an organization role | Yes, subject to the last-owner guard | No | No |

Managers can remove themselves from a group. Another manager must make any assignment adding them to a team or department. This includes organization owners. Group membership can activate existing grants, so review administrative role changes and membership changes as access decisions.

Any authenticated account can create an organization and becomes its first OWNER. Organization roles never grant document permissions. An existing active member keeps their role if they accept an invitation. A reactivated member joins as MEMBER and receives no prior hierarchy assignments.

## ER diagram

All tables below except users are introduced by Flyway V2. Organization-scoped relationships include the organization ID in their keys. Team membership additionally references a department membership in the same department.

```mermaid
erDiagram
    USERS ||--o{ ORGANIZATION_MEMBERSHIPS : holds
    ORGANIZATIONS ||--|{ ORGANIZATION_MEMBERSHIPS : has
    ORGANIZATIONS ||--o{ DEPARTMENTS : contains
    DEPARTMENTS ||--o{ TEAMS : contains
    ORGANIZATION_MEMBERSHIPS ||--o{ DEPARTMENT_MEMBERSHIPS : receives
    DEPARTMENTS ||--o{ DEPARTMENT_MEMBERSHIPS : assigns
    DEPARTMENT_MEMBERSHIPS ||--o{ TEAM_MEMBERSHIPS : qualifies
    TEAMS ||--o{ TEAM_MEMBERSHIPS : assigns
    ORGANIZATION_MEMBERSHIPS ||--o{ ORGANIZATION_INVITATIONS : issues
    ORGANIZATIONS ||--o{ ORGANIZATION_EVENTS : records
    USERS ||--o{ ORGANIZATION_EVENTS : acts
```

| Table | Keys and scope |
| --- | --- |
| organizations | UUID identifier, display name, creation time. |
| organization_memberships | Organization and user primary key. Role and active state. Active-user and owner indexes. |
| departments | Organization and department primary key. Active names unique per organization, ignoring case. |
| teams | Organization, department and team primary key. Composite parent FK. Active names unique per department, ignoring case. |
| department_memberships | Organization, department and user primary key. Composite FKs to department and organization membership. |
| team_memberships | Organization, department, team and user primary key. Composite FKs to team and department membership. |
| organization_invitations | UUID identifier, organization and issuer FK, normalized recipient email, unique SHA-256 token digest, expiry and closure timestamps. One open invitation per organization and email. |
| organization_events | UUID event ID, organization, actor, action, subject and time. Organization mutations and their events commit together. |

## Authorization and lifecycle

- Missing and nonmember organization requests return the same 404. An active member attempting a disallowed operation receives 403. Nested resources must match both their organization and their parent.
- Scoped reads take a shared organization lock. Mutations take an exclusive organization lock, then recheck the actor's current membership. Owner removal or demotion requires another active owner with an enabled account. The organization lock serializes competing owner changes.
- A team assignment requires an active assignment in its parent department. Removing that department assignment disables its team assignments. Deactivating a team or department disables its affected assignments. Removing an organization member disables all their assignments and closes outstanding invitations addressed to or issued by that member.
- Issuance returns a 256-bit invitation code once. Only the digest is stored. The code expires after 48 hours and is accepted once by a signed-in account with the matching email. Reissuing closes the earlier code. Acceptance rechecks the issuer's current authority. Invalid, expired, replaced, consumed or wrong-recipient codes return the same 404.
- Administrators share codes privately with intended recipients. Invitation acceptance requires a verified matching account email. Signup verification and password recovery use SMTP. Administrators still deliver organization invitation codes separately. Keep codes out of URLs, browser storage and logs.

See the [API contract](api-contracts.md#sprint-2-organizations) for paths and pagination.
