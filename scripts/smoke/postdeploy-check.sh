#!/usr/bin/env bash
# DevFlow read-only post-deploy check.
#
# Safe against a production deployment: it only reads health, metrics, the signed-in
# profile, workspaces/boards and notification counts. It never registers, invites,
# creates, updates or deletes anything. Use smoke-test.sh on staging for the writes.
#
# Usage:
#   SMOKE_LOGIN_EMAIL=smoke@your-domain.example \
#   SMOKE_LOGIN_PASSWORD='...' \
#   scripts/smoke/postdeploy-check.sh --api-url https://app.example.com
#
# For a backend reachable at the same origin as the SPA, pass the app URL as --api-url:
# the SPA edge proxies /api and /ws. Pass --management-url only when the actuator port is
# reachable from where the check runs (it normally is not, by design).
#
# Environment:
#   SMOKE_LOGIN_EMAIL / SMOKE_LOGIN_PASSWORD  Pre-verified smoke account (required).
#   SMOKE_EXPECT_GITHUB_OAUTH=1  Require the providers endpoint to advertise GitHub.
#   SMOKE_EXPECT_AI_PROVIDER     Expected provider label in /api/v1/ai/health (default: skip check).
#   SMOKE_TIMEOUT            Per-request timeout in seconds (default 20).

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

API_URL="${API_URL:-http://localhost:8080}"
FRONTEND_URL="${FRONTEND_URL:-}"
MANAGEMENT_URL="${MANAGEMENT_URL:-}"
PROMETHEUS_URL="${PROMETHEUS_URL:-}"
SMOKE_TIMEOUT="${SMOKE_TIMEOUT:-20}"

while [ $# -gt 0 ]; do
  case "$1" in
    --api-url) API_URL="${2:?missing value}"; shift 2 ;;
    --frontend-url) FRONTEND_URL="${2:?missing value}"; shift 2 ;;
    --management-url) MANAGEMENT_URL="${2:?missing value}"; shift 2 ;;
    --prometheus-url) PROMETHEUS_URL="${2:?missing value}"; shift 2 ;;
    --help|-h) sed -n '2,22p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "Unknown option: $1 (try --help)" >&2; exit 2 ;;
  esac
done

API_URL="${API_URL%/}"
FRONTEND_URL="${FRONTEND_URL%/}"
MANAGEMENT_URL="${MANAGEMENT_URL%/}"
PROMETHEUS_URL="${PROMETHEUS_URL%/}"

for tool in curl jq; do
  command -v "$tool" >/dev/null 2>&1 || { echo "Missing required tool: $tool" >&2; exit 2; }
done

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/devflow-postdeploy.XXXXXX")"
chmod 700 "$TMP_DIR"
trap 'rm -rf "$TMP_DIR"' EXIT

PASSED=0; FAILED=0; SKIPPED=0; FAILED_IDS=()
LAST_STATUS=""; LAST_BODY=""; LAST_HEADERS=""

pass() { PASSED=$((PASSED + 1)); printf '  \033[32mPASS\033[0m %-8s %s\n' "$1" "$2"; }
skip() { SKIPPED=$((SKIPPED + 1)); printf '  \033[33mSKIP\033[0m %-8s %s\n' "$1" "$2"; }
fail() { FAILED=$((FAILED + 1)); FAILED_IDS+=("$1"); printf '  \033[31mFAIL\033[0m %-8s %s%s\n' "$1" "$2" "${3:+ — $3}"; }
section() { printf '\n\033[1m%s\033[0m\n' "$1"; }

http() {
  local method="$1" path="$2" data="${3:-}" token="${4:-}"
  local args=(-sS --max-time "$SMOKE_TIMEOUT" -X "$method" "$API_URL$path"
    -H 'Accept: application/json' -D "$TMP_DIR/headers" -o "$TMP_DIR/body" -w '%{http_code}')
  [ -n "$token" ] && args+=(-H "Authorization: Bearer $token")
  [ -n "$data" ] && args+=(-H 'Content-Type: application/json' --data "$data")
  LAST_STATUS="$(curl "${args[@]}" 2>/dev/null)" || LAST_STATUS="000"
  LAST_BODY="$(cat "$TMP_DIR/body" 2>/dev/null || true)"
  LAST_HEADERS="$(cat "$TMP_DIR/headers" 2>/dev/null || true)"
}
json() { printf '%s' "$LAST_BODY" | jq -r "$1" 2>/dev/null; }
header_value() { printf '%s\n' "$LAST_HEADERS" | awk -v want="$1" 'BEGIN{IGNORECASE=1} index($0,":")>0 {k=substr($0,1,index($0,":")-1); v=substr($0,index($0,":")+1); sub(/^[ \t]+/,"",v); sub(/\r$/,"",v); if (tolower(k)==tolower(want)) {print v; exit}}'; }
expect_status() { if [ "$LAST_STATUS" = "$3" ]; then pass "$1" "$2"; else fail "$1" "$2" "expected HTTP $3, got $LAST_STATUS"; fi; }

