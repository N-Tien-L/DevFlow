#!/usr/bin/env bash
# Coordinated backup, restore into a new stack and queue reconciliation, on disposable projects only.
# Proves: matching data after restore, refusal of unsafe restores, nothing outbound before
# reconciliation, exactly one delivery of broker-lost events, and ordered operator replay.
set -euo pipefail
cd "$(dirname "$0")/../.."
source scripts/split/auth_secrets.sh
export DEVFLOW_SPLIT_JWT_KEY_ID=split-1

work=$(mktemp -d)
base="split-recovery-$(openssl rand -hex 4)"
export SPLIT_SECRETS="$work/a"
export COMPOSE_PROJECT_NAME="$base-a"
export COMPOSE_FILE="$PWD/compose.split.yml:$work/rehearsal.compose.yml"
export PYTHONDONTWRITEBYTECODE=1
stack() { docker compose "$@"; }

cleanup() {
    local rc=$? project module
    if (( rc != 0 )) && [[ -f "$work/rehearsal.compose.yml" ]]; then
        stack logs --tail 30 board gitci ai notification 2>&1 | python3 scripts/split/scan_leaks.py --redact |
            cut -c1-220 || true
    fi
    for project in "$base-a" "$base-b" "$base-c"; do
        if [[ -n "$(docker ps -aq --filter "label=com.docker.compose.project=$project")$(docker volume ls -q --filter "label=com.docker.compose.project=$project")" ]]; then
            COMPOSE_PROJECT_NAME=$project docker compose down -v --remove-orphans >/dev/null 2>&1 || true
        fi
        for module in auth board gitci ai notification gateway; do
            docker image rm "$project-$module:local" >/dev/null 2>&1 || true
        done
    done
    rm -rf "$work"
    exit "$rc"
}
trap cleanup EXIT

java_cmd=${JAVA_HOME:+$JAVA_HOME/bin/}java
if "$java_cmd" -version 2>&1 | grep -E 'version "21[."]' >/dev/null; then
    (cd backend && ./gradlew :splitBootJars --console=plain -q)
else
    # The build container keeps the repository's own project name, so its Gradle caches are not ours to remove.
    env -u COMPOSE_PROJECT_NAME -u COMPOSE_FILE docker compose -f docker-compose.test.yml run -T --rm backend-check \
        bash -ec './gradlew :splitBootJars --console=plain -q'
fi

new_secrets() {
    local name pass
    for name in admin {auth,board,gitci,ai,notification}_{runtime,migration} internal_hmac; do
        openssl rand -hex 32 > "$SPLIT_SECRETS/$name"
    done
    pass=$(openssl rand -hex 32)
    printf 'default_user = devflow\ndefault_pass = %s\n' "$pass" > "$SPLIT_SECRETS/broker"
    printf '%s\n' "$pass" > "$SPLIT_SECRETS/broker_password"
    printf 'requirepass %s\n' "$(openssl rand -hex 32)" > "$SPLIT_SECRETS/cache"
}
mkdir -m 700 "$SPLIT_SECRETS"
new_secrets
openssl rand -base64 32 > "$SPLIT_SECRETS/gitci_key"
openssl rand -hex 32 > "$SPLIT_SECRETS/smoke-webhook"
openssl rand -hex 32 > "$SPLIT_SECRETS/replay_token"
new_auth_secrets "$SPLIT_SECRETS"
mkdir -m 755 "$SPLIT_SECRETS/logs"
find "$SPLIT_SECRETS" -type f -exec chmod 0444 {} +
(umask 077; openssl rand -hex 32 > "$work/backup.key"; openssl rand -hex 32 > "$work/wrong.key"
    openssl rand -hex 32 > "$work/wrong.token")
printf '%s\n' \
    'services:' \
    '  gitci:' \
    '    volumes:' \
    '      - ${SPLIT_SECRETS}/smoke-webhook:/run/secrets/smoke-webhook:ro' \
    '      - ${SPLIT_SECRETS}/logs:/run/ci-logs:ro' \
    '  ai:' \
    '    environment:' \
    '      SPLIT_AI_DETERMINISTIC_FIXTURE: "true"' \
    > "$work/rehearsal.compose.yml"

