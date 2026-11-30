# DMS engineering instructions

## Sprint scope

- Read the [sprint plan](docs/sprint-plan.md) and [progress log](docs/PROGRESS.md) before changing the repository. Implement only the sprint and changes the user requested.
- Inspect existing code, configuration, migrations, tests, and local changes before editing. Preserve working behavior, supported data, public contracts, and unrelated user changes.
- Read the relevant [engineering documents](docs/README.md). Update the affected designs and API contract in the same change whenever behavior, security, schema, or interfaces change.

## Architecture and contracts

- Build a modular monolith with Java 21, Spring Boot and Spring Security. Keep business modules organized by capability. Within a module, use HTTP adapters and DTOs, application use cases, domain policies, and infrastructure adapters. Keep controllers thin and entity classes out of HTTP responses.
- Access another module through its published application interface or events. Keep each command's transaction boundary in the owning application service. Treat PostgreSQL as authoritative for accounts, sessions, access, and document state, Redis as rate-limiting infrastructure, and local or S3-compatible storage as private binary storage.
- Use explicit input and output DTOs, bounded validation, and parameterized queries. Keep the versioned [API contract](docs/api-contracts.md) aligned with DTOs, responses, and authorization. Preserve compatible behavior for existing clients and records.
- Use versioned Flyway migrations for PostgreSQL schema changes. Never rewrite an applied migration. Use separate migration and runtime roles, disable automatic schema updates, and test clean install and upgrade paths using PostgreSQL.

## Security

- Deny by default. Derive the actor from the authenticated session, check active organization membership, and enforce object-level authorization in application use cases and queries before opening storage or disclosing data. Scope lists, counts, and other derived data before computing or returning them.
- Never expose unauthorized content, metadata, identifiers, existence, storage locators, or secrets in responses, logs, caches, and background jobs. Apply the [security design](docs/security.md) to new paths and exercise cross-organization and same-organization denials.
- Never hardcode secrets or use shared fallback credentials. Inject secrets at runtime, keep storage private, validate uploads before publication, and audit sensitive actions with safe structured fields.

## Verification and closeout

- Run the available build, test, and lint or validation commands for the changed areas. Test successful and denied paths, tenant scoping, migration replay and upgrades, and retry or failure behavior as applicable.
- Record the sprint outcome and the actual commands and results in [PROGRESS.md](docs/PROGRESS.md). Clearly identify failures, skipped checks, and missing prerequisites. Keep later sprints pending until requested.
