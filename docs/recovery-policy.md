# Administrative recovery policy

Organization administration is separate from access to content. There is no administrative read override, impersonation route, ownership transfer endpoint or recovery token in the MVP.

1. For lost credentials, use verified mailbox recovery. Successful password reset ends existing sessions. For an inactive membership, have an authorized manager confirm identity and re-invite the original account through the normal flow. A different account with a similar address has no ownership rights.
2. A returning owner regains their existing tree. Review its direct, group and delegated grants. Former direct recipient grants and outgoing delegated grants cleared by membership removal must be issued again. Owner-issued grants can remain active during an owner’s absence.
3. If the original owner cannot return, retain the private data and open a restricted recovery case with the data custodian. Record the requester, business need, organization, minimum approved scope and independent security and data-owner approvals. Do not share credentials, add broad directory grants, read object storage directly or edit production ACL rows as a workaround.
4. Without a reviewed recovery mechanism, the resource remains inaccessible to administrators unless already explicitly authorized. A future exceptional transfer must preserve versions, re-evaluate shares, record before and after authority, notify affected parties and receive independent review. Disaster recovery restores paired database and binary backups with the same access rules.

See [effective access](security.md#resource-authorization) and [limitations](limitations.md).

## Recycle bin

An active document owner can recover an archived document before its deadline through **Recycle bin**. A collaborator with DELETE cannot recover or permanently delete it. Recovery always uses the original owner's private root with previous direct and link shares closed. Re-share explicitly after checking classification. An inactive membership does not pause the deadline. Confirm retention settings and backup policies before deployment. A permanent removal request cannot be reversed through the application.