sql() { stack exec -T postgres psql -X -q -U postgres -d "devflow_$1" -At -v ON_ERROR_STOP=1 -c "$2"; }
await() {
    local expected=$1 actual=''
    shift
    for _ in $(seq 1 60); do
        actual=$("$@") || true
        [[ "$actual" == "$expected" ]] && return 0
        sleep 1
    done
    echo "Expected '$expected', got '$actual' from: $*" >&2
    return 1
}
expect_refusal() {
    local message=$1 output
    shift
    if output=$("$@" 2>&1); then echo "Accepted but must be refused: $*" >&2; return 1; fi
    if [[ "$output" != *"$message"* ]]; then echo "Wrong refusal: $output" >&2; return 1; fi
    echo "  refused: $message"
}

echo "[1/7] Starting source stack and producing traffic..."
stack --profile provision config --format json | python3 scripts/split/verify_stack.py
stack build --quiet
stack up -d --wait postgres
# Kept until teardown so the leak scan also covers the job that reads every database password.
stack run -T --no-deps provision 2>&1 | python3 scripts/split/scan_leaks.py --redact
stack up -d --wait --wait-timeout 160
stack exec -T -e FIXTURE_TARGET_ALLOWLIST=devflow-recovery auth java -jar /opt/devflow/boot.jar bootstrap \
    --env LOCAL_ISOLATED --target devflow-recovery --version v1 --operator rehearsal >/dev/null
