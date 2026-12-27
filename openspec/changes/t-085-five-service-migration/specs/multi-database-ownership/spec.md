## ADDED Requirements

### Requirement: Five fresh logical databases with separate roles
Each owner SHALL use one PostgreSQL 17 database with distinct runtime and migration identities. Neither identity SHALL access another service database.

#### Scenario: Own database
- **WHEN** each owner runs the reviewed migration job and starts its service
- **THEN** the migration succeeds and runtime business reads and permitted writes work without migration secrets

#### Scenario: Cross-database attempts
- **WHEN** each of five runtime and five migration roles attempts all four foreign connections
- **THEN** all 20 runtime and all 20 migration attempts fail

#### Scenario: Runtime escalation
- **WHEN** a runtime user attempts schema creation, migration history edits, role escalation or extension installation
- **THEN** every attempt fails with no change

### Requirement: Reproducible isolated histories
The release SHALL preserve V1–V49 byte-for-byte, initialize five independent Flyway histories without automatic baselining and match design Appendix B before transport additions.

#### Scenario: Fresh starts and restart
- **WHEN** the five empty databases are provisioned twice independently and each installation is restarted
- **THEN** both produce the same 77 domain tables, 79 local FKs, 281 domain indexes (282 with vector) and four user triggers with validated histories and no duplicate effects

#### Scenario: Trigger behavior
- **WHEN** Board key allocation and Auth session operations exercise the V15 and V46 triggers
- **THEN** results match the isolated reference including conflicts and rollback

#### Scenario: Unsafe history
- **WHEN** a change rewrites a protected migration, reuses a version across locations or skips an owned baseline
- **THEN** CI or startup fails before the release can accept traffic

### Requirement: Soft references and deferred cascades
Notification SHALL retain user identifiers without any of the six cross-database cascades. No service SHALL use foreign database joins or foreign tables.

#### Scenario: Scoped recipient
- **WHEN** a permitted notification targets an eligible member
- **THEN** only that member sees the notification in the intended workspace

#### Scenario: Unverified recipient
- **WHEN** a user reference is missing, out of scope or cannot be verified
- **THEN** delivery is withheld and no cross-store cleanup or unauthorized disclosure occurs

#### Scenario: Deferred erasure
- **WHEN** a caller attempts to delete an account or workspace before the deletion wave is verified
- **THEN** the request is denied and all five databases retain their domain state

### Requirement: Extensions and clustering ownership
All five databases SHALL support pgcrypto, Board SHALL support pg_trgm and GitCI SHALL own failure clustering with and without optional vector support.

#### Scenario: Full extensions
- **WHEN** all required extensions and vector are installed
- **THEN** Board search and GitCI clustering pass their PostgreSQL tests

#### Scenario: Missing required extension
- **WHEN** pgcrypto is absent or Board lacks pg_trgm
- **THEN** provisioning or readiness fails and traffic stays closed

#### Scenario: Optional dependency absent
- **WHEN** vector or the embedding provider is unavailable
- **THEN** GitCI uses the deterministic fallback without blocking signed ingestion
