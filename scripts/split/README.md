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
cluster at the end and removes the project. Never reuse that volume. No host port is published. RabbitMQ carries durable task and GitCI events.

## Demo stack with the web UI

`compose.split.web.yml` adds the web app, TLS and Auth's way out to Turnstile on
top of the private stack. `demo.sh` runs both as the project `devflow-demo`:

```sh
scripts/split/demo.sh build   # compile the services in the JDK 21 container
scripts/split/demo.sh up      # https://devflow.localhost:8443
scripts/split/demo.sh seed    # three users, two workspaces, one board
scripts/split/demo.sh stop    # keeps all data
```

- Credentials, the certificate and the generated passwords live in
  `~/.local/state/devflow-demo/secrets`, which only you can enter. Losing them
  while the database volume exists locks the services out, so `up` refuses then.
- The certificate is self-signed for `devflow.localhost`. Accept it once in the
  browser, or import `tls_fullchain` into the profile used for the demo.
- `web` publishes the app and `mailpit` publishes the demo inbox, both on loopback.
  Neither can open connections to the internet. Only `auth` joins the `egress` network, `gitci` when you turn on
  the log download or the GitHub App below, and `notification` when you turn on real email. Only `ai` joins `ai-egress` and only `notification` joins `chat-egress`, which are internal
  by default. `verify_stack.py --web` refuses anything else, and refuses the base stack with any of it.
- The bot check uses Cloudflare's published test keys, which let everybody
  through. `verify_stack.py` refuses them for any host outside `.localhost`.
  For a real host set `DEVFLOW_TURNSTILE_SITE_KEY` and replace `auth_turnstile`.
