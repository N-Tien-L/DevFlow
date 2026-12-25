# Local service isolation rehearsal

Run `scripts/split/check.sh` with Docker Compose, Bash, Python 3, OpenSSL and
GNU timeout. It uses a local JDK 21 when available and otherwise runs the Gradle
steps through the repository's JDK 21 test container. Set `BASE` to the protected integration commit if
`origin/develop` is unavailable. The script checks migration bytes, builds the
six archives, exercises runtime dependency failures and runs disposable
PostgreSQL 17 clusters with and without vector. It does not start the comparison
application. Run the full backend suite separately in the same checkout to
avoid replacing classpath resources underneath a running test.

For a single plain PostgreSQL run after `./gradlew :splitBootJars` in
`backend/`, run `scripts/split/rehearse.sh` from the root. Each run creates a
unique project, a private temporary directory for random secrets, internal
networks and a new volume. The script deliberately corrupts its own test
cluster at the end and removes the project. Never reuse that volume. No
business endpoint or host port is enabled. RabbitMQ and Redis run for
infrastructure checks only. The web and mobile clients cannot log in yet.

## What the checks cover

- The gateway has no domain code or data source. The five owner executables
  include exactly one implementation each. Actuator health is exposed
  on internal port 8081. The application port 8080 has no business routes.
  Flyway validation completes before either port opens.
- The offline job creates five databases and ten scoped logins. Each one-shot
  migration container receives its own migration password. Each application
  receives just its runtime password. Metadata lives in the history schema.
  The shared Flyway callback selects `public` for transactional domain DDL.
  Use explicit schema names in any non-transactional DDL.
- The SQL files represent empty owned schemas from the PostgreSQL 17 catalog
  at `f8c7b41c`. They were derived by applying the immutable comparison SQL in
  order, exporting each owner's tables without ACLs or owners, restoring the
  Board and Auth trigger functions, dropping the six Notification references
  to users and preserving the conditional GitCI vector path. No rows are copied.
  See the T-085 design, Appendix B, for the inventory.
- Testcontainers checks both role matrices, comparison isolation, DML grants,
  DDL denial, trigger conflict and rollback, multi-assignee inserts and
  repeat migration. Compose checks six JVM identities, health, the live pool
  counts, catalog counts, isolated Board restart and restart of all six apps.
  At the end AI must refuse readiness without pgcrypto and Board must fail
  startup after a history checksum change.

## Private bootstrap

The rehearsal supplies fresh credentials. For a persistent test cluster keep the
same project name, password files and volume across restarts. Run the following
from the repository root after setting `COMPOSE_PROJECT_NAME` and `SPLIT_SECRETS`
and building the archives. The secrets directory must be private. Each login
has its own file named for the role. The `admin` file supplies the PostgreSQL
password. The `broker` file contains RabbitMQ configuration with default_user
and default_pass. The `cache` file contains a Redis requirepass directive.
See `rehearse.sh` for the exact formats. Never commit these files.

```sh
docker compose -f compose.split.yml build
docker compose -f compose.split.yml up -d --wait postgres
docker compose -f compose.split.yml run --rm --no-deps provision
docker compose -f compose.split.yml up -d --wait
```

The provision job can resume incomplete setup. It preserves existing passwords
and rejects privileged roles. Ordinary restarts only require the last command.
This is a local test configuration. It makes no durability guarantee for broker
or cache data. Do not run the destructive rehearsal on a persistent project.

| Service setting | Constraint |
|---|---|
| `DB_HOST`, `DB_PORT` | Default to postgres and 5432 |
| `DB_NAME` | Optional assertion, must equal the executable's fixed database |
| `DB_SSLMODE`, `DB_SSLROOTCERT` | Local default disable. For verified TLS use verify-full and a mounted CA file |
| `DB_PASSWORD_FILE` | Defaults to /run/secrets/db_password |
| `DB_POOL_SIZE` | Positive, capped by the owner's approved maximum. Minimum idle is one |

## Remaining external prerequisite

With a DNS-validated certificate for the private test host, run
`scripts/split/tls-preflight.sh HOST PRIVATE_IP LEAF_PEM INTERMEDIATE_CHAIN_PEM`
on the target network. This assumes an RFC 1918 or IPv6 ULA address.
The leaf must remain valid for more than 24 hours. It checks the resolved address, server purpose, hostname
and chain against the local trust store. It does not request a certificate,
change DNS, check device trust or open ingress. Keep ingress closed through
the restricted bootstrap and verify device trust separately.
