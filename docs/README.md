# Secure Enterprise Document Management System

Sprint 4 adds immutable versions, document sharing, archival, SMTP verification and password recovery to the Folio workspace. Use the [repository README](../README.md) for local setup and the [progress log](PROGRESS.md) for verification results.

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
| [Progress](PROGRESS.md) | Work completed, verification results, and open decisions |

For repository-wide implementation and verification rules, see [AGENTS.md](../AGENTS.md).
