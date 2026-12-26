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
stack() { docker compose -f compose.split.yml "$@"; }

cleanup() {
    local rc=$?
    if (( rc != 0 )); then
        stack logs --tail 60 auth board gateway || true
    fi
    stack down -v --remove-orphans >/dev/null 2>&1 || true
    for module in auth board gitci ai notification gateway; do
        docker image rm "$COMPOSE_PROJECT_NAME-$module:local" >/dev/null 2>&1 || true
    done
    rm -rf "$SPLIT_SECRETS"
    exit "$rc"
}
trap cleanup EXIT

for secret in admin {auth,board,gitci,ai,notification}_{runtime,migration}; do
    openssl rand -hex 32 > "$SPLIT_SECRETS/$secret"
done
printf 'default_user = devflow\ndefault_pass = %s\n' "$(openssl rand -hex 32)" > "$SPLIT_SECRETS/broker"
printf 'requirepass %s\n' "$(openssl rand -hex 32)" > "$SPLIT_SECRETS/cache"
chmod 0444 "$SPLIT_SECRETS"/*

echo "[1/5] Validating private compose config & building 6 split images..."
stack --profile provision config --format json | python3 scripts/split/verify_stack.py
stack build --quiet

echo "[2/5] Provisioning 5 PostgreSQL 17 databases & booting 6 isolated services..."
stack up -d --wait postgres
stack run -T --rm --no-deps provision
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
    local service=$1 expected_code=$2 method=$3 path=$4 extra_header=${5:-}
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
    status=$(tail -n 2 "$body_file" | head -n 1)
    if [[ "$status" != "$expected_code" || "$content_type" != *"application/problem+json"* ]]; then
        echo "FAIL $service $method $path: got HTTP $status ($content_type), expected $expected_code problem+json" >&2
        cat "$body_file" >&2
        rm -f "$body_file"
        exit 1
    fi
    rm -f "$body_file"
}
assert_service_deny gateway 404 POST /api/v1/auth/register
assert_service_deny gateway 404 GET /api/v1/boards/health
assert_service_deny gateway 404 DELETE /api/v1/tasks/00000000-0000-4000-8000-000000000085
assert_service_deny gateway 403 GET /api/v1/auth/me "X-DevFlow-Actor-Id: 00000000-0000-4000-8000-000000000001"
assert_service_deny gateway 403 POST /api/v1/boards "X-HTTP-Method-Override: DELETE"
assert_service_deny gateway 403 GET '/api/v1/tasks/me;jsessionid=abc'
assert_service_deny gateway 403 GET '/api/v1/boards/%68ealth'
# Direct-owner enforcement on service-auth (devflow.split.owner=auth):
assert_service_deny auth 403 POST /api/v1/auth/register
assert_service_deny auth 404 GET /api/v1/tasks/me
enc_status=$(stack exec -T gateway curl -sS --max-time 5 -o /dev/null -w '%{http_code}' 'http://localhost:8080/api/v1/boards/%2fhealth')
[[ "$enc_status" == "400" || "$enc_status" == "403" ]]

# Positive gateway -> owner forwarding and /ws STOMP origin enforcement:
ai_body=$(stack exec -T gateway curl -fsS --max-time 5 'http://localhost:8080/api/v1/ai/health')
[[ "$ai_body" == *'"service":"ai"'* ]]
prov_body=$(stack exec -T gateway curl -fsS --max-time 5 'http://localhost:8080/api/v1/auth/providers')
[[ "$prov_body" == *'"registrationOpen":false'* ]]
ws_null_status=$(stack exec -T gateway curl -sS --max-time 5 -H 'Origin: null' -o /dev/null -w '%{http_code}' 'http://localhost:8080/ws')
[[ "$ws_null_status" == "403" ]]
ws_noupgrade_status=$(stack exec -T gateway curl -sS --max-time 5 -o /dev/null -w '%{http_code}' 'http://localhost:8080/ws')
[[ "$ws_noupgrade_status" == "426" ]]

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

echo "GATE A LOCAL MULTI-PROCESS SMOKE: PASS"