section "P1 Health and edge"
http GET /api/v1/auth/health ""
expect_status P1-01 "auth health" 200
if [ "$(json .status)" = "UP" ]; then pass P1-02 "auth reports UP"; else fail P1-02 "auth reports UP"; fi

declare -A IDS=( [boards]=P1-03 [gitci]=P1-04 [ai]=P1-05 [notifications]=P1-06 )
for pair in "boards:/api/v1/boards/health" "gitci:/api/v1/gitci/health" "ai:/api/v1/ai/health" "notifications:/api/v1/notifications/health"; do
  module="${pair%%:*}"; path="${pair#*:}"
  http GET "$path" ""
  expect_status "${IDS[$module]}" "$module health" 200
done

mgmt_get() {
  if [ -n "$MANAGEMENT_URL" ]; then curl -sS --max-time "$SMOKE_TIMEOUT" "$MANAGEMENT_URL$1" 2>/dev/null
  elif command -v docker >/dev/null 2>&1 && (cd "$REPO_ROOT" && docker compose ps -q backend 2>/dev/null | grep -q .); then
    (cd "$REPO_ROOT" && docker compose exec -T backend curl -sS --max-time "$SMOKE_TIMEOUT" "http://localhost:8081$1" 2>/dev/null)
  else return 1; fi
}

if [ -n "${SMOKE_EXPECT_AI_PROVIDER:-}" ]; then
  if AI_HEALTH="$(mgmt_get /actuator/health 2>/dev/null)"; then
    PROVIDER="$(printf '%s' "$AI_HEALTH" | jq -r '.components.aiProvider.details.provider // empty' 2>/dev/null)"
    if [ "$PROVIDER" = "$SMOKE_EXPECT_AI_PROVIDER" ]; then
      pass P1-07 "AI provider is $SMOKE_EXPECT_AI_PROVIDER"
    else
      fail P1-07 "AI provider is $SMOKE_EXPECT_AI_PROVIDER" "got '$PROVIDER'"
    fi
  else
    skip P1-07 "AI provider label (actuator unreachable)"
  fi
else
  skip P1-07 "AI provider label (set SMOKE_EXPECT_AI_PROVIDER)"
fi

if HEALTH="$(mgmt_get /actuator/health)"; then
  if [ "$(printf '%s' "$HEALTH" | jq -r .status 2>/dev/null)" = "UP" ] && [ "$(printf '%s' "$HEALTH" | jq -r .components.db.status 2>/dev/null)" = "UP" ]; then
    pass P1-08 "actuator and database are UP"
  else
    fail P1-08 "actuator and database are UP" "body: $HEALTH"
  fi
  METRICS="$(mgmt_get /actuator/prometheus || true)"
  case "$METRICS" in
    *http_server_requests_seconds*) pass P1-09 "Prometheus metrics are served on the management port" ;;
    *) fail P1-09 "Prometheus metrics are served on the management port" ;;
  esac
else
  skip P1-08 "actuator health (internal management port; set --management-url)"
  skip P1-09 "Prometheus metrics"
fi

http GET /actuator/health ""
expect_status P1-10 "actuator is not public" 404

if [ -n "$FRONTEND_URL" ]; then
  STATUS="$(curl -sS -o "$TMP_DIR/body" -w '%{http_code}' --max-time "$SMOKE_TIMEOUT" "$FRONTEND_URL/login" 2>/dev/null || echo 000)"
  if [ "$STATUS" = "200" ] && grep -q '<div id="root"' "$TMP_DIR/body"; then pass P1-11 "SPA shell is served"; else fail P1-11 "SPA shell is served" "HTTP $STATUS"; fi
  STATUS="$(curl -sS -o /dev/null -w '%{http_code}' --max-time "$SMOKE_TIMEOUT" "$FRONTEND_URL/api/v1/boards" 2>/dev/null || echo 000)"
  if [ "$STATUS" = "401" ]; then pass P1-12 "edge proxies /api and keeps auth"; else fail P1-12 "edge proxies /api and keeps auth" "HTTP $STATUS"; fi
