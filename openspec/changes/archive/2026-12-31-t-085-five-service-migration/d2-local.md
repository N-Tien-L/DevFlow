# D2 local acceptance record, 25 December 2026

Comparison commit `f8c7b41c`, PostgreSQL 17, Temurin 21 and Docker Compose.
The [rehearsal guide](../../../../scripts/split/README.md) describes how to rerun
the checks. These observations cover process and schema isolation on a
development host. They do not establish hosted performance or product readiness.

| Check | Observed result |
|---|---|
| Comparison | Historical D1 run counted 3,145 tests, 3,144 passed, one skipped. The 357 source files at that commit were counted separately. |
| Pre-review verification | A clean isolated JDK 21 build ran 73 Gradle tasks in 10m56s, including check, boundaries and all six split archives plus the comparison archive. 3,146 tests passed, one skipped, zero failed. The earlier shared-output Flyway resource read failure did not reproduce in the targeted or clean run. Frontend lint, 886 tests and build passed. |
| Dependencies | All six injected violations failed as expected, including HikariCP on the compile classpath, Hibernate, R2DBC and a service importing the comparison app. Six executable archives and six separate image identities passed inspection. |
| Identities | Each role reached its own database. All 20 runtime attempts and all 20 migration attempts against foreign databases returned SQLSTATE 42501. All 20 attempts to connect to postgres and template1 were denied. The comparison role reached its reference database and was denied on all five split databases. |
| Schema | Both installations had 77 domain tables, 79 local FKs and four user triggers. Plain PostgreSQL had 281 indexes. GitCI added one HNSW index with vector. |
| Privileges | No runtime schema creation, permanent or temporary DDL, migration history writes, role switching or extension installation. Domain DML and sequence grants checked. Unqualified test DDL created tables in public and left only the Flyway table in history. |
| Trigger behavior | Board allocated task numbers, accepted two assignees and rejected renumbering. Auth bound a refresh family to its owner and rejected another owner. Rollback left neither counter nor family rows. |
| Processes | Cold starts took 19 s plain and 20 s with vector in the local JDK run, including offline provisioning twice and excluding image build. The verified pool ceilings were 4/6/4/3/3 with minimum idle one. Board restart retained all five other PIDs. Restarting all six applications passed the same checks. |
| Negative checks | Removing pgcrypto or pg_trgm caused the corresponding service to return 503. Auth rejected the Board database and an oversized pool before binding HTTP. Changing the Board checksum caused startup to exit 1. The fixtures were discarded. |
| CI | The local split workflow passed end to end, including both extension profiles. GitHub execution remains pending publication. |

## Review remediation

| Findings | Local verification |
|---|---|
| D2-P1-001, D2-P1-002 | Resumed a partially created cluster including an existing role, database and admin-owned history schema. Provisioned twice and repeated migrations without reapplying them. Recreated all containers using the retained volume without provisioning on both PostgreSQL profiles. |
| D2-P1-003 | Verified the checked-out SHA in a temporary main branch with an additional migration on develop. The previous fallback failed in that fixture. The selected SHA passed and a changed protected file failed. Python tests also reject forbidden directories and missing owners. |
| D2-P1-004, D2-P1-005 | Comparison initialization rejected relaxed property names, environment aliases, split roles and encoded targets. Literal percent signs passed. Gradle, archive, source import and rendered network checks passed. |
| D2-P2-001 | Verified 8081 Actuator readiness and 404 for that route on 8080. Maximum observed cgroup peaks in MiB in the local JDK rehearsal were Auth 157.2, Board 157.7, GitCI 158.3, AI 159.3, Notification 156.9 and gateway 140.9. These are bootstrap measurements without business traffic. |
| D2-P2-002 | Verified non-root RabbitMQ checks, absence of the broker password variable in PID 1, guest denial and authenticated Redis with persistence disabled, 144 MiB and noeviction. |
| D2-P2-003 | Owned history tests covered parent movement and task deletion, trigram indexes, OAuth client types and handoff, MFA binding, push defaults, mute scope, token uniqueness, vector columns, constraints and HNSW. |
| D2-P3-001 | Included the matrix in the review diff, corrected the controller snapshot and tested certificate expiry rejection with a local CA. Private test addresses remain restricted to RFC 1918 or IPv6 ULA until a VPN range is confirmed. |

The isolated backend build ran 73 tasks in 11m03s with 3,149 tests passed,
one skipped and no failures. After that snapshot was taken, the final pool cap,
database name and partial initialization checks were verified through the
module gate and targeted runs. All 12 targeted Java cases passed, including
both owned-history scenarios. The JDK 21 container fallback also completed
the full split script on a JDK 25 host, taking 19 s for each cold start. Workflow lint and shell lint passed. GitHub execution
and independent re-review remain separate steps.

## Release dependencies

- **No ingress.** A local test CA and a private host mapping exercised preflight
  success, hostname mismatch and wrong address. The real private DNS record,
  DNS-validated certificate and test network remain unverified. Device trust,
  GitHub callback, Expo revision, staging, vault and VPS are still pending.
- **P0-4** requires outsider, forged and revoked identity denial without writes
  or delivery. **P1-1** requires gateway Auth/Board smoke and later Expo
  summary and inbox. **P1-2** requires signed scope and evidence for denied
  routes. None of these business flows has been enabled by the bootstrap.
- P0-1, P0-2, P0-3 and P0-5 remain deferred as described in the design.
  Do not enable account deletion or workspace erasure based on these checks.
