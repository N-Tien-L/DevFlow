#!/usr/bin/env bash
# T-085 Gate A isolated multi-process smoke check (tasks.md 5.4 & 5.5).
# Exercises the 6-service private split stack, offline Auth bootstrap (no public signup),
# default-deny gateway enforcement (closed routes, forged headers, method overrides,
# ambiguous paths), and independent Board restart without disturbing the other 5 PIDs.
# --build-jars also builds the boot jars, while Docker already pulls and builds what does not need them.
set -euo pipefail
cd "$(dirname "$0")/../.."
source scripts/split/auth_secrets.sh

export SPLIT_SECRETS
SPLIT_SECRETS=$(mktemp -d)
export COMPOSE_PROJECT_NAME
COMPOSE_PROJECT_NAME="split-gate-a-$(openssl rand -hex 4)"
# Another port and address range than the demo stack, so a leftover network cannot collide with it.
export DEVFLOW_EDGE_HOST=devflow.localhost DEVFLOW_EDGE_PORT=18443 DEVFLOW_APPS_PREFIX=10.213.86
export DEVFLOW_INBOX_PORT=18026 DEVFLOW_STORAGE_HOST=storage.localhost DEVFLOW_STORAGE_PORT=19000
export DEVFLOW_SPLIT_TRUSTED_PROXIES='10\.213\.86\.10'
origin="https://$DEVFLOW_EDGE_HOST:$DEVFLOW_EDGE_PORT"
# Opens the webhook receiver. The address exists on this machine only.
export GITCI_PUBLIC_BASE_URL="$origin"
# The accounts get their IDs later. The integration tests of Auth cover the list of approved users.
export MCP_APPROVED_USERS='*'
reviewed_stack() { docker compose -f compose.split.yml -f compose.split.web.yml -f "$SPLIT_SECRETS/smoke.compose.yml" "$@"; }
stack() { reviewed_stack -f scripts/split/smoke-speed.compose.yml "$@"; }
[[ $# == 0 || "$*" == --build-jars ]] || { echo "Usage: $0 [--build-jars]" >&2; exit 2; }

early=  # Background job that pulls and builds images.
helpers=()  # Containers started outside Compose. They would keep the networks and the web image in use.

redact() { python3 scripts/split/scan_leaks.py --redact; }

cleanup() {
    local rc=$? failed=0
    [[ -z "$early" ]] || { kill "$early" 2>/dev/null; wait "$early"; } || true
    if (( rc != 0 )) && [[ -f "$SPLIT_SECRETS/smoke.compose.yml" ]]; then
        stack logs --tail 60 auth board gitci ai notification gateway web mailpit minio 2>&1 | redact || true
    fi
    (( ${#helpers[@]} == 0 )) || docker rm -f "${helpers[@]}" >/dev/null 2>&1 || true
    if [[ -f "$SPLIT_SECRETS/smoke.compose.yml" ]]; then
        stack down -v --remove-orphans >/dev/null 2>&1 || failed=1
    fi
    for module in auth board gitci ai notification gateway web minio; do
        docker image rm "$COMPOSE_PROJECT_NAME-$module:local" >/dev/null 2>&1 || failed=1
    done
    rm -rf "$SPLIT_SECRETS"
    # After an early failure some images never existed, so only a passing run must clean up completely.
    if (( rc == 0 && failed )); then
        echo "ERROR: smoke passed but its containers, volumes or images were not removed" >&2
        rc=1
    fi
    exit "$rc"
}
trap cleanup EXIT

new_stack_secrets "$SPLIT_SECRETS"
new_edge_certificate "$SPLIT_SECRETS" "$DEVFLOW_EDGE_HOST"
add_ai_secret "$SPLIT_SECRETS"
add_chat_secret "$SPLIT_SECRETS"
openssl rand -hex 32 > "$SPLIT_SECRETS/smoke-webhook"
mkdir "$SPLIT_SECRETS/logs"
chmod 0444 "$SPLIT_SECRETS"/*
chmod 0755 "$SPLIT_SECRETS/logs"

# Notification gets the key but no way out. The first name leads to a public address that these containers cannot reach,
# so nothing leaves this machine, and the second one to a private address.
printf '%s\n' \
    'services:' \
    '  gitci:' \
    '    volumes:' \
    '      - ${SPLIT_SECRETS}/smoke-webhook:/run/secrets/smoke-webhook:ro' \
    '      - ${SPLIT_SECRETS}/logs:/run/ci-logs:ro' \
    '  ai:' \
    '    environment:' \
    '      SPLIT_AI_DETERMINISTIC_FIXTURE: "true"' \
    '      AI_RISK_SCAN_CRON: "*/5 * * * * *"' \
    '  auth:' \
    '    networks: !override [apps, data, mail]' \
    '    environment:' \
    '      TURNSTILE_ENABLED: "false"' \
    '  notification:' \
    '    environment:' \
    '      CHAT_WEBHOOK_KEY_FILE: /run/secrets/chat_webhook_key' \
    '    extra_hosts: ["hooks.slack.com=2600::1", "discord.com=10.0.0.1"]' \
    > "$SPLIT_SECRETS/smoke.compose.yml"

echo "[1/5] Validating private compose config & building 7 split images..."
reviewed_stack --profile provision config --format json | python3 scripts/split/verify_stack.py --web
if [[ "${1:-}" == --build-jars ]]; then
    { stack pull --quiet --ignore-buildable && stack build --quiet web minio; } &
    early=$!
    (cd backend && ./gradlew :splitBootJars --console=plain)
    wait "$early"
    early=
fi
stack build --quiet

echo "[2/5] Provisioning 5 PostgreSQL 17 databases & booting the services and the web edge..."
stack up -d --wait postgres
# Kept until teardown so the leak scan also covers the job that reads every database password.
stack run -T --no-deps provision 2>&1 | redact
stack up -d --wait --wait-timeout 160
python3 scripts/split/probes.py

echo "[3/5] Running offline Auth bootstrap twice (idempotent, signup stays closed)..."
run_bootstrap() {
    stack exec -T -e FIXTURE_TARGET_ALLOWLIST=devflow-gate-a-smoke auth \
        java -jar /opt/devflow/boot.jar bootstrap \
        --env LOCAL_ISOLATED \
        --target devflow-gate-a-smoke \
        --version d3-gate-a-v1 \
        --operator gate-a-smoke
}
run_bootstrap
run_bootstrap

# Prove production refusal on live container without mutating DB
if stack exec -T -e FIXTURE_TARGET_ALLOWLIST=devflow-gate-a-smoke auth \
    java -jar /opt/devflow/boot.jar bootstrap \
    --env PRODUCTION --target devflow-gate-a-smoke \
    --version d3-gate-a-v1 --operator gate-a-smoke >/dev/null 2>&1; then
    echo "ERROR: Production bootstrap target was unexpectedly accepted" >&2
    exit 1
fi

# Verify seeded Auth rows (3 active users, 2 workspaces, 2 prebound GitHub identities, 0 sessions/refresh/MFA)
auth_counts=$(stack exec -T postgres psql -U postgres -d devflow_auth -XAt -v ON_ERROR_STOP=1 -c "
    SELECT (SELECT count(*) FROM public.users WHERE status='ACTIVE' AND email_verified_at IS NOT NULL),
           (SELECT count(*) FROM public.workspaces),
           (SELECT count(*) FROM public.user_identities WHERE provider='GITHUB'),
           (SELECT count(*) FROM public.refresh_tokens),
           (SELECT count(*) FROM public.auth_session_families),
           (SELECT count(*) FROM public.auth_mfa_factors);
")
echo "Auth bootstrap counts (users|workspaces|github_ids|refresh|sessions|mfa): $auth_counts"
[[ "$auth_counts" == "3|2|2|0|0|0" ]]

echo "[4/5] Probing live gateway & direct-owner default-deny, RFC 7807, forged headers & overrides..."
assert_service_deny() {
    local service=$1 expected_code=$2 method=$3 path=$4 extra_header=${5:-} problem_code=${6:-}
    local body_file status content_type
    body_file=$(mktemp)
    if [[ -n "$extra_header" ]]; then
        stack exec -T "$service" curl -sS --max-time 5 -X "$method" -H @- \
            -o - -w '\n%{http_code}\n%{content_type}' "http://localhost:8080${path}" <<<"$extra_header" >"$body_file"
    else
        stack exec -T "$service" curl -sS --max-time 5 -X "$method" \
            -o - -w '\n%{http_code}\n%{content_type}' "http://localhost:8080${path}" >"$body_file"
    fi
    content_type=$(tail -n 1 "$body_file")
    status=$(tail -n 2 "$body_file" | sed -n '1p')
    if [[ "$status" != "$expected_code" || "$content_type" != *"application/problem+json"* ]]; then
        echo "FAIL $service $method $path: got HTTP $status ($content_type), expected $expected_code problem+json" >&2
        cat "$body_file" >&2
        rm -f "$body_file"
        exit 1
    fi
    if [[ -n "$problem_code" ]]; then
        head -n -2 "$body_file" | python3 -c 'import json, sys; assert json.load(sys.stdin)["code"] == sys.argv[1]' \
            "$problem_code"
    fi
    rm -f "$body_file"
}
assert_service_deny gateway 404 DELETE /api/v1/auth/me
assert_service_deny gateway 404 GET /api/v1/audit-logs
assert_service_deny gateway 404 GET /api/v1/boards/health
assert_service_deny gateway 404 DELETE /api/v1/tasks/00000000-0000-4000-8000-000000000085
assert_service_deny gateway 403 GET /api/v1/auth/me "X-DevFlow-Actor-Id: 00000000-0000-4000-8000-000000000001"
assert_service_deny gateway 403 POST /api/v1/boards "X-HTTP-Method-Override: DELETE"
assert_service_deny gateway 403 GET '/api/v1/tasks/me;jsessionid=abc'
assert_service_deny gateway 403 GET '/api/v1/boards/%68ealth'
# Direct-owner enforcement on service-auth (devflow.split.owner=auth):
assert_service_deny auth 403 DELETE /api/v1/auth/me
assert_service_deny auth 403 GET /api/v1/audit-logs
assert_service_deny auth 404 GET /api/v1/tasks/me
enc_status=$(stack exec -T gateway curl -sS --max-time 5 -o /dev/null -w '%{http_code}' 'http://localhost:8080/api/v1/boards/%2fhealth')
[[ "$enc_status" == "400" || "$enc_status" == "403" ]]

# Positive gateway -> owner forwarding and /ws Origin enforcement.
ai_body=$(stack exec -T gateway curl -fsS --max-time 5 'http://localhost:8080/api/v1/ai/health')
[[ "$ai_body" == *'"service":"ai"'* ]]
prov_body=$(stack exec -T gateway curl -fsS --max-time 5 'http://localhost:8080/api/v1/auth/providers')
[[ "$prov_body" == '{"github":{"enabled":false}}' ]]
assert_service_deny gateway 403 GET /ws 'Origin: null' WS_ORIGIN_DENIED
assert_service_deny gateway 403 GET /ws 'Origin: https://evil.example' WS_ORIGIN_DENIED
assert_service_deny gateway 403 GET /ws 'Origin;' WS_ORIGIN_DENIED
assert_service_deny gateway 426 GET /ws
assert_service_deny gateway 426 GET /ws "Origin: $origin"
ws_native_status=$(stack exec -T gateway curl -s --http1.1 --max-time 2 -o /dev/null -w '%{http_code}' \
    -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' \
    -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' 'http://localhost:8080/ws' || [[ $? == 28 ]])
[[ "$ws_native_status" == "101" ]]

auth_sql() { stack exec -T postgres psql -U postgres -d devflow_auth -XAt -v ON_ERROR_STOP=1 "$@"; }
board_sql() { stack exec -T postgres psql -U postgres -d devflow_board -XAt -v ON_ERROR_STOP=1 "$@"; }
IFS='|' read -r user_id user_email workspace_id foreign_workspace < <(auth_sql -c "
    SELECT u.id, u.email, m.workspace_id, outsider.id
    FROM public.users u JOIN public.workspace_members m ON m.user_id = u.id
    CROSS JOIN public.workspaces outsider
    WHERE NOT EXISTS (SELECT FROM public.workspace_members x
                      WHERE x.user_id = u.id AND x.workspace_id = outsider.id)
    ORDER BY u.id, m.workspace_id, outsider.id LIMIT 1;")
[[ -n "$user_id" && -n "$workspace_id" && -n "$foreign_workspace" ]]
# A colleague creates the work, because nobody is told about their own assignment.
IFS='|' read -r creator_id creator_email < <(auth_sql -c "
    SELECT id, email FROM public.users WHERE status='ACTIVE' AND id <> '$user_id' ORDER BY id LIMIT 1")
auth_sql -q -c "INSERT INTO public.workspace_members (workspace_id, user_id, role)
    VALUES ('$workspace_id', '$creator_id', 'MEMBER') ON CONFLICT DO NOTHING"
# Sign in for real. The bootstrap creates no passwords, so give these disposable users one.
password=$(openssl rand -hex 16)
password_hash=$(stack exec -T postgres psql -U postgres -d postgres -XqAt -v ON_ERROR_STOP=1 \
    <<<"CREATE EXTENSION pgcrypto; SELECT crypt('$password', gen_salt('bf', 10))")
auth_sql -q <<<"UPDATE public.users SET password_hash='$password_hash' WHERE id IN ('$user_id', '$creator_id')"
auth_post() {  # Standard input keeps the password and refresh token out of the process list.
    stack exec -T gateway curl --fail-with-body -sS --max-time 10 -X POST -H 'Content-Type: application/json' \
        -d @- "http://localhost:8080/api/v1/auth$1" <<<"$2"
}
token() { python3 -c 'import json, sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }
creator_access=$(auth_post /login "{\"email\":\"$creator_email\",\"password\":\"$password\"}" | token accessToken)
signed_in=$(auth_post /login "{\"email\":\"$user_email\",\"password\":\"$password\"}")
signed_in=$(auth_post /refresh "{\"refreshToken\":\"$(token refreshToken <<<"$signed_in")\"}")
access=$(token accessToken <<<"$signed_in")
refresh=$(token refreshToken <<<"$signed_in")
signature=${access##*.}
forged_first=A
[[ "$signature" != A* ]] || forged_first=B
forged="${access%.*}.$forged_first${signature:1}"
boards_path="/api/v1/workspaces/$workspace_id/boards"
bearer="Authorization: Bearer $access"  # Passed to curl on standard input, like the password.
gateway_get() {
    stack exec -T gateway curl -fsS --max-time 5 -H @- "http://localhost:8080$1" <<<"$bearer"
}
creator_call() {
    local method=$1 path=$2 data=$3
    shift 3
    stack exec -T gateway curl --fail-with-body -sS --max-time 10 -X "$method" -H @- \
        -H 'Content-Type: application/json' -d "$data" "$@" "http://localhost:8080/api/v1$path" \
        <<<"Authorization: Bearer $creator_access"
}
field() { python3 -c 'import json, sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }
board_id=$(creator_call POST /boards "{\"workspaceId\":\"$workspace_id\",\"name\":\"Gate A smoke\"}" | field id)
new_column() { creator_call POST "/boards/$board_id/columns" "{\"name\":\"$1\",\"statusCategory\":\"$2\"}" | field id; }
todo_col_id=$(new_column 'Smoke to do' TODO)
inprog_col_id=$(new_column 'Smoke in progress' IN_PROGRESS)
done_col_id=$(new_column 'Smoke done' DONE)
gateway_get /api/v1/auth/me | python3 -c 'import json, sys; assert json.load(sys.stdin)["id"] == sys.argv[1]' "$user_id"
gateway_get "$boards_path" | python3 -c 'import json, sys
board, workspace = sys.argv[1:]
rows = json.load(sys.stdin)["items"]
assert any(r["id"] == board for r in rows) and all(r["workspaceId"] == workspace for r in rows)' "$board_id" "$workspace_id"
assert_service_deny gateway 403 GET "/api/v1/workspaces/$foreign_workspace/boards" "Authorization: Bearer $access"
for path in /api/v1/auth/me "$boards_path"; do
    assert_service_deny gateway 401 GET "$path" "Authorization: Bearer $forged" AUTH_INVALID_TOKEN
done

# End-to-end live Board create/move + RabbitMQ relay -> Notification inbox across Notification stop/restart
notif_sql() { stack exec -T postgres psql -U postgres -d devflow_notification -XAt -v ON_ERROR_STOP=1 "$@"; }
stack stop notification >/dev/null
new_task() {
    creator_call POST "/columns/$todo_col_id/tasks" "{\"title\":\"$1\",\"assigneeIds\":[\"$user_id\"]}"
}
task_id=$(new_task 'Gate A live task' | field id)
task_etag=$(stack exec -T gateway curl -fsS --max-time 5 -o /dev/null -D - -H @- \
    "http://localhost:8080/api/v1/tasks/$task_id" <<<"$bearer" | tr -d '\r' | awk 'tolower($1) == "etag:" {print $2}')
[[ -n "$task_etag" ]]
moved_column=$(creator_call PATCH "/tasks/$task_id/move" "{\"columnId\":\"$inprog_col_id\",\"position\":0}" | field destinationColumnId)
[[ "$moved_column" == "$inprog_col_id" ]]
# An edit based on the state before the move is refused.
stale_code=$(stack exec -T gateway curl -sS --max-time 5 -X PATCH -o /dev/null -w '%{http_code}' \
    -H @- -H 'Content-Type: application/json' -H "If-Match: $task_etag" \
    -d '{"storyPoints":3}' "http://localhost:8080/api/v1/tasks/$task_id" <<<"$bearer")
[[ "$stale_code" == "412" ]]
# Created after the move above, which renumbers the cards left behind and raises their versions.
git_json=$(new_task 'D5 signed task')
git_task=$(field id <<<"$git_json")
git_version=$(field version <<<"$git_json")

stack start notification >/dev/null
delivered=0
for _ in $(seq 1 30); do
    cnt=$(notif_sql -c "SELECT count(*) FROM public.notifications WHERE recipient_id='$user_id' AND reference_id='$task_id' AND type='TASK_ASSIGNED'")
    if [[ "$cnt" == "1" ]]; then
        delivered=1
        break
    fi
    sleep 1
done
[[ "$delivered" == "1" ]]

# AI consumes the same Board events and counts the finished task. None of them may end in its quarantine.
ai_sql() { stack exec -T postgres psql -U postgres -d devflow_ai -XAt -v ON_ERROR_STOP=1 "$@"; }
ai_answers() {
    local expected=$1 answer
    for _ in $(seq 1 30); do
        answer=$(ai_sql -c "$2")
        [[ "$answer" == "$expected" ]] && return 0
        sleep 1
    done
    echo "AI state: expected '$expected', got '$answer'" >&2
    return 1
}
ai_answers 'task.created,task.status_changed' \
    "SELECT string_agg(event_type, ',' ORDER BY sequence_number) FROM split_transport_receipts WHERE aggregate_id='$task_id'"
creator_call PATCH "/tasks/$task_id/move" "{\"columnId\":\"$done_col_id\",\"position\":0}" >/dev/null
ai_answers "$workspace_id" "SELECT workspace_id FROM ai_task_completions WHERE task_id='$task_id'"
[[ "$(ai_sql -c 'SELECT count(*) FROM split_transport_quarantine')" == 0 ]]
[[ "$(stack exec -T ai java -jar /opt/devflow/boot.jar ci-summaries list)" == *'CI_SUMMARY uncertain=0'* ]]
echo "Task events reach AI without a quarantine row: PASS"

# Notification REST through the gateway, with the real Auth session and membership decisions.
# The consumer starts before HTTP does, so a delivered event does not mean REST is ready.
stack up -d --wait --no-deps --no-recreate notification
notif_call() {
    stack exec -T gateway curl --fail-with-body -sS --max-time 10 -X "$1" -H @- \
        -H 'Content-Type: application/json' ${3:+-d "$3"} "http://localhost:8080/api/v1/notifications$2" <<<"$bearer"
}
inbox_has() {
    local body
    body=$(notif_call GET '?size=100') || { printf 'Notification inbox failed: %s\n' "$body" >&2; return 1; }
    printf '%s' "$body" | python3 -c 'import json, sys
print(any(row["referenceId"] == sys.argv[1] for row in json.load(sys.stdin)["content"]))' "$task_id"
}
[[ "$(inbox_has)" == True ]]
note_id=$(notif_sql -c "SELECT id FROM public.notifications WHERE recipient_id='$user_id' AND reference_id='$task_id' AND type='TASK_ASSIGNED'")
notif_call PATCH "/$note_id/read" | python3 -c 'import json, sys; assert json.load(sys.stdin)["readAt"]'
notif_call POST /mute "{\"workspaceId\":\"$workspace_id\",\"scope\":\"BOARD\",\"targetId\":\"$board_id\",\"muted\":true}"
notif_call GET "/mutes?workspaceId=$workspace_id" | python3 -c 'import json, sys
assert sys.argv[1] in json.dumps(json.load(sys.stdin))' "$board_id"
notif_call POST /mute "{\"workspaceId\":\"$workspace_id\",\"scope\":\"BOARD\",\"targetId\":\"$board_id\",\"muted\":false}"
# Leaving the workspace hides its items at once; joining again shows them.
member_role=$(auth_sql -q -c "DELETE FROM public.workspace_members WHERE user_id='$user_id' AND workspace_id='$workspace_id' RETURNING role")
[[ "$(inbox_has)" == False ]]
assert_service_deny gateway 404 PATCH "/api/v1/notifications/$note_id/read" "Authorization: Bearer $access"
auth_sql -q -c "INSERT INTO public.workspace_members (workspace_id, user_id, role) VALUES ('$workspace_id', '$user_id', '$member_role')"
[[ "$(inbox_has)" == True ]]
echo "Real login, refresh and Notification REST through Auth and Board: PASS"

# Live STOMP CONNECT over WebSocket /ws: valid JWT -> CONNECTED, revoked JWT -> ERROR
stomp_connect_check() {
    local token=$1 expected_frame=$2
    stack exec -T gateway java -jar /opt/devflow/boot.jar stomp-probe "$expected_frame" <<<"$token"
}
stomp_connect_check "$access" "CONNECTED"

auth_post /logout "{\"refreshToken\":\"$refresh\"}"
stomp_connect_check "$access" "ERROR"
for path in /api/v1/auth/me "$boards_path" /api/v1/notifications; do
    assert_service_deny gateway 401 GET "$path" "Authorization: Bearer $access" AUTH_SESSION_REVOKED
done

source scripts/split/edge_smoke.sh

echo "[5/5] Verifying independent Board restart preserves other 5 PIDs & all 6 readiness probes..."
other_pids() {
    for app in auth gitci ai notification gateway; do
        docker inspect -f '{{.State.Pid}}' "$(stack ps -q "$app")"
    done
}
before_pids=$(other_pids)
stack restart board
python3 scripts/split/probes.py
[[ "$(other_pids)" == "$before_pids" ]]

source scripts/split/gitci_smoke.sh
python3 scripts/split/scan_leaks.py

# The running web edge must find a replaced gateway at its new address. This stays after the leak scan, which reads the logs of the old container. The GitCI smoke left Auth stopped, so ask AI for its health.
gateway_address() {
    docker inspect -f "{{(index .NetworkSettings.Networks \"${COMPOSE_PROJECT_NAME}_apps\").IPAddress}}" \
        "$(stack ps -q gateway)"
}
web_before=$(docker inspect -f '{{.State.Pid}}' "$(stack ps -q web)")
address_before=$(gateway_address)
stack rm -sf gateway >/dev/null
# Occupy the old address, so that Docker has to choose another one.
helpers+=("$(docker run -d --rm --network "${COMPOSE_PROJECT_NAME}_apps" --ip "$address_before" \
    --entrypoint sleep "$web_image" 240)")
stack up -d --wait --no-deps gateway
[[ "$(gateway_address)" != "$address_before" ]]
for _ in $(seq 1 15); do
    [[ "$(edge -o /dev/null -w '%{http_code}' "$origin/api/v1/ai/health")" == 200 ]] && break
    sleep 1
done
edge_expect '200 application/json*' "$origin/api/v1/ai/health"
[[ "$(docker inspect -f '{{.State.Pid}}' "$(stack ps -q web)")" == "$web_before" ]]
docker rm -f "${helpers[-1]}" >/dev/null
echo "GATE A LOCAL MULTI-PROCESS SMOKE: PASS"