else
  skip P1-11 "SPA shell (pass --frontend-url)"
  skip P1-12 "edge /api proxy"
fi

if [ -n "$PROMETHEUS_URL" ]; then
  PROM="$(curl -sS --max-time 5 "$PROMETHEUS_URL/api/v1/targets?state=active" 2>/dev/null || true)"
  UP="$(printf '%s' "$PROM" | jq -r '[.data.activeTargets[]? | select(.labels.job=="devflow-backend" and .health=="up")] | length' 2>/dev/null)"
  if [ "${UP:-0}" -ge 1 ]; then pass P1-13 "Prometheus target is up"; else fail P1-13 "Prometheus target is up"; fi
else
  skip P1-13 "Prometheus target (pass --prometheus-url)"
fi

section "P2 Authenticated read-only checks"
if [ -z "${SMOKE_LOGIN_EMAIL:-}" ] || [ -z "${SMOKE_LOGIN_PASSWORD:-}" ]; then
  fail P2-00 "smoke credentials are set" "SMOKE_LOGIN_EMAIL / SMOKE_LOGIN_PASSWORD are required"
else
  LOGIN_BODY="$(jq -nc --arg e "$SMOKE_LOGIN_EMAIL" --arg p "$SMOKE_LOGIN_PASSWORD" '{email:$e,password:$p}')"
  http POST /api/v1/auth/login "$LOGIN_BODY"
  expect_status P2-01 "smoke account can sign in" 200
  TOKEN="$(json .accessToken)"
  if [ -n "$TOKEN" ] && [ "$TOKEN" != "null" ]; then
    pass P2-02 "login returns an access token"
    http GET /api/v1/auth/me "" "$TOKEN"
    expect_status P2-03 "/me returns the profile" 200
    if [ "$(json .email)" = "$SMOKE_LOGIN_EMAIL" ]; then pass P2-04 "profile matches the smoke account"; else fail P2-04 "profile matches the smoke account"; fi

    http GET /api/v1/auth/workspaces "" "$TOKEN"
    expect_status P2-05 "workspace list is readable" 200
    WORKSPACE_ID="$(json '.[0].id')"
    if [ -n "$WORKSPACE_ID" ] && [ "$WORKSPACE_ID" != "null" ]; then
      pass P2-06 "smoke account belongs to a workspace"
      http GET "/api/v1/workspaces/$WORKSPACE_ID/boards?size=5" "" "$TOKEN"
      expect_status P2-07 "board list is readable" 200
    else
      skip P2-06 "workspace membership (account has no workspace)"
      skip P2-07 "board list"
    fi
    http GET /api/v1/notifications/unread-count "" "$TOKEN"
    expect_status P2-08 "notification count is readable" 200
    http GET /api/v1/auth/providers ""
    expect_status P2-09 "auth providers endpoint is public" 200
    if [ "${SMOKE_EXPECT_GITHUB_OAUTH:-0}" = "1" ]; then
      if [ "$(json '.github.enabled')" = "true" ]; then
        pass P2-10 "GitHub OAuth is advertised"
      else
        fail P2-10 "GitHub OAuth is advertised" "body: $LAST_BODY"
      fi
    else
      skip P2-10 "GitHub OAuth flag (set SMOKE_EXPECT_GITHUB_OAUTH=1)"
    fi
  else
    fail P2-02 "login returns an access token"
    for id in P2-03 P2-04 P2-05 P2-06 P2-07 P2-08 P2-09 P2-10; do skip "$id" "skipped after failed login"; done
  fi
fi

printf '\n\033[1mResult\033[0m: %d passed, %d failed, %d skipped in %ss\n' "$PASSED" "$FAILED" "$SKIPPED" "$SECONDS"
if [ "$FAILED" -gt 0 ]; then
  printf 'Failed checks: %s\n' "${FAILED_IDS[*]}"
  printf '\033[31mPOST-DEPLOY CHECK FAILED\033[0m\n'
  exit 1
fi
printf '\033[32mPOST-DEPLOY CHECK PASSED\033[0m\n'
exit 0