- Verification and password emails stay in the inbox at `http://127.0.0.1:8026`, in
  memory only. Everybody who can open that page can use the links in them. Alert emails and digests go there too.
  See [Real email](#real-email) to send them. Without real email, set `DEVFLOW_ALERT_MAIL_HOST=` (empty) to
  send no alerts. They then stay queued. With real email, alerts go out as well.
- Registration skips the check for a mail server of the address, because demo addresses
  have none. `verify_stack.py` requires `DEVFLOW_MAIL_DOMAIN_CHECK=true` for any host
  outside `.localhost`.
- Without a provider key, CI failure summaries come from the labelled deterministic fixture. Board
  drafts and task breakdown give a fixed offline answer (a draft says "offline mode" in its
  summary). To use a provider for all of them, put its key in the
  secret file and open AI's way out, then start again:

  ```sh
  install -m 0444 <file-with-the-key> ~/.local/state/devflow-demo/secrets/ai_provider_key
  scripts/split/demo.sh stop
  DEVFLOW_AI_OFFLINE=false scripts/split/demo.sh up
  ```

  `DEVFLOW_AI_PROVIDER` names the owner of the key: `gemini` (default) or `openai`. An empty
  file means no provider, and AI says so once in its log. The models and the server have the names of
  `docker-compose.yml`: `GEMINI_MODEL`, `OPENAI_MODEL`, `OPENAI_BASE_URL` (without `/v1`), `AI_CHAT_MODEL`,
  `AI_QA_MODEL`, `AI_BREAKDOWN_MODEL`, `AI_CI_SUMMARY_MODEL` and `DEVFLOW_AI_{SUGGESTEDFIX,AICHECKLIST,TASKSUMMARY,BOARDDRAFT}_MODEL`.
  Compose also reads them from `.env` in the repository root, so models that you set there for the monolith apply here too. `verify_stack.py` accepts plain HTTP only for an address
  in 10.0.0.0/8, 172.16.0.0/12 or 192.168.0.0/16, because the key travels with every request. Never put the key in a variable.
  AI refuses to start with a key while `SPLIT_AI_DETERMINISTIC_FIXTURE=true`; `demo.sh` sets the
  flag only without a key. Failed CI runs that are still waiting are then summarized too.
- MCP is closed until you say who may use it. Set `MCP_APPROVED_USERS` to user IDs separated by commas, or to `*`
  for every active account, when you run `demo.sh up`. An account outside the list gets the same 401 as a wrong token.
  Clients then use `https://devflow.localhost:8443/sse` with a personal access token, see `docs/MCP_CLIENT_SETUP.md`.
- `apps` uses the range `10.213.85.0/24`, because the gateway believes
  `X-Forwarded-For` from one fixed address. Docker assigns its own networks from
  172.16.0.0/12 and 192.168.0.0/16, so this one stays out of both. If it still collides,
  set `DEVFLOW_APPS_PREFIX` and the matching `DEVFLOW_SPLIT_TRUSTED_PROXIES`.
- The recovery commands below check the stack without `--web` and refuse this overlay in `COMPOSE_FILE`. Leave
  `COMPOSE_FILE` unset: a backup then covers the five databases and starts the same containers again. After a restore
  into a new project, `up` with the overlays adds the web UI. Attachments and the inbox are in neither.
  Only a [public host](#public-host) backs up attachments.

### Deleting a workspace or an account

Auth ends all access at once, answers 202 and then lets every other service erase its data, twice and at least
3 minutes apart. A service that is down is tried again without end, at least every 5 minutes. The web UI says that the
rest follows later (`VITE_SPLIT_STACK` in `frontend/Dockerfile.split`). This lists what is still open:

```sh
docker compose -f compose.split.yml exec -T postgres psql -U postgres -d devflow_auth -c "
  SELECT j.kind, j.created_at, s.participant, s.passes, s.attempts, s.next_attempt_at
    FROM split_erasure_jobs j JOIN split_erasure_steps s ON s.job_id = j.id
    WHERE s.passes < 2 ORDER BY j.created_at, s.participant"
```

Before going back to a version without these deletions, stop the gateway, because nothing else keeps users from deleting
more, and wait until the query returns no row. The other services must keep running until then. If one of them is broken
and you cannot wait, its open erasures stay stored but do not run, and go on once the newer version is back.

### Deleting a task or a board

Board deletes at once and cannot undo it. GitCI and AI then remove their references through
`task.references_removed`, also after an outage, and store the IDs in `split_removed_tasks` so that
no late webhook or replayed event links the task again. Never empty that table. When upgrading from a stack without this event, start
GitCI and AI before Board, and Board before the gateway.

A removal that fails five times in GitCI or AI goes to quarantine, and the references stay there until you
replay it (see "Replaying a quarantined event"). Grafana shows it under "Quarantined events and uncertain AI
jobs", but no alert fires. This lists what is left; run it for `devflow_gitci` and `devflow_ai`:

```sh
docker compose -f compose.split.yml exec -T postgres psql -U postgres -d devflow_gitci -c "
  SELECT 'quarantined' AS state, event_id, workspace_id, aggregate_id, sequence_number, reason
    FROM split_transport_quarantine WHERE event_type = 'task.references_removed' AND replayed_at IS NULL
  UNION ALL
  SELECT 'parked', event_id, workspace_id, aggregate_id, sequence_number, NULL
    FROM split_transport_parked WHERE event_type = 'task.references_removed'
  ORDER BY workspace_id, aggregate_id, sequence_number"
```

Before going back to an older GitCI or AI, stop the gateway, because no switch closes only these two actions, and wait
until all of this holds. An older version does not know the event: it quarantines it or leaves it in the queue.

1. Board has no `PENDING` row in `split_transport_deliveries`. This only means that the broker has the events.
2. The queues `devflow.split.q.gitci` and `devflow.split.q.ai` are empty, unacknowledged messages included
   (`docker compose -f compose.split.yml exec -T rabbitmq rabbitmqctl -q list_queues name messages`).
3. The query above returns no row in either database.

## Public host

`scripts/split/hosted.sh` runs the stack with a real domain, or behind a Cloudflare Tunnel. The steps are in
[docs/DEPLOY_SPLIT.md](../../docs/DEPLOY_SPLIT.md). What differs from the demo:

- `compose.split.hosted.yml` publishes port 443 and nothing else, puts attachments on their own host name with TLS, leaves the
  inbox out, restarts services after a crash or a reboot, and runs `devflow-split-<service>:<commit>` images that were built or loaded
  before. `hosted.sh` compares their IDs with the ones it recorded.
- `verify_stack.py --hosted` refuses every demo part on a name outside `.localhost`: published Turnstile keys (site key and secret),
  Mailpit, a stack without SMTP, the mail domain check turned off, made-up CI summaries, plain HTTP for files, and a certificate that
  the trust store of the machine does not accept. For a `.test` name, which never exists in public DNS, `DEVFLOW_REHEARSAL_CA`
  may name another authority. Behind the tunnel the port is on loopback, and only then a local certificate and the visitor address
  from `CF-Connecting-IP` are accepted.
- `hosted_env.py` checks the settings file and the secret files, and names problems without their values.
- A backup also stops web and storage and contains the attachments. It reports confirmed attachments without a file.
  `restore` compares names, sizes and contents with the set before any service starts.
- A set of a public host names its commit and images. `restore` refuses every other commit, because an older or newer release may not
  know the events and the schema of the set even when its migrations are the same.
- Plain dumps are written to `tmp` in the private directory, never to a `/tmp` in memory. Backup and restore check the free space first.
- `up` compares the mounted files with the start of each container and restarts the services whose secret or configuration changed.
- `upgrade` starts consumers of a new event before its producer: Auth, Notification, GitCI, AI, Board, gateway, web. `rollback` stops
  web, waits until it has seen twice that no event is unsent, queued, parked or quarantined, then starts Board before the others. No
  answer from PostgreSQL or RabbitMQ counts as a refusal.
- A command that fails half-way says what is true now and names one next command. Notes in the private directory hold what it needs for that, see
  `noted` in `hosted.sh`. `test_hosted_kill.py` kills each command before every change it makes and follows `status` from there.
- After a rollback the databases keep the migrations of the newer release. Flyway ignores versions above its own, so the older services
  start. On a public host `recovery.py` lists such migrations and accepts them in a backup and a restore. It still refuses a missing, changed,
  failed or older unknown one, and the demo stack accepts none.

## Metrics

Each service and the gateway answer `/actuator/prometheus` on their internal management port 8081, with JVM,
connection pool, HTTP and `devflow.*` figures. Port 8080 and the web edge serve no actuator path.
`compose.split.metrics.yml` adds Prometheus and Grafana to the demo. It is off unless you ask for it:

```sh
DEVFLOW_METRICS=true scripts/split/demo.sh up   # repeat the variable for status
```

- Grafana: `http://127.0.0.1:3001`, user `admin`, password in
  `~/.local/state/devflow-demo/secrets/grafana_admin_password`. The dashboard "DevFlow split services" opens first.
- Prometheus: `http://127.0.0.1:9090`. "Status", "Targets" shows whether each service answers.
- Set `DEVFLOW_GRAFANA_PORT` or `DEVFLOW_PROMETHEUS_PORT` if a port is taken.
- Prometheus keeps one day of samples and at most 256 MB. Grafana keeps nothing across restarts, so change the
  dashboard in `infra/split/grafana/`. The two containers may use 512 MiB together.
- Anybody on this machine can read Prometheus, which has no login.
- `stop` and `reset` remove both, also without the variable. `reset` deletes the samples too.
- The `uri` label is a route of the matrix, or `UNKNOWN`. No label holds an ID or anything else from a request.
- No alert rules come with this stack.

## Deadline alerts

AI looks for open, assigned tasks with a deadline at risk at a quarter past every hour (UTC). For a demo, let it look
every 30 seconds:

```sh
AI_RISK_SCAN_CRON='*/30 * * * * *' scripts/split/demo.sh up
```

Give a task in a "To do" column an assignee and a due date within 24 hours. The assignee and the watchers get one
alert. A second one follows only for another assignee, another due date or a higher severity. This is a HIGH alert.
MEDIUM and LOW are collected into one alert a day, at the digest time of each person or at 09:00 in
`AI_DEFAULT_TIME_ZONE`; `NOTIFICATION_DEADLINE_DIGEST_ENABLED=false` sends them at once.
Upgrade an older stack in the order Notification, Board and GitCI, AI. Roll back AI and Board together, and Notification
last: an older Notification quarantines the alerts of a newer AI.
`AI_RISK_SCAN_ENABLED=false` turns the scan off.

## Ask the project

Project questions are answered with rules and exact task lists. AI is asked only for a question that the rules do not
understand. `DEVFLOW_AI_PROJECT_ASK_ENABLED=false` brings back the earlier chat panel.

## Planning

`DEVFLOW_AI_PLANNING_ENABLED=true` (on by default) looks for similar tasks before it asks AI, asks back when a request is
vague and creates the reviewed tasks at once. Off is the earlier breakdown.

## Deadline-risk labels

`DEVFLOW_AI_RISK_LABELS_ENABLED=true` (off by default) shows the deadline risk of a task and its reasons on the board and
in the project panel. Fixed rules compute it on each read. No AI is called.

## Help in a task

`DEVFLOW_AI_TASK_HELP_ENABLED` (on by default) says what blocks a task without AI, keeps one summary of a task for
the whole team and gives the checklist the description, comments and existing items. Off is the earlier assistant.

## What became of an AI answer

`DEVFLOW_AI_OUTCOMES_ENABLED=true` (off by default) shows three choices below a suggested fix and records what the
person did with it and with an AI checklist. Turning it off keeps the records, and they still expire after 90 days.

## Chat webhooks

Off by default. A workspace admin can then list and delete webhooks, but storing an address
or sending a test message answers 503 `WEBHOOK_SECRET_STORAGE_UNAVAILABLE`, and no message is
queued. To let Notification post to Slack, Discord and Teams from the demo stack:

```sh
scripts/split/demo.sh stop
DEVFLOW_CHAT_WEBHOOKS=true scripts/split/demo.sh up    # keep the variable for the other commands
```

This gives `notification` the key file `chat_webhook_key` and opens `chat-egress` together.
`verify_stack.py` refuses one without the other. `demo.sh` creates the key once. Losing it
makes every stored address unreadable, and the admins have to enter them again.

- The host decides the platform: `hooks.slack.com`, the four Discord hosts, and Teams hosts
  below `webhook.office.com`, `logic.azure.com` and `environment.api.powerplatform.com`. HTTPS
  on port 443 only.
- Every address of the host must be public. The connection uses the address that was checked,
  and redirects are not followed.
- A message is tried up to 5 times within 24 hours. At most 500 wait per webhook, and later
  ones are dropped and counted. After five failures in a row a webhook pauses for a while
  without stopping others.
- A message whose outcome is unknown, for example after a crash while posting, is not sent
  again.

Tried against the real Discord. Slack and Teams have not been tried yet.

## Real email

Off by default. To let Auth and Notification send through an SMTP server that needs a sign-in, for example Brevo:

```sh
install -m 0444 <file-with-the-smtp-key> ~/.local/state/devflow-demo/secrets/smtp_password
export DEVFLOW_SMTP=true DEVFLOW_MAIL_HOST=smtp-relay.brevo.com DEVFLOW_MAIL_USERNAME=<login> \
    DEVFLOW_MAIL_FROM='DevFlow <no-reply@your-domain>'    # keep the variables for the other commands
scripts/split/demo.sh up
```

`compose.split.smtp.yml` gives both services the password file and always uses STARTTLS. The port is 587 unless
`DEVFLOW_MAIL_PORT` says otherwise. Notification joins `egress` for this. Registration then also checks that the domain
of an address has a mail server; `DEVFLOW_MAIL_DOMAIN_CHECK=false` turns that off on `.localhost` only. The server may
limit who can sign in by IP address, so allow the address of the host there.

## Pull request details from GitHub

Off by default, and the pull request tab then answers "not configured". It needs a GitHub App with read access to
*Checks* and *Pull requests*, installed on the repository:

1. Connect the repository in the web app and let GitHub send its ping.
2. Convert the private key of the App and store it:
   `openssl pkcs8 -topk8 -nocrypt -in app.pem -out $SPLIT_SECRETS/gitci_github_app_key`.
3. Write the App ID and two lines per repository to `$SPLIT_SECRETS/gitci_github_app`:

   ```properties
   devflow.gitci.pull-request-app.app-id=12345
   devflow.gitci.pull-request-app.bindings[<repository ID in DevFlow>].repository-id=<repository ID at GitHub>
   devflow.gitci.pull-request-app.bindings[<repository ID in DevFlow>].installation-id=<installation ID>
   ```

4. Give both files mode 0444 like their neighbours, run `DEVFLOW_GITHUB_APP=true scripts/split/demo.sh up`, and keep the
   variable for the other commands. GitCI reads them at startup, so a new repository needs a restart.

## CI logs from GitHub

Off by default. GitCI then reads logs from `/run/ci-logs` and cannot open connections
to the internet. To download them from GitHub on the demo stack:

1. Connect the repository in the web app and let GitHub send its ping.
2. Create a fine-grained token for that one repository with the read-only permission
   *Actions*.
3. Write one line per repository to `$SPLIT_SECRETS/gitci_github_logs`, mode 0444 like
   its neighbours: `<repository ID in DevFlow> <repository ID at GitHub> <token>`.
4. Run `DEVFLOW_GITHUB_LOGS=true scripts/split/demo.sh up`, and keep the variable for
   the other commands. GitCI reads the file at startup and refuses to start with a bad one.

The token goes to `api.github.com` only. The archive comes from
`results-receiver.actions.githubusercontent.com`, over HTTPS and without the token. Any
other host, a private address, an archive over 8 MiB, 200 files or 32 MiB unpacked, and
one that grows more than 100 times are refused. A download may take 20 seconds.
Repositories without a line keep the local folder. Tried with a real failed GitHub Actions run.

## Solved CI failures

A failed run of a task is analysed by itself, and a member can save how it was solved. The next task with the same failure
shows that fix first. Both are off by default. To show it on the demo stack without GitHub and without an AI key:

```sh
export DEVFLOW_CI_MEMORY=true               # keep it for every command below
scripts/split/demo.sh up && scripts/split/demo.sh seed
scripts/split/ci_memory_demo.sh first       # a run fails for a new task
scripts/split/ci_memory_demo.sh fixed       # the next run of that task passes
scripts/split/ci_memory_demo.sh second      # the same failure for another task. Can be repeated
```

The switch turns on `DEVFLOW_GITCI_RESOLUTIONS_ENABLED`, `DEVFLOW_AI_AUTO_ANALYSIS_ENABLED` and
`DEVFLOW_AI_OUTCOMES_ENABLED`. Set any of them to `false` to keep it off. It also mounts `$SPLIT_SECRETS/logs` read-only into GitCI (`compose.split.local-logs.yml`). The script connects the
made-up repository `acme/checkout`, signs its deliveries as GitHub does, and writes logs with an invented password, which
GitCI removes. The webhook secret stays in `$SPLIT_SECRETS/ci_memory`, which only you can read.

To run a second stack beside the demo, set `DEVFLOW_DEMO_PROJECT`, `DEVFLOW_DEMO_STATE`, `DEVFLOW_EDGE_PORT`,
`DEVFLOW_STORAGE_PORT`, `DEVFLOW_INBOX_PORT` and `DEVFLOW_APPS_PREFIX` to unused values.

## Signed GitCI smoke

After building the six archives, run `scripts/split/gate_a_smoke.sh`. It sources
`gitci_smoke.sh` inside the same disposable project. The script creates a second
task through the gateway, captures its Board key, signs a push, stops the broker
and AI, and checks recovery across Board and Auth outages. Replaying the same
delivery must leave one Git move, one audit record and one status inbox item.
A signed failed workflow then exercises log ingestion and a distinct CI inbox item.

GitHub reaches the webhook as `POST /api/v1/gitci/webhook/github` through the web
edge and the gateway, without a session. GitCI checks the signature over the raw
bytes before anything else, and it refuses every delivery with 503 while
`GITCI_PUBLIC_BASE_URL` is empty. A second receiver for rehearsals listens only on
container loopback port 8082. Do not forward that port. Auth and Board serve signed internal reads on
port 8083. The isolated stack shares a short-lived internal signing key. It
does not establish production per-service identities. Keep the GitCI AES key
separate from the HMAC key and use it for both binding and worker startup.

The log provider is an isolated read-only fixture mounted by the smoke script
at `/run/ci-logs/<repository UUID>/<run>-<attempt>-<sha>`. A missing file
uses the worker's provider-failure retry path. This exercise makes no live
GitHub API calls and does not verify external delivery or AI summaries.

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
- Before any container starts, `verify_stack.py` accepts only reviewed services,
  memory caps, settings, commands, health checks, mounts, volumes and secret files.
  Add a new one to the lists in that script in the same pull request. Refusals name
  the setting and never its value. At the end of the Gate A smoke, `scan_leaks.py`
  compares every generated text secret with container metadata, image history and
  logs, including the provision job. Failure logs pass through `--redact` first.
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
See `rehearse.sh` and `auth_secrets.sh` for the exact formats. Never commit these files.

Without the web overlay both networks are internal, so Auth cannot reach Turnstile or GitHub,
GitCI cannot reach GitHub and Notification cannot reach Expo. A password login
therefore fails outside the smoke check until a hosted stack gets a reviewed way
out for these three services.

```sh
docker compose -f compose.split.yml build
docker compose -f compose.split.yml up -d --wait postgres
docker compose -f compose.split.yml run --rm --no-deps provision
docker compose -f compose.split.yml up -d --wait
```

The provision job can resume incomplete setup. It preserves existing passwords
and rejects privileged roles. Ordinary restarts only require the last command.
This is a local test configuration. Broker messages live in the `rabbitdata`
volume under the fixed node name `rabbit@rabbitmq`, so recreating the container
keeps them. Cache data is not durable. Do not run the destructive rehearsal on a
persistent project.

| Service setting | Constraint |
|---|---|
| `DB_HOST`, `DB_PORT` | Default to postgres and 5432 |
| `DB_NAME` | Optional assertion, must equal the executable's fixed database |
| `DB_SSLMODE`, `DB_SSLROOTCERT` | Local default disable. For verified TLS use verify-full and a mounted CA file |
| `DEVFLOW_SPLIT_JWT_KEY_ID` | Auth only, default `split-1`. Names the Ed25519 pair in `auth_jwt_private` and `auth_jwt_public` (DER). Auth does not start without all three. Changing the pair signs everybody out |
| `FRONTEND_BASE_URL` | Auth only. HTTPS origin of the web app, used in links and in the GitHub callback |
| `TURNSTILE_ENABLED` | Auth only. Always `true` with the secret in `auth_turnstile`. Only the smoke check turns it off |
| `DEVFLOW_MOBILE_TURNSTILE_HOSTNAME` | Auth only. Hostname accepted in mobile Turnstile answers. Empty by default |
| `GITHUB_OAUTH_ENABLED`, `GITHUB_OAUTH_CLIENT_ID` | Auth only, off by default. The client secret is in `auth_github_client` |
| `DEVFLOW_AUTH_MFA_ACTIVE_KEY` | Auth only, default `mfa-1`. ID of the key that encrypts new MFA seeds. `auth_mfa_keys` holds `ID=base64(32 bytes)` pairs, separated by commas. Keep old keys while any seed uses them |
| `MCP_APPROVED_USERS` | Auth only. Who may use MCP with a personal access token: user IDs separated by commas, or `*` for every active account. Empty by default, which lets nobody in. Auth does not start with a value that it cannot read. A change needs a restart of Auth |
| `GITCI_PUBLIC_BASE_URL` | GitCI only. HTTPS origin used in the webhook callback URL. Empty by default, which keeps the webhook receiver closed (503) and reports it as disabled. Setting it does not publish anything by itself |
| `DEVFLOW_GITCI_RESOLUTIONS_ENABLED` | GitCI only. `true` lets members write down how a CI failure was solved, and shows the text at similar failures. `false` by default. Turning it off keeps the stored texts and erasure goes on |
| `DEVFLOW_GITCI_EVIDENCE_ENABLED` | GitCI only. `true` keeps the errors, failed tests and their places from the full log of a failed run, and gives them to the MCP tool `lookupTaskFailure`. `false` by default. They expire with the log |
| `DEVFLOW_AI_CI_LEVELS_ENABLED` | AI only. `true` makes the analysis of a failed run from the evidence of its log and gives it a level that code checks. `false` by default. Needs `DEVFLOW_GITCI_EVIDENCE_ENABLED=true`: without evidence an automatic run is handed over without an AI call |
| `SPLIT_GITCI_GITHUB_LOG_TOKENS_FILE` | GitCI only. Path of the mounted token file, set by `compose.split.github-logs.yml`. Unset by default, so logs come from the local folder and GitCI has no way out |
| `DEVFLOW_SPLIT_TRUSTED_PROXIES` | Gateway only. Escaped address of the one peer whose `X-Forwarded-For` is believed, for example `172\.20\.0\.5`. Empty by default, so the connection address counts. Set it to the Nginx address when `deploy/split/nginx-tls.conf` is in front |
| `DB_PASSWORD_FILE` | Defaults to /run/secrets/db_password |
| `CHAT_WEBHOOK_KEY_FILE` | Notification only. File with one base64 key of 32 bytes. Empty by default, which keeps chat webhooks unavailable. An unusable file does the same and writes one error to the log |
| `NOTIFICATION_PUSH_ENABLED` | Notification only. Default false, so nothing calls Expo. `EXPO_PUSH_API_URL` and `EXPO_PUSH_ACCESS_TOKEN` keep their monolith meaning. The service also needs outbound network access |
| `DB_POOL_SIZE` | Positive, capped by the owner's approved maximum. Minimum idle is one |

## Backup, restore and reconciliation

All commands need `COMPOSE_PROJECT_NAME` and `SPLIT_SECRETS`. The key file holds
at least 32 characters on its first line, mode 0600, stored apart from the set.

```sh
scripts/split/backup.sh /backups/NAME --key-file KEY   # NAME must not exist
scripts/split/restore.sh /backups/NAME --key-file KEY  # new project only; add --hold to stop early
scripts/split/restore.sh --resume                      # reconcile, then start the held stack
scripts/split/reconcile.sh                             # dry run; --apply requires stopped services
scripts/split/recovery_rehearsal.sh                    # end-to-end proof on disposable projects
```

Backup stops the gateway and services, dumps the five databases, records
migration history, per-table counts, role privileges, in-flight work and queue
depths, encrypts and authenticates the set, then restarts what it stopped. The
set excludes stack secrets, signing keys, Redis and broker messages. Keep
`gitci_key` in separate escrow: restore refuses a different one. Escrow
`auth_mfa_keys` too. Restore does not compare it, and without the same keys users
with MFA cannot sign in. Attachments are in the set only on a [public host](#public-host). Set `SPLIT_BACKUP_OFFHOST_HOOK` to an executable that receives
the set directory. No off-host copy has been verified.

Backup also refuses a GitCI container that started with another `gitci_key`.
While it runs, the service and migration roles cannot log in, so nothing changes
between the dumps. An interrupted backup removes its set, lets the roles in again
and restarts the services. If the process is killed with SIGKILL, run a backup
again: its cleanup restores the logins. Then start the services.

Every command first checks the rendered Compose configuration with
`verify_stack.py` and takes a lock per project on this host. Do not start
services by hand while one runs: the lock covers only these commands.

Restore needs a project with no containers, volumes or owner databases. It
starts no broker, consumer or relay until row contents, history, privileges and
in-flight work match the manifest, the role isolation rules hold and
reconciliation passes. A held restore keeps the roles locked out. `--resume`
needs exactly the verified data and the same `gitci_key`, and starts the services
once. If the data changed, reconciliation was cut short or startup failed,
restore the set again into a new project.

Reconciliation covers producer deliveries that are `CONFIRMED` without a
consumer receipt, quarantine or parked record, and deliveries whose publisher
stopped during its last attempt. They become `PENDING` again with the same event
ID, scope and sequence, audited in the producer's `split_transport_replay_audit`.
GitCI deliveries whose source row was deleted cannot be sent again. They stop
`--apply` and `--resume` until you add `--accept-source-loss`, which quarantines
them as `SOURCE_DELETED` and audits them. Later events of the same task or
pipeline then stay parked at their consumer. After losing the broker on
a live stack, stop the gateway and services, run `reconcile.sh --apply`, then
start them. Events still queued or dropped to a broker dead-letter queue are
sent again; receipts suppress the duplicates.

### Replaying a quarantined event

Put the operator token in `SPLIT_SECRETS/replay_token` (readable by container
UIDs inside the private directory). The operator supplies it again from a file:

```sh
scripts/split/replay.sh notification --event-id ID --operator NAME --reason TEXT --token-file FILE
```

Use `gitci` or `ai` instead of `notification` for an event that one of them refused.
This runs a one-shot container with no HTTP listener. Notification replay needs
Auth and Board running. Replay the events of one task in the order of
`sequence_number`: a later one returns 409 `REPLAY_SEQUENCE_GAP` until the earlier
ones are done, and the last one also releases the events parked behind it. An event that later
events have overtaken without a receipt returns 409
`REPLAY_STALE_WITHOUT_RECEIPT` and stays quarantined, because its effect was
never applied. Refused attempts are audited too.

AI quarantined every Board task event before it had a handler. To replay those:

```sh
docker compose -f compose.split.yml exec -T postgres psql -U postgres -d devflow_ai -XAtc "
  SELECT event_id FROM split_transport_quarantine
  WHERE reason = 'AI_HANDLER_NOT_ENABLED' AND replayed_at IS NULL
  ORDER BY workspace_id, aggregate_id, sequence_number" > events.txt
while read -r id; do
  scripts/split/replay.sh ai --event-id "$id" --operator NAME --reason TEXT --token-file FILE </dev/null
done < events.txt
```

They carry no status categories, so they add no completion. Until they are replayed, new
events of the same tasks stay parked in AI. On the demo stack use `scripts/split/demo.sh replay`
with the same arguments. `demo.sh up` creates its `replay_token`.

### CI summaries with an unknown result

A provider call that timed out may have been paid for, so its job becomes `UNCERTAIN` and is
never sent again by itself. AI logs a warning, and the gauge `devflow.split.ai.jobs.uncertain`
on the management port counts these jobs. Check the provider's usage page, then decide:

```sh
scripts/split/demo.sh ci-summaries list
scripts/split/demo.sh ci-summaries resolve --attempt KEY --decision give-up \
  --operator NAME --reason TEXT --token-file FILE
```

On a stack without the web overlay call `scripts/split/recovery.py ci-summaries` instead. FILE
holds the operator token, which is compared with `SPLIT_SECRETS/replay_token`. `give-up` publishes
the text that no summary is available. `pay-again` instead permits one new attempt. Use it only
while GitCI still has the log excerpt: after that the job ends and publishes nothing, not even that
text. Decisions and refusals are recorded in AI's `split_transport_replay_audit`, and one decision
cannot be used twice.

## Remaining external prerequisite

With a DNS-validated certificate for the private test host, run
`scripts/split/tls-preflight.sh HOST PRIVATE_IP LEAF_PEM INTERMEDIATE_CHAIN_PEM`
on the target network. This assumes an RFC 1918 or IPv6 ULA address.
The leaf must remain valid for more than 24 hours. It checks the resolved address, server purpose, hostname
and chain against the local trust store. It does not request a certificate,
change DNS, check device trust or open ingress. Keep ingress closed through
the restricted bootstrap and verify device trust separately.
