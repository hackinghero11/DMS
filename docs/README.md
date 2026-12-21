# Folio engineering handbook

Start with [Sprint 8 release notes and validation](release.md), [Linux and cloud deployment](deployment.md), [backup and recovery](backup.md), [demo](demo.md) and [load results](performance-8.md).

Sprint 7 covers [performance, operations and physical storage](performance.md). Sprint 6 introduces [document recovery and controlled sharing](api-contracts.md#sprint-6-lifecycle-and-sharing). Sprint 5 adds owner-controlled document governance, advanced search and a scoped audit dashboard. Sprint 4 adds immutable versions, document and folder ACLs, group sharing, archival, SMTP verification and password recovery to the Folio workspace. Use the [repository README](../README.md) for local setup and the [progress log](PROGRESS.md) for verification results.

| Document | Contents |
| --- | --- |
| [Requirements](requirements.md) | Product scope, acceptance criteria, and release requirements |
| [Architecture](architecture.md) | Module boundaries, layers, runtime components, and storage workflow |
| [Database design](database.md) | PostgreSQL model, integrity constraints, and Flyway strategy |
| [Security design](security.md) | Trust boundaries, authorization policy, and verification cases |
| [API contracts](api-contracts.md) | Authentication, account recovery, organization, document, version and sharing endpoints |
| [Organizations](organizations.md) | Organization role matrix, ER diagram, invitation and membership lifecycle |
| [Document storage](storage.md) | Local filesystem and MinIO deployments, AWS configuration, and recovery |
| [Sprint plan](sprint-plan.md) | Sprint boundaries, dependencies, and exit criteria |
| [Frontend experience](frontend.md) | Sprint 4.5 startup, shortcuts, screenshots and supported actions |
| [MVP demonstration](mvp-demo.md) | Two-browser walkthrough, upgrade steps and expected outcomes |
| [Security assessment](security-assessment.md) | Sprint 5 review findings, test evidence, deployment risks and manual verification plan |
| [Threat model](threat-model.md) | Authorization matrix, reviewed cases and mitigations |
| [Administrative recovery](recovery-policy.md) | Lost ownership, reactivation and exception policy |
| [Known limitations](limitations.md) | Remaining data, availability and release risks |
| [Sprint 6 review](sprint-6-review.md) | Reproduced findings, fixes, tests and remaining limits |
| [Sprint 8 review](sprint-8-review.md) | Backup correctness, restoration isolation, frontend query cost and regression evidence |
| [Sprint 7 review](sprint-7-review.md) | Reproduced findings, fixes and release decision |
| [Performance](performance.md) | Sprint 7 workload, query analysis, metrics and operational limits |
| [Progress](PROGRESS.md) | Work completed, verification results, and open decisions |

For repository-wide implementation and verification rules, see [AGENTS.md](../AGENTS.md).