IFS='|' read -r user workspace < <(sql auth "SELECT u.id, m.workspace_id
    FROM users u JOIN workspace_members m ON m.user_id = u.id ORDER BY u.id, m.workspace_id LIMIT 1")
# A colleague creates the work, because nobody is told about their own assignment.
IFS='|' read -r creator email token_version < <(sql auth "SELECT id, email, token_version FROM users
    WHERE status = 'ACTIVE' AND id <> '$user' ORDER BY id LIMIT 1")
sql auth "INSERT INTO workspace_members (workspace_id, user_id, role) VALUES ('$workspace', '$creator', 'MEMBER')
    ON CONFLICT DO NOTHING"
session=$(sql auth 'SELECT gen_random_uuid()')
sql auth "BEGIN;
    INSERT INTO auth_session_families (id, user_id, family_started_at) VALUES ('$session', '$creator', now());
    INSERT INTO refresh_tokens (id, family_id, user_id, expires_at, session_token_version, family_started_at)
    VALUES (gen_random_uuid(), '$session', '$creator', now() + interval '30 minutes', $token_version, now());
    COMMIT;"
board=$(sql board 'SELECT gen_random_uuid()')
sql board "INSERT INTO boards (id, workspace_id, name) VALUES ('$board', '$workspace', 'Recovery')"
todo=$(sql board "INSERT INTO columns (board_id, name, position, status_category) VALUES ('$board', 'TODO', 0, 'TODO') RETURNING id")
doing=$(sql board "INSERT INTO columns (board_id, name, position, status_category) VALUES ('$board', 'IN_PROGRESS', 1, 'IN_PROGRESS') RETURNING id")
base64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
iat=$(date +%s)
claims=$(python3 -c 'import json, sys, uuid
user, email, version, session, iat = sys.argv[1:]
print(json.dumps(dict(sub=user, email=email, tv=int(version), sid=session, jti=str(uuid.uuid4()), iat=int(iat),
    exp=int(iat) + 900, iss="devflow-split-auth", aud="devflow-split-api", type="access")))' \
    "$creator" "$email" "$token_version" "$session" "$iat" | base64url)
unsigned="$(printf '%s' '{"alg":"EdDSA","kid":"'"$DEVFLOW_SPLIT_JWT_KEY_ID"'"}' | base64url).$claims"
printf '%s' "$unsigned" > "$work/signing-input"
access="$unsigned.$(openssl pkeyutl -sign -rawin -keyform DER -inkey "$SPLIT_SECRETS/auth_jwt_private" -in "$work/signing-input" | base64url)"

api() {
    stack exec -T gateway curl -fsS --max-time 8 -X "$1" -H @- \
        -H 'Content-Type: application/json' -d "$3" "http://localhost:8080$2" <<<"Authorization: Bearer $access"
}
new_task() {
    api POST "/api/v1/columns/$todo/tasks" \
        "{\"title\":\"$1\",\"assigneeIds\":[\"$user\"]}" |
        python3 -c 'import json, sys; print(json.load(sys.stdin)["id"])'
}
move_task() {
    api PATCH "/api/v1/tasks/$1/move" "{\"columnId\":\"$doing\",\"position\":0}" >/dev/null
}
stack exec -T -e FIXTURE_TARGET_ALLOWLIST=devflow-recovery gitci java -jar /opt/devflow/boot.jar fixture \
    --env LOCAL_ISOLATED --target devflow-recovery --operator rehearsal --version v1 --workspace-id "$workspace" \
    --board-id "$board" --remote-repo-id 41001 --repo-name devflow/smoke --repo-url https://github.com/devflow/smoke \
    --webhook-secret-file /run/secrets/smoke-webhook --encryption-key-file /run/secrets/gitci_key >/dev/null
repo=$(sql gitci "SELECT id FROM repositories WHERE remote_repo_id='41001'")
sha=$(openssl rand -hex 20)
github_event() {
    local body=$2 signature
    signature=$(printf %s "$body" | python3 -c 'import hmac,sys; print(hmac.digest(open(sys.argv[1],"rb").read().strip(),sys.stdin.buffer.read(),"sha256").hex())' "$SPLIT_SECRETS/smoke-webhook")
    [[ "$(stack exec -T gitci curl -sS --max-time 8 -o /dev/null -w '%{http_code}' -H "X-GitHub-Event: $1" \
        -H "X-GitHub-Delivery: $(openssl rand -hex 16)" -H "X-Hub-Signature-256: sha256=$signature" \
        -H 'Content-Type: application/json' -d "$body" \
        "http://127.0.0.1:8082/api/v1/gitci/webhook/github?repositoryId=$repo")" == 204 ]]
}
ci_failure() {
    mkdir -p -m 755 "$SPLIT_SECRETS/logs/$repo"
    printf 'AssertionFailedError attempt %s\n' "$1" > "$SPLIT_SECRETS/logs/$repo/5001-$1-$sha"
    chmod 444 "$SPLIT_SECRETS/logs/$repo/5001-$1-$sha"
    github_event workflow_run "$(printf '{"repository":{"id":41001},"action":"completed","workflow_run":{"id":5001,"run_attempt":%s,"head_sha":"%s","head_branch":"main","conclusion":"failure","updated_at":"%s"}}' "$1" "$sha" "$(date -u +%FT%TZ)")"
}
pending() {
    echo $(($(sql board "SELECT count(*) FROM split_transport_deliveries WHERE status = 'PENDING'") +
        $(sql gitci "SELECT count(*) FROM split_transport_deliveries WHERE status = 'PENDING'") +
        $(sql ai "SELECT count(*) FROM split_transport_deliveries WHERE status = 'PENDING'")))
}
inbox_of() { sql notification "SELECT count(*) FROM notifications WHERE reference_id='$1' AND type='$2'"; }
summaries() { sql ai 'SELECT count(*) FROM ai_ci_summaries'; }

# Fully processed baseline: inbox items, a Git-driven audit entry and one AI summary.
task1=$(new_task 'Processed before backup')
key=$(sql board "SELECT 'T-'||lpad(task_number::text,3,'0') FROM tasks WHERE id='$task1'")
github_event push "$(printf '{"repository":{"id":41001},"ref":"refs/heads/main","after":"%s","commits":[{"id":"%s","message":"fix %s","timestamp":"%s"}]}' "$sha" "$sha" "$key" "$(date -u +%FT%TZ)")"
await 1 inbox_of "$task1" task.status_changed
ci_failure 1
await 1 summaries
await 1 inbox_of "$task1" ci.task_failed
await 1 sql notification "SELECT count(*) FROM notifications WHERE type='ci.task_failed' AND content LIKE 'Deterministic QA fixture%'"

echo "[2/7] Preparing quarantined, parked and in-flight work..."
stack stop notification >/dev/null
task3=$(new_task 'Quarantined head of stream')
move_task "$task3"
await 0 pending
stream=$(sql board "SELECT count(*) FROM split_transport_deliveries d JOIN split_transport_outbox o USING (event_id)
    WHERE o.aggregate_id='$task3' AND d.destination='notification'")
(( stream >= 2 ))
head_event=$(sql board "SELECT json_build_object('e', o.event_id, 't', o.event_type, 'w', o.workspace_id, 'a', o.aggregate_id,
    'c', o.correlation_id, 'k', o.causation_id, 'o', o.occurred_at, 'p', o.payload_json, 's', d.sequence_number)
    FROM split_transport_deliveries d JOIN split_transport_outbox o USING (event_id)
    WHERE o.aggregate_id='$task3' AND d.destination='notification' ORDER BY d.sequence_number LIMIT 1")
head_id=$(python3 -c 'import json,sys; print(json.loads(sys.argv[1])["e"])' "$head_event")
# Fault injection: record the stream head as if its retry budget had been exhausted.
sql notification "INSERT INTO split_transport_quarantine (consumer, destination, event_id, event_type, workspace_id,
    aggregate_id, producer, sequence_number, correlation_id, causation_id, schema_version, occurred_at, payload_json,
    reason, attempts)
    SELECT 'notification', 'notification', (j->>'e')::uuid, j->>'t', (j->>'w')::uuid, (j->>'a')::uuid, 'board',
        (j->>'s')::bigint, (j->>'c')::uuid, (j->>'k')::uuid, 1, (j->>'o')::timestamptz, (j->'p')::jsonb,
        'CONSUMER_RETRY_EXHAUSTED', 5 FROM (SELECT \$json\$$head_event\$json\$::json AS j) source"
stack start notification >/dev/null
await $((stream - 1)) sql notification 'SELECT count(*) FROM split_transport_parked'

# Confirmed by the producer, then lost with broker storage: the consumers are down.
stack stop notification ai >/dev/null
task2=$(new_task 'Lost with the broker')
move_task "$task2"
ci_failure 2
await 0 pending
await 2 sql gitci "SELECT count(*) FROM ci_failure_event_outbox WHERE status='PUBLISHED'"
depths() { stack exec -T rabbitmq rabbitmqctl -q list_queues name messages | grep '^devflow' | sort; }
before_recreate=$(depths)
grep -qE '^devflow\.split\.q\.ai[[:space:]]+[1-9]' <<< "$before_recreate"
grep -qE '^devflow\.split\.q\.notification[[:space:]]+[1-9]' <<< "$before_recreate"
stack up -d --wait --no-deps --force-recreate rabbitmq >/dev/null
await "$before_recreate" depths
echo "  durable broker storage: queue depths unchanged after container recreation"

# Fault injection on real rows. task2: the publisher stopped during its last attempt at the first event, and
# another destination of the second event was given up earlier. gitci: one delivery lost its source row.
first_event=$(sql board "SELECT o.event_id FROM split_transport_outbox o JOIN split_transport_deliveries d USING (event_id)
    WHERE o.aggregate_id='$task2' AND d.destination='notification' ORDER BY d.sequence_number LIMIT 1")
last_event=$(sql board "SELECT o.event_id FROM split_transport_outbox o JOIN split_transport_deliveries d USING (event_id)
    WHERE o.aggregate_id='$task2' AND d.destination='notification' ORDER BY d.sequence_number DESC LIMIT 1")
[[ "$first_event" != "$last_event" ]]
sql board "UPDATE split_transport_deliveries SET status='PENDING', attempt_count=5, confirmed_at=NULL, lease_owner='stopped',
    lease_expires_at=now() + interval '1 hour' WHERE event_id='$first_event' AND destination='notification'"
sql board "INSERT INTO split_transport_deliveries (event_id, destination, sequence_number, status, attempt_count)
    VALUES ('$last_event', 'ai', 0, 'QUARANTINED', 5) ON CONFLICT (event_id, destination) DO UPDATE SET status='QUARANTINED'"
sql board "UPDATE split_transport_outbox SET status='FAILED' WHERE event_id='$last_event'"
orphan=$(sql gitci "INSERT INTO split_transport_deliveries (event_id, destination, sequence_number, status, attempt_count,
    confirmed_at) VALUES (gen_random_uuid(), 'board', 1, 'CONFIRMED', 1, now()) RETURNING event_id")

logins() { stack exec -T postgres psql -X -q -U postgres -At -c \
    "SELECT count(*) FROM pg_roles WHERE rolname ~ '_(runtime|migration)$' AND rolcanlogin"; }
snapshot() {
    local db
    for db in auth board gitci ai notification; do
        echo "== $db"
        sql "$db" "SELECT schemaname||'.'||tablename||'|'||(xpath('/row/c/text()', query_to_xml(
            format('SELECT count(*) AS c FROM %I.%I', schemaname, tablename), false, true, '')))[1]::text
            FROM pg_tables WHERE schemaname IN ('public','history') ORDER BY 1"
    done
    for db in board ai notification; do
        sql "$db" 'SELECT consumer, event_id FROM split_transport_receipts ORDER BY 1, 2'
    done
    for db in board ai; do sql "$db" 'SELECT status, count(*) FROM split_transport_outbox GROUP BY 1 ORDER BY 1'; done
    sql notification 'SELECT id FROM notifications ORDER BY 1'
}
sleep 5
snapshot > "$work/before"

echo "[3/7] Backing up (writers and dispatchers quiesced)..."
scripts/split/backup.sh "$work/set" --key-file "$work/backup.key"
expect_refusal 'already exists' scripts/split/backup.sh "$work/set" --key-file "$work/backup.key"
[[ "$(logins)" == 10 ]]
# A termination in the middle must leave no set, no fence and the same services running.
services=$(stack ps --services --status running | sort)
scripts/split/backup.sh "$work/interrupted" --key-file "$work/backup.key" > "$work/interrupted.log" 2>&1 &
interrupted=$!
for _ in $(seq 1 120); do [[ "$(logins)" == 0 ]] && break; sleep 0.2; done
[[ "$(logins)" == 0 ]]
kill -TERM "$interrupted"
if wait "$interrupted"; then echo "Interrupted backup reported success" >&2; exit 1; fi
[[ ! -e "$work/interrupted" && "$(logins)" == 10 && "$(stack ps --services --status running | sort)" == "$services" ]]
echo "  interrupted backup: no set, logins restored, services running again"
if grep -aq 'Lost with the broker' "$work/set/data.enc"; then echo "Recovery set is not encrypted" >&2; exit 1; fi

echo "[4/7] Refusing unsafe restores before any write..."
expect_refusal 'not empty' scripts/split/restore.sh "$work/set" --key-file "$work/backup.key"
cp -r "$work/set" "$work/tampered"
python3 -c 'import sys; p=sys.argv[1]; d=bytearray(open(p,"rb").read()); d[len(d)//2]^=1; open(p,"wb").write(d)' "$work/tampered/data.enc"
python3 - "$work/set" "$work/backup.key" "$work/mismatched" <<'PY'
import pathlib, sys, tempfile
sys.path.insert(0, 'scripts/split')
import recovery
source, key, target = sys.argv[1:]
with tempfile.TemporaryDirectory() as temp:
    manifest = recovery.open_set(source, key, temp)
    manifest['databases']['gitci']['history'][-1]['checksum'] += 1
    files = {name: pathlib.Path(temp) / name for name in manifest['files']}
    recovery.seal(manifest, files, key, target)
    manifest['databases']['gitci']['history'][-1]['checksum'] -= 1
    manifest['databases']['auth']['contents']['public.users'] += '1'
    recovery.seal(manifest, files, key, target + '-contents')
PY
(
    export COMPOSE_PROJECT_NAME="$base-c"
    expect_refusal 'authentication' scripts/split/restore.sh "$work/set" --key-file "$work/wrong.key"
    expect_refusal 'authentication' scripts/split/restore.sh "$work/tampered" --key-file "$work/backup.key"
    expect_refusal 'Migration history of gitci' scripts/split/restore.sh "$work/mismatched" --key-file "$work/backup.key"
)
[[ -z "$(docker ps -aq --filter "label=com.docker.compose.project=$base-c")$(docker volume ls -q --filter "label=com.docker.compose.project=$base-c")" ]]

(
    # A real restore whose data differs from the manifest only in row contents must never become resumable.
    export COMPOSE_PROJECT_NAME="$base-c"
    expect_refusal 'Restored contents of auth' scripts/split/restore.sh "$work/mismatched-contents" --key-file "$work/backup.key"
    expect_refusal 'No verified restore' scripts/split/restore.sh --resume
    [[ "$(stack ps -a --services | sort | tr '\n' ' ')" == 'postgres ' ]]
    stack down -v --remove-orphans >/dev/null 2>&1
)

echo "[5/7] Restoring into a new stack with the broker lost..."
python3 scripts/split/scan_leaks.py
stack down -v --remove-orphans >/dev/null 2>&1
mkdir -m 700 "$work/b"
cp -r "$work/a/." "$work/b/"
chmod -R u+w "$work/b"
export SPLIT_SECRETS="$work/b" COMPOSE_PROJECT_NAME="$base-b"
new_secrets
find "$SPLIT_SECRETS" -type f -exec chmod 0444 {} +
started=$SECONDS
scripts/split/restore.sh "$work/set" --key-file "$work/backup.key" --hold
# Nothing outbound yet: only the database runs, so no broker, consumer or relay exists.
[[ "$(stack ps -a --services | sort | tr '\n' ' ')" == 'postgres ' ]]
snapshot > "$work/after"
diff "$work/before" "$work/after"
echo "  per-table counts, receipts, outbox totals and inbox IDs match the source"

echo "[6/7] Reconciling, then resuming..."
rogue=$(sql auth 'SELECT gen_random_uuid()')
sql auth "INSERT INTO auth_session_families (id, user_id, family_started_at) VALUES ('$rogue', '$user', now())"
expect_refusal 'changed since the restore' scripts/split/restore.sh --resume
sql auth "DELETE FROM auth_session_families WHERE id = '$rogue'"
# The same number of rows with other contents, and a column-level grant.
sql auth "UPDATE users SET token_version = token_version + 1 WHERE id = '$user'"
expect_refusal 'changed since the restore' scripts/split/restore.sh --resume
sql auth "UPDATE users SET token_version = token_version - 1 WHERE id = '$user'"
sql ai 'GRANT UPDATE (checksum) ON history.flyway_schema_history TO ai_runtime'
expect_refusal 'Role isolation is broken on ai' scripts/split/restore.sh --resume
sql ai 'REVOKE UPDATE (checksum) ON history.flyway_schema_history FROM ai_runtime'
[[ "$(logins)" == 0 ]]
mv "$SPLIT_SECRETS/gitci_key" "$work/real_key"
openssl rand -base64 32 > "$SPLIT_SECRETS/gitci_key"
expect_refusal 'gitci_key changed' scripts/split/restore.sh --resume
rm -f "$SPLIT_SECRETS/gitci_key"; mv "$work/real_key" "$SPLIT_SECRETS/gitci_key"
[[ "$(stack ps -a --services | sort | tr '\n' ' ')" == 'postgres ' ]]
expect_refusal 'accept-source-loss' scripts/split/restore.sh --resume
[[ "$(sql gitci "SELECT status FROM split_transport_deliveries WHERE event_id='$orphan'")" == CONFIRMED ]]
scripts/split/restore.sh --resume --operator rehearsal --accept-source-loss
[[ "$(logins)" == 10 ]]
expect_refusal 'No verified restore' scripts/split/restore.sh --resume
await 1 inbox_of "$task2" TASK_ASSIGNED
await 1 inbox_of "$task2" task.status_changed
await 2 summaries
await 2 inbox_of "$task1" ci.task_failed
rto=$((SECONDS - started))
await 0 pending
sleep 3
[[ "$(inbox_of "$task2" TASK_ASSIGNED)$(inbox_of "$task2" task.status_changed)$(summaries)" == 112 ]]
[[ "$(inbox_of "$task1" task.status_changed)$(inbox_of "$task1" ci.task_failed)" == 12 ]]
[[ "$(sql notification 'SELECT count(*) FROM (SELECT event_id, recipient_id FROM notifications GROUP BY 1,2 HAVING count(*) > 1) d')" == 0 ]]
[[ "$(sql board "SELECT count(*) FROM board_audit_events WHERE resource_id='$task1' AND cause='GIT'")" == 1 ]]
[[ "$(sql ai 'SELECT count(*) FROM split_ai_ci_summary_jobs')" == 2 ]]
[[ "$(sql board "SELECT count(*) FROM split_transport_replay_audit WHERE outcome='RECONCILE_REQUEUED'")" -ge 1 ]]
[[ "$(sql gitci "SELECT count(*) FROM split_transport_replay_audit WHERE outcome='RECONCILE_REQUEUED'")" -ge 1 ]]
[[ "$(sql gitci "SELECT status || last_error FROM split_transport_deliveries WHERE event_id='$orphan'")" == QUARANTINEDSOURCE_DELETED ]]
[[ "$(sql gitci "SELECT count(*) FROM split_transport_replay_audit WHERE event_id='$orphan' AND outcome='RECONCILE_SOURCE_DELETED'")" == 1 ]]
[[ "$(sql board "SELECT status FROM split_transport_outbox WHERE event_id='$first_event'")" == COMPLETE ]]
[[ "$(sql board "SELECT o.status || d.status FROM split_transport_outbox o JOIN split_transport_deliveries d USING (event_id)
    WHERE o.event_id='$last_event' AND d.destination='notification'")" == FAILEDCONFIRMED ]]
scripts/split/reconcile.sh | grep -q 'dry-run: 0 '
echo "  lost events delivered exactly once; processed events created no duplicate"

echo "[7/7] Replaying quarantined events..."
replay() {
    scripts/split/replay.sh "$1" --event-id "$2" --operator rehearsal --reason 'recovery rehearsal' --token-file "$3"
}
mv "$SPLIT_SECRETS/replay_token" "$work/replay_token"
expect_refusal 'status=403 code=OPERATOR_REPLAY_NOT_CONFIGURED' replay notification "$head_id" "$work/wrong.token"
mv "$work/replay_token" "$SPLIT_SECRETS/replay_token"
[[ "$(sql notification "SELECT count(*) FROM split_transport_replay_audit WHERE outcome='DENIED_NOT_CONFIGURED_403'")" == 1 ]]
expect_refusal 'status=403 code=INVALID_OPERATOR_TOKEN' replay notification "$head_id" "$work/wrong.token"
[[ "$(sql notification 'SELECT count(*) FROM split_transport_parked')" == $((stream - 1)) ]]
[[ "$(sql notification "SELECT count(*) FROM split_transport_replay_audit WHERE outcome='DENIED_403'")" == 1 ]]
replay notification "$head_id" "$SPLIT_SECRETS/replay_token"
[[ "$(sql notification 'SELECT count(*) FROM split_transport_parked')" == 0 ]]
[[ "$(sql notification "SELECT count(*) FROM split_transport_receipts WHERE aggregate_id='$task3'")" == "$stream" ]]
[[ "$(sql notification "SELECT c.last_sequence = max(r.sequence_number) FROM split_transport_cursors c
    JOIN split_transport_receipts r USING (consumer, aggregate_id) WHERE c.aggregate_id='$task3' GROUP BY c.last_sequence")" == t ]]
[[ "$(inbox_of "$task3" TASK_ASSIGNED)" == 1 ]]
# An event AI cannot read stays in quarantine, whoever asks.
ai_event=$(python3 -c 'import uuid; print(uuid.uuid4())')
sql ai "INSERT INTO split_transport_quarantine (consumer, destination, event_id, event_type, workspace_id, aggregate_id,
    producer, sequence_number, correlation_id, causation_id, schema_version, occurred_at, payload_json, reason, attempts)
    VALUES ('ai', 'ai', '$ai_event', 'task.created', gen_random_uuid(), gen_random_uuid(), 'board', 1, gen_random_uuid(),
    gen_random_uuid(), 1, now(), '{}', 'INVALID_TASK_EVENT', 1)" >/dev/null
expect_refusal 'status=403' replay ai "$ai_event" "$work/wrong.token"
expect_refusal 'status=422' replay ai "$ai_event" "$SPLIT_SECRETS/replay_token"
if stack logs 2>&1 | grep -qF "$(cat "$SPLIT_SECRETS/replay_token")"; then echo "Token appeared in logs" >&2; exit 1; fi

python3 scripts/split/scan_leaks.py
echo "RECOVERY_TIME_SECONDS=$rto (restore start to all lost events delivered, this host, rehearsal data)"
echo "OFF_HOST_COPY=unverified"
echo "RECOVERY REHEARSAL: PASS"
