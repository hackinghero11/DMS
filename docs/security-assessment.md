# Folio Sprint 5 security assessment

This report covers the Sprint 5 baseline. The [Sprint 6 review](threat-model.md#sprint-6-lifecycle-and-link-review) and [current verification log](PROGRESS.md) cover lifecycle and external link changes.

19 December 2026 · Development environment · Local filesystem and MinIO

This review covers source and migrations, authenticated integration tests using synthetic data, browser workflows and package checks. It does not certify production security. No independent penetration test, live malware detection test, real AWS assessment or compliance attestation was performed. Use the [threat model](threat-model.md), [policy](security.md) and [verification log](PROGRESS.md) alongside this report.

Review criteria included the [OWASP Top 10 for 2025](https://owasp.org/Top10/2025/), [logging guidance](https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html) and [file upload guidance](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html). The priority labels below describe local remediation priorities. Docker Scout package severities are tool results and do not establish exploitability.

## Findings and decisions

| Priority and area | Verified observation | Action and evidence |
| --- | --- | --- |
| High · supply chain | Docker Scout identified CVE-2026-150246 in Ubuntu shadow 1:4.13+dfsg1-4ubuntu3.2 in the original Java 21 image. Pulling the current base retained that version. | Upgrade login and passwd during the build. Confirmed 1:4.13+dfsg1-4ubuntu3.4 by dpkg. Also update installed utility packages with available fixes. See scan results below. |
| High · file handling and availability | The upload path checked size and type but had no malware verdict gate. Transfers lacked per-account quotas. | Apply account counters to uploads, versions and content reads. Optional ClamAV runs before reservation. Protocol tests exercise clean, detection, truncated and error replies. Integration tests exercise blocked files and versions with a test double. Live scanner behavior remains unverified. |
| High · access control design | Existing additive folder grants would defeat a direct-grant-only restriction on a nested item. A generic audit list would reveal private activity. | Prevent nested placement at high classifications, revoke incompatible grants atomically, check current access in search and audit SQL. Tests cover anonymous PUBLIC access denial, owner changes, peer downgrade denial, hidden pagination, export redaction, organization member and administrator denial. |
| Medium · logging and alerting | The previous event store captured successful resource changes but lacked correlated authentication and denial records. | Add per-request correlation, fixed outcomes, login, refresh, session and denial events. Assert request identity across HTTP and database events. Keep session IDs, tokens, user-supplied paths, tag values, filenames and content out of events. Establish external monitoring before production. |
| Medium · configuration and authentication | Refresh lacked its own rate limit. API responses lacked explicit referrer and feature policies. | Limit refresh by peer. Retain BCrypt, active session checks, replay revocation, CSRF and same-origin policy. Add no-referrer and restricted browser features. Keep production cookie flags enabled. Deploy the SPA with its own CSP, HSTS and frame protections. |
| Medium · injection and exceptional conditions | Search requires dynamic ordering and filtering. Scanner responses and exception details could contain sensitive or untrusted data. | Only fixed sort choices and predefined columns reach SQL text. Bind user values and escape literal LIKE characters. Constrain tags and ranges. React renders text without HTML interpolation. Return generic problems with a server UUID. Never echo clamd replies or expose signed storage links. |

## Automated evidence

- PostgreSQL, Redis and HTTP integration coverage includes replay, revocation, directory roles, tenant isolation, inherited ACLs, ID-based access, versions, staging, search and audit. See the [progress log](PROGRESS.md) for commands and the browser reruns.
- The Windows symlink test skipped on that platform. Both local filesystem tests ran successfully in a separate Linux Java 21 container.
- npm audit reported zero known vulnerabilities. A local text scan for common JWT, private-key, GitHub, AWS and hardcoded credential patterns returned no matches. Git ignores the local environment file. This narrow working-tree check does not cover history, remote secrets, binary files or arbitrary credential formats.
- Docker Scout indexed 373 packages in the final local linux/amd64 image (digest prefix 9eacd3d4786e). The initial high finding was cleared. A subsequent utility patch reduced the 38 medium and 6 low findings to **26 medium and 3 low across 12 Ubuntu source packages**, including GnuTLS, GCC, glibc and Kerberos. The final image had **0 critical and 0 high** findings. Scout's `--only-fixed` filter returned no remaining packages at scan time. Rebuild with refreshed layers, rescan and triage residual findings before release. This scan does not cover the deployment host or all service images.
- A loopback check of the protected organizations route returned 401 for unauthenticated GET and preflight, with no unrelated-origin allow header. The GET included CSP, MIME, frame, cache, permissions, referrer and request correlation headers.

## Residual risks and deployment gates

1. Enable and validate [private ClamAV](storage.md#optional-clamav-scanning) where required. The default leaves scanning off. Limit ingress body size, time and bandwidth, bound staging space and scanner resources, verify signatures and use encrypted private transport. A clean verdict cannot guarantee safety. Old objects remain unchanged.
2. Authentication uses one signing key and basic Redis windows. MFA, managed key rollover and distributed abuse controls remain open. Test proxy address handling, external mail, production TLS, backup restoration and provider permissions in the target environment. Keep secrets outside source control, mask logs and restrict access to environment inspection. Never log API query strings containing search terms or owner email.
3. A database administrator can bypass application immutability. A compromised runtime can insert misleading events. Denial logging is best effort and subject to storage exhaustion. No retention schedule, signed archive or independent sink exists. Monitor disk use and denial volume. Establish segregated retention and restrict export handling. The tenant view represents current access. It deliberately omits global security activity and inaccessible or deleted targets. Grant changes identify the resource but do not retain a complete per-recipient diff.
4. Authorization cannot recall saved files or exported pages. Downloads recheck access in chunks. Account and organization changes discard workspace state, but already rendered information can persist until the next refresh. Offset paging can shift during writes. Validate query plans and capacity at enterprise scale. No timing side-channel guarantee is made.

## Manual VAPT test plan

These are proposed checks for an authorized, isolated environment with disposable data. Record the build digest, tester, date, synthetic roles, expected and observed outcomes and sanitized request IDs. Do not retain file contents, email links, tokens or cookie values in evidence.

| Case | Procedure | Pass criterion |
| --- | --- | --- |
| Identity and CSRF | Use two synthetic sessions, reset one account's password and retry its old session. Repeat a state-changing request without the CSRF header and check the deployed frontend origin policy. | Old credentials fail, missing CSRF is rejected, unrelated origins cannot read authenticated responses. |
| Isolation | Use an owner, admin and ordinary member in two tenants. Search for a known private test tag, change pages and try metadata, historical content, audit and export before and after sharing and revocation. | No hidden target, count, parent, version or event appears. Only currently authorized rows remain. |
| Classification | Start with a group folder and a delegated reader. Attempt high classification in the folder, move to root, tighten the policy and then lower it. Repeat using a collaborator. | Nested classification conflicts, incompatible grants disappear, downgrading restores none, collaborators cannot relabel. |
| Scanning and storage | In a designated scanner lab use an approved harmless antivirus test fixture and a clean control, then disconnect the scanner. Test document and version uploads against both providers. | Only a verified clean control is published. Rejected or unverified bytes have no download route. Staging cleanup and prior version integrity are confirmed. |
| Browser and input | Use inert markup-like names, literal percent signs in search, invalid dates and unsupported types. Inspect attachment, caching, referrer, frame and MIME headers at the ingress. | Invalid requests fail safely. Valid text stays literal. No internal SQL, paths, stack traces or active content is returned. |
| Audit and operations | With a dedicated test identity verify runtime mutation privileges, event redaction, correlation and export scoping. Exercise controlled dependency outages and alert delivery. | Required event failures prevent publication. Denial logging failures are observable without secrets. Rate-limited and unavailable responses remain generic. |
