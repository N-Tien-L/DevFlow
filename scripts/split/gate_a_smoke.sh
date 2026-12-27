#!/usr/bin/env bash
# T-085 Gate A isolated multi-process smoke check (tasks.md 5.4 & 5.5).
# Exercises the 6-service private split stack, offline Auth bootstrap (no public signup),
# default-deny gateway enforcement (closed routes, forged headers, method overrides,
# ambiguous paths), and independent Board restart without disturbing the other 5 PIDs.
set -euo pipefail
cd "$(dirname "$0")/../.."

export SPLIT_SECRETS
SPLIT_SECRETS=$(mktemp -d)
export COMPOSE_PROJECT_NAME
COMPOSE_PROJECT_NAME="split-gate-a-$(openssl rand -hex 4)"
stack() { docker compose -f compose.split.yml -f "$SPLIT_SECRETS/smoke.compose.yml" "$@"; }

redact() { python3 scripts/split/scan_leaks.py --redact; }

cleanup() {
    local rc=$? failed=0
    if (( rc != 0 )) && [[ -f "$SPLIT_SECRETS/smoke.compose.yml" ]]; then
        stack logs --tail 60 auth board gitci ai notification gateway 2>&1 | redact || true
    fi
    if [[ -f "$SPLIT_SECRETS/smoke.compose.yml" ]]; then
        stack down -v --remove-orphans >/dev/null 2>&1 || failed=1
    fi
    for module in auth board gitci ai notification gateway; do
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

for secret in admin {auth,board,gitci,ai,notification}_{runtime,migration}; do
    openssl rand -hex 32 > "$SPLIT_SECRETS/$secret"
done
broker_pass=$(openssl rand -hex 32)
printf 'default_user = devflow\ndefault_pass = %s\n' "$broker_pass" > "$SPLIT_SECRETS/broker"
printf '%s\n' "$broker_pass" > "$SPLIT_SECRETS/broker_password"
printf 'requirepass %s\n' "$(openssl rand -hex 32)" > "$SPLIT_SECRETS/cache"
openssl rand -base64 32 > "$SPLIT_SECRETS/gitci_key"
openssl rand -hex 32 > "$SPLIT_SECRETS/internal_hmac"
openssl rand -hex 32 > "$SPLIT_SECRETS/smoke-webhook"
mkdir "$SPLIT_SECRETS/logs"
chmod 0444 "$SPLIT_SECRETS"/*
chmod 0755 "$SPLIT_SECRETS/logs"

# An ephemeral Ed25519 key and session are confined to this isolated Compose project.
openssl genpkey -algorithm ED25519 -outform DER -out "$SPLIT_SECRETS/smoke-private.der"
openssl pkey -inform DER -in "$SPLIT_SECRETS/smoke-private.der" -pubout -outform DER \
    -out "$SPLIT_SECRETS/smoke-public.der"
chmod 0444 "$SPLIT_SECRETS"/smoke-*.der
printf '%s\n' \
    'services:' \
    '  gitci:' \
    '    volumes:' \
    '      - ${SPLIT_SECRETS}/smoke-webhook:/run/secrets/smoke-webhook:ro' \
    '      - ${SPLIT_SECRETS}/logs:/run/ci-logs:ro' \
    '  ai:' \
    '    environment:' \
    '      SPLIT_AI_DETERMINISTIC_FIXTURE: "true"' \
    '  auth:' \
    '    environment:' \
    '      DEVFLOW_SPLIT_JWT_KEY_ID: gate-a-smoke' \
    '      DEVFLOW_SPLIT_JWT_PRIVATE_KEY_FILE: /run/secrets/smoke-private.der' \
    '      DEVFLOW_SPLIT_JWT_PUBLIC_KEY_FILE: /run/secrets/smoke-public.der' \
    '    volumes:' \
    '      - ${SPLIT_SECRETS}/smoke-private.der:/run/secrets/smoke-private.der:ro' \
    '      - ${SPLIT_SECRETS}/smoke-public.der:/run/secrets/smoke-public.der:ro' \
    > "$SPLIT_SECRETS/smoke.compose.yml"

echo "[1/5] Validating private compose config & building 6 split images..."
stack --profile provision config --format json | python3 scripts/split/verify_stack.py
stack build --quiet

echo "[2/5] Provisioning 5 PostgreSQL 17 databases & booting 6 isolated services..."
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
        stack exec -T "$service" curl -sS --max-time 5 -X "$method" -H "$extra_header" \
            -o - -w '\n%{http_code}\n%{content_type}' "http://localhost:8080${path}" >"$body_file"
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
assert_service_deny gateway 404 POST /api/v1/auth/register
assert_service_deny gateway 404 GET '/api/v1/auth/invitations/preview?token=closed'
assert_service_deny gateway 404 GET /api/v1/boards/health
assert_service_deny gateway 404 DELETE /api/v1/tasks/00000000-0000-4000-8000-000000000085
assert_service_deny gateway 403 GET /api/v1/auth/me "X-DevFlow-Actor-Id: 00000000-0000-4000-8000-000000000001"
assert_service_deny gateway 403 POST /api/v1/boards "X-HTTP-Method-Override: DELETE"
assert_service_deny gateway 403 GET '/api/v1/tasks/me;jsessionid=abc'
assert_service_deny gateway 403 GET '/api/v1/boards/%68ealth'
# Direct-owner enforcement on service-auth (devflow.split.owner=auth):
assert_service_deny auth 403 POST /api/v1/auth/register
assert_service_deny auth 403 GET '/api/v1/auth/invitations/preview?token=closed'
assert_service_deny auth 404 GET /api/v1/tasks/me
enc_status=$(stack exec -T gateway curl -sS --max-time 5 -o /dev/null -w '%{http_code}' 'http://localhost:8080/api/v1/boards/%2fhealth')
[[ "$enc_status" == "400" || "$enc_status" == "403" ]]

# Positive gateway -> owner forwarding and /ws Origin enforcement.
ai_body=$(stack exec -T gateway curl -fsS --max-time 5 'http://localhost:8080/api/v1/ai/health')
[[ "$ai_body" == *'"service":"ai"'* ]]
prov_body=$(stack exec -T gateway curl -fsS --max-time 5 'http://localhost:8080/api/v1/auth/providers')
[[ "$prov_body" == *'"registrationOpen":false'* ]]
assert_service_deny gateway 403 GET /ws 'Origin: null' WS_ORIGIN_DENIED
assert_service_deny gateway 403 GET /ws 'Origin: https://evil.example' WS_ORIGIN_DENIED
assert_service_deny gateway 403 GET /ws 'Origin;' WS_ORIGIN_DENIED
assert_service_deny gateway 426 GET /ws
assert_service_deny gateway 426 GET /ws 'Origin: https://app.devflow.local'
ws_native_status=$(stack exec -T gateway curl -s --http1.1 --max-time 2 -o /dev/null -w '%{http_code}' \
    -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' \
    -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' 'http://localhost:8080/ws' || [[ $? == 28 ]])
[[ "$ws_native_status" == "101" ]]

auth_sql() { stack exec -T postgres psql -U postgres -d devflow_auth -XAt -v ON_ERROR_STOP=1 "$@"; }
board_sql() { stack exec -T postgres psql -U postgres -d devflow_board -XAt -v ON_ERROR_STOP=1 "$@"; }
IFS='|' read -r user_id user_email token_version workspace_id foreign_workspace < <(auth_sql -c "
    SELECT u.id, u.email, u.token_version, m.workspace_id, outsider.id
    FROM public.users u JOIN public.workspace_members m ON m.user_id = u.id
    CROSS JOIN public.workspaces outsider
    WHERE NOT EXISTS (SELECT FROM public.workspace_members x
                      WHERE x.user_id = u.id AND x.workspace_id = outsider.id)
    ORDER BY u.id, m.workspace_id, outsider.id LIMIT 1;")
[[ -n "$user_id" && -n "$workspace_id" && -n "$foreign_workspace" ]]
session_id=$(auth_sql -c 'SELECT gen_random_uuid()')
board_id=$(board_sql -c 'SELECT gen_random_uuid()')
auth_sql -q -c "
    BEGIN;
    INSERT INTO public.auth_session_families (id, user_id, family_started_at) VALUES ('$session_id', '$user_id', now());
    INSERT INTO public.refresh_tokens (id, family_id, user_id, expires_at, session_token_version, family_started_at)
    VALUES (gen_random_uuid(), '$session_id', '$user_id', now() + interval '10 minutes', $token_version, now());
    COMMIT;"
board_sql -q -c "INSERT INTO public.boards (id, workspace_id, name) VALUES ('$board_id', '$workspace_id', 'Gate A smoke')"
todo_col_id=$(board_sql -q -c "INSERT INTO public.columns (board_id, name, position, status_category) VALUES ('$board_id', 'TODO', 0, 'TODO') RETURNING id" | sed -n '1p')
inprog_col_id=$(board_sql -q -c "INSERT INTO public.columns (board_id, name, position, status_category) VALUES ('$board_id', 'IN_PROGRESS', 1, 'IN_PROGRESS') RETURNING id" | sed -n '1p')

base64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
iat=$(date +%s)
jti=$(auth_sql -c 'SELECT gen_random_uuid()')
jwt_header=$(printf '%s' '{"alg":"EdDSA","kid":"gate-a-smoke"}' | base64url)
jwt_claims=$(python3 -c 'import json, sys
user, email, version, session, token_id, issued = sys.argv[1:]
print(json.dumps(dict(sub=user, email=email, tv=int(version), sid=session, jti=token_id, iat=int(issued),
                      exp=int(issued) + 300, iss="devflow-split-auth", aud="devflow-split-api", type="access")))' \
    "$user_id" "$user_email" "$token_version" "$session_id" "$jti" "$iat" | base64url)
printf '%s' "$jwt_header.$jwt_claims" > "$SPLIT_SECRETS/signing-input"
signature=$(openssl pkeyutl -sign -rawin -keyform DER -inkey "$SPLIT_SECRETS/smoke-private.der" \
    -in "$SPLIT_SECRETS/signing-input" | base64url)
access="$jwt_header.$jwt_claims.$signature"
forged_first=A
[[ "$signature" != A* ]] || forged_first=B
forged="$jwt_header.$jwt_claims.$forged_first${signature:1}"
boards_path="/api/v1/workspaces/$workspace_id/boards"
gateway_get() {
    stack exec -T gateway curl -fsS --max-time 5 -H "Authorization: Bearer $access" "http://localhost:8080$1"
}
gateway_get /api/v1/auth/me | python3 -c 'import json, sys; assert json.load(sys.stdin)["id"] == sys.argv[1]' "$user_id"
gateway_get "$boards_path" | python3 -c 'import json, sys
board, workspace = sys.argv[1:]
rows = json.load(sys.stdin)
assert any(r["id"] == board for r in rows) and all(r["workspaceId"] == workspace for r in rows)' "$board_id" "$workspace_id"
assert_service_deny gateway 403 GET "/api/v1/workspaces/$foreign_workspace/boards" "Authorization: Bearer $access"
for path in /api/v1/auth/me "$boards_path"; do
    assert_service_deny gateway 401 GET "$path" "Authorization: Bearer $forged" AUTH_INVALID_TOKEN
done

# End-to-end live Board create/move + RabbitMQ relay -> Notification inbox across Notification stop/restart
notif_sql() { stack exec -T postgres psql -U postgres -d devflow_notification -XAt -v ON_ERROR_STOP=1 "$@"; }
stack stop notification >/dev/null
created_json=$(stack exec -T gateway curl -fsS --max-time 5 -X POST \
    -H "Authorization: Bearer $access" -H 'Content-Type: application/json' \
    -d "{\"workspaceId\":\"$workspace_id\",\"boardId\":\"$board_id\",\"title\":\"Gate A live task\",\"assigneeIds\":[\"$user_id\"]}" \
    "http://localhost:8080/api/v1/columns/$todo_col_id/tasks")
task_id=$(printf '%s' "$created_json" | python3 -c 'import json, sys; d=json.load(sys.stdin); assert d["version"]==1; print(d["id"])')
git_json=$(stack exec -T gateway curl -fsS --max-time 5 -X POST \
    -H "Authorization: Bearer $access" -H 'Content-Type: application/json' \
    -d "{\"workspaceId\":\"$workspace_id\",\"boardId\":\"$board_id\",\"title\":\"D5 signed task\",\"assigneeIds\":[\"$user_id\"]}" \
    "http://localhost:8080/api/v1/columns/$todo_col_id/tasks")
git_task=$(printf '%s' "$git_json" | python3 -c 'import json, sys; d=json.load(sys.stdin); assert d["version"]==1; print(d["id"])')
moved_json=$(stack exec -T gateway curl -fsS --max-time 5 -X PATCH \
    -H "Authorization: Bearer $access" -H 'Content-Type: application/json' \
    -d "{\"workspaceId\":\"$workspace_id\",\"targetColumnId\":\"$inprog_col_id\",\"expectedVersion\":1}" \
    "http://localhost:8080/api/v1/tasks/$task_id/move")
printf '%s' "$moved_json" | python3 -c 'import json, sys; assert json.load(sys.stdin)["version"] == 2'
stale_code=$(stack exec -T gateway curl -sS --max-time 5 -X PATCH -o /dev/null -w '%{http_code}' \
    -H "Authorization: Bearer $access" -H 'Content-Type: application/json' \
    -d "{\"workspaceId\":\"$workspace_id\",\"targetColumnId\":\"$todo_col_id\",\"expectedVersion\":1}" \
    "http://localhost:8080/api/v1/tasks/$task_id/move")
[[ "$stale_code" == "409" ]]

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

# Notification REST through the gateway, with the real Auth session and membership decisions.
# The consumer starts before HTTP does, so a delivered event does not mean REST is ready.
stack up -d --wait --no-deps --no-recreate notification
notif_call() {
    stack exec -T gateway curl --fail-with-body -sS --max-time 10 -X "$1" -H "Authorization: Bearer $access" \
        -H 'Content-Type: application/json' ${3:+-d "$3"} "http://localhost:8080/api/v1/notifications$2"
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
echo "Notification REST through real Auth and Board: PASS"

# Live STOMP CONNECT over WebSocket /ws: valid JWT -> CONNECTED, revoked JWT -> ERROR
stomp_connect_check() {
    local token=$1 expected_frame=$2
    stack exec -T gateway java -jar /opt/devflow/boot.jar stomp-probe "$token" "$expected_frame"
}
stomp_connect_check "$access" "CONNECTED"

auth_sql -q -c "UPDATE public.refresh_tokens SET revoked_at=now() WHERE family_id='$session_id'"
stomp_connect_check "$access" "ERROR"
for path in /api/v1/auth/me "$boards_path" /api/v1/notifications; do
    assert_service_deny gateway 401 GET "$path" "Authorization: Bearer $access" AUTH_SESSION_REVOKED
done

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
echo "GATE A LOCAL MULTI-PROCESS SMOKE: PASS"
