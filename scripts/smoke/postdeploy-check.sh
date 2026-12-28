#!/usr/bin/env bash
# DevFlow read-only post-deploy check (T-085 task 11.1).
#
# Safe against a production deployment: every probe is a GET. It never signs in,
# refreshes tokens, creates, updates or deletes anything. Supply a pre-issued,
# short-lived access token instead of account credentials.
#
# Usage:
#   SMOKE_ACCESS_TOKEN='<short-lived JWT>' \
#   scripts/smoke/postdeploy-check.sh --api-url https://app.example.com
#
# Why no login: the former POST /api/v1/auth/login mode created session state and
# refreshed tokens. Gate D10 promotion probes must not mutate sessions or business data.
#
# For a backend reachable at the same origin as the SPA, pass the app URL as --api-url:
# the SPA edge proxies /api and /ws. Pass --management-url only when the actuator port is
# reachable from where the check runs (it normally is not, by design).
#
# --split is for the five-service stack (scripts/split/hosted.sh probe). Its gateway keeps the
# health routes of the modules closed, so they must answer 404, and /api/v1/ai/health stays open.
#
# Environment:
#   SMOKE_ACCESS_TOKEN          Pre-issued short-lived access token (required for P2 checks)
#   SMOKE_ACCESS_TOKEN_FILE     Alternative: file containing the token (chmod 600 recommended)
#   SMOKE_EXPECT_EMAIL          Expected /api/v1/auth/me email (optional)
#   SMOKE_EXPECT_GITHUB_OAUTH=1 Require the providers endpoint to advertise GitHub
#   SMOKE_EXPECT_AI_PROVIDER    Expected provider label in /api/v1/ai/health (default: skip)
#   SMOKE_TIMEOUT               Per-request timeout in seconds (default 20)
#
# Audited GET allowlist (the only request targets this script may call):
#   /api/v1/{auth,boards,gitci,ai,notifications}/health
#   /actuator/health                       (must be 404 on the public edge)
#   /login                                 (SPA shell, only with --frontend-url)
#   /api/v1/auth/me
#   /api/v1/auth/workspaces
#   /api/v1/workspaces/<uuid>/boards?size=5
#   /api/v1/notifications/unread-count
#   /api/v1/auth/providers
#   /openapi.json or /v3/api-docs          (never probed)
# Any response carrying Set-Cookie fails the check to prove no session mutation.

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

API_URL="${API_URL:-http://localhost:8080}"
FRONTEND_URL="${FRONTEND_URL:-}"
MANAGEMENT_URL="${MANAGEMENT_URL:-}"
PROMETHEUS_URL="${PROMETHEUS_URL:-}"
SMOKE_TIMEOUT="${SMOKE_TIMEOUT:-20}"
SPLIT=0

while [ $# -gt 0 ]; do
  case "$1" in
    --api-url) API_URL="${2:?missing value}"; shift 2 ;;
    --frontend-url) FRONTEND_URL="${2:?missing value}"; shift 2 ;;
    --management-url) MANAGEMENT_URL="${2:?missing value}"; shift 2 ;;
    --split) SPLIT=1; shift ;;
    --prometheus-url) PROMETHEUS_URL="${2:?missing value}"; shift 2 ;;
    --help|-h) sed -n '2,40p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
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
AUDIT_LOG="$TMP_DIR/audit.log"
: > "$AUDIT_LOG"

pass() { PASSED=$((PASSED + 1)); printf '  \033[32mPASS\033[0m %-8s %s\n' "$1" "$2"; }
skip() { SKIPPED=$((SKIPPED + 1)); printf '  \033[33mSKIP\033[0m %-8s %s\n' "$1" "$2"; }
fail() { FAILED=$((FAILED + 1)); FAILED_IDS+=("$1"); printf '  \033[31mFAIL\033[0m %-8s %s%s\n' "$1" "$2" "${3:+ — $3}"; }
section() { printf '\n\033[1m%s\033[0m\n' "$1"; }

# The ONLY HTTP helper in this script. Hard-coded GET: no write verb, body or login path exists.
get() {
  local path="$1" token="${2:-}"
  local args=(-sS --max-time "$SMOKE_TIMEOUT" -X GET "$API_URL$path"
    -H 'Accept: application/json' -D "$TMP_DIR/headers" -o "$TMP_DIR/body" -w '%{http_code}')
  [ -n "$token" ] && args+=(-H "Authorization: Bearer $token")
  LAST_STATUS="$(curl "${args[@]}" 2>/dev/null)" || LAST_STATUS="000"
  LAST_BODY="$(cat "$TMP_DIR/body" 2>/dev/null || true)"
  LAST_HEADERS="$(cat "$TMP_DIR/headers" 2>/dev/null || true)"
  printf 'GET %s -> %s\n' "$path" "$LAST_STATUS" >> "$AUDIT_LOG"
  if printf '%s\n' "$LAST_HEADERS" | grep -qi '^set-cookie:'; then
    fail P0-01 "response must not set session cookies" "$path returned Set-Cookie"
  fi
}

# Read-only helper for an already-authorized GET that lives on another origin (edge/SPA).
get_other() {
  local url="$1"
  LAST_STATUS="$(curl -sS --max-time "$SMOKE_TIMEOUT" -X GET -o "$TMP_DIR/body" -w '%{http_code}' \
    -H 'Accept: application/json' "$url" 2>/dev/null)" || LAST_STATUS="000"
  LAST_BODY="$(cat "$TMP_DIR/body" 2>/dev/null || true)"
  printf 'GET %s -> %s\n' "$url" "$LAST_STATUS" >> "$AUDIT_LOG"
}

json() { printf '%s' "$LAST_BODY" | jq -r "$1" 2>/dev/null; }
expect_status() { if [ "$LAST_STATUS" = "$3" ]; then pass "$1" "$2"; else fail "$1" "$2" "expected HTTP $3, got $LAST_STATUS"; fi; }

section "P0 Pre-issued credential (no login, no mutation)"
if [ -n "${SMOKE_LOGIN_PASSWORD:-}" ] || [ -n "${SMOKE_LOGIN_EMAIL:-}" ]; then
  fail P0-02 "legacy login credentials are not accepted" "use SMOKE_ACCESS_TOKEN; POST /auth/login is forbidden on production probes"
fi
TOKEN="${SMOKE_ACCESS_TOKEN:-}"
if [ -z "$TOKEN" ] && [ -n "${SMOKE_ACCESS_TOKEN_FILE:-}" ]; then
  if [ -r "$SMOKE_ACCESS_TOKEN_FILE" ]; then
    TOKEN="$(tr -d '\r\n' < "$SMOKE_ACCESS_TOKEN_FILE")"
  else
    fail P0-03 "SMOKE_ACCESS_TOKEN_FILE is readable" "$SMOKE_ACCESS_TOKEN_FILE"
  fi
fi
if [ -n "$TOKEN" ]; then
  pass P0-04 "pre-issued access token is present"
else
  fail P0-04 "pre-issued access token is present" "set SMOKE_ACCESS_TOKEN or SMOKE_ACCESS_TOKEN_FILE"
fi

section "P1 Health and edge"
HEALTH_STATUS=200
if [ "$SPLIT" = 1 ]; then
  # Answered by Auth through the gateway, without an account.
  get /api/v1/auth/providers ""
  expect_status P1-01 "gateway and auth answer" 200
  get /api/v1/auth/health ""
  expect_status P1-02 "auth health stays private" 404
  HEALTH_STATUS=404
else
  get /api/v1/auth/health ""
  expect_status P1-01 "auth health" 200
  if [ "$(json .status)" = "UP" ]; then pass P1-02 "auth reports UP"; else fail P1-02 "auth reports UP"; fi
fi

declare -A IDS=( [boards]=P1-03 [gitci]=P1-04 [ai]=P1-05 [notifications]=P1-06 )
for pair in "boards:/api/v1/boards/health" "gitci:/api/v1/gitci/health" "ai:/api/v1/ai/health" "notifications:/api/v1/notifications/health"; do
  module="${pair%%:*}"; path="${pair#*:}"
  get "$path" ""
  if [ "$module" = ai ]; then
    expect_status "${IDS[$module]}" "$module health" 200
  else
    expect_status "${IDS[$module]}" "$module health$([ "$SPLIT" = 0 ] || echo ' stays private')" "$HEALTH_STATUS"
  fi
done

mgmt_get() {
  # Reads actuator through an operator-provided URL or docker exec; never mutates state.
  if [ "$SPLIT" = 1 ]; then return 1  # Each service has its own port 8081. Prometheus reads them.
  elif [ -n "$MANAGEMENT_URL" ]; then curl -sS --max-time "$SMOKE_TIMEOUT" -X GET "$MANAGEMENT_URL$1" 2>/dev/null
  elif command -v docker >/dev/null 2>&1 && (cd "$REPO_ROOT" && docker compose ps -q backend 2>/dev/null | grep -q .); then
    (cd "$REPO_ROOT" && docker compose exec -T backend curl -sS --max-time "$SMOKE_TIMEOUT" -X GET "http://localhost:8081$1" 2>/dev/null)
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

if HEALTH="$(mgmt_get /actuator/health 2>/dev/null)"; then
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

get /actuator/health ""
expect_status P1-10 "actuator is not public" 404

if [ -n "$FRONTEND_URL" ]; then
  get_other "$FRONTEND_URL/login"
  if [ "$LAST_STATUS" = "200" ] && printf '%s' "$LAST_BODY" | grep -q '<div id="root"'; then
    pass P1-11 "SPA shell is served"
  else
    fail P1-11 "SPA shell is served" "HTTP $LAST_STATUS"
  fi
  # The split gateway answers 404 for a list of boards, which it does not have.
  if [ "$SPLIT" = 1 ]; then get_other "$FRONTEND_URL/api/v1/auth/me"; else get_other "$FRONTEND_URL/api/v1/boards"; fi
  if [ "$LAST_STATUS" = "401" ]; then
    pass P1-12 "edge proxies /api and keeps auth"
  else
    fail P1-12 "edge proxies /api and keeps auth" "HTTP $LAST_STATUS"
  fi
else
  skip P1-11 "SPA shell (pass --frontend-url)"
  skip P1-12 "edge /api proxy"
fi

if [ -n "$PROMETHEUS_URL" ]; then
  get_other "$PROMETHEUS_URL/api/v1/targets?state=active"
  WANTED=1 JOBS='["devflow-backend"]'
  [ "$SPLIT" = 0 ] || { WANTED=6; JOBS='["gateway","auth","board","gitci","ai","notification"]'; }
  UP="$(printf '%s' "$LAST_BODY" | jq -r --argjson jobs "$JOBS" '[.data.activeTargets[]? | select((.labels.job | IN($jobs[])) and .health=="up")] | length' 2>/dev/null)"
  if [ "${UP:-0}" -ge "$WANTED" ]; then pass P1-13 "Prometheus target is up"; else fail P1-13 "Prometheus target is up"; fi
else
  skip P1-13 "Prometheus target (pass --prometheus-url)"
fi

section "P2 Pre-issued token read-only checks"
if [ -z "$TOKEN" ]; then
  fail P2-00 "pre-issued token is available" "no token; skipping authenticated GET probes"
else
  get /api/v1/auth/me "$TOKEN"
  expect_status P2-01 "pre-issued token is accepted" 200
  if [ "$LAST_STATUS" = "200" ]; then
    if [ -n "${SMOKE_EXPECT_EMAIL:-}" ]; then
      if [ "$(json .email)" = "$SMOKE_EXPECT_EMAIL" ]; then pass P2-02 "profile matches the expected account"; else fail P2-02 "profile matches the expected account" "got $(json .email)"; fi
    else
      skip P2-02 "profile email check (set SMOKE_EXPECT_EMAIL)"
    fi

    get /api/v1/auth/workspaces "$TOKEN"
    expect_status P2-03 "workspace list is readable" 200
    WORKSPACE_ID="$(json '.[0].id')"
    if [ -n "$WORKSPACE_ID" ] && [ "$WORKSPACE_ID" != "null" ]; then
      pass P2-04 "token belongs to a workspace"
      get "/api/v1/workspaces/$WORKSPACE_ID/boards?size=5" "$TOKEN"
      expect_status P2-05 "board list is readable" 200
    else
      skip P2-04 "workspace membership (account has no workspace)"
      skip P2-05 "board list"
    fi
    get /api/v1/notifications/unread-count "$TOKEN"
    expect_status P2-06 "notification count is readable" 200
    get /api/v1/auth/providers ""
    expect_status P2-07 "auth providers endpoint is public" 200
    if [ "${SMOKE_EXPECT_GITHUB_OAUTH:-0}" = "1" ]; then
      if [ "$(json '.github.enabled')" = "true" ]; then
        pass P2-08 "GitHub OAuth is advertised"
      else
        fail P2-08 "GitHub OAuth is advertised" "body: $LAST_BODY"
      fi
    else
      skip P2-08 "GitHub OAuth flag (set SMOKE_EXPECT_GITHUB_OAUTH=1)"
    fi
  else
    for id in P2-02 P2-03 P2-04 P2-05 P2-06 P2-07 P2-08; do skip "$id" "skipped after rejected token"; done
  fi
fi

printf '\n\033[1mAudited GET probes\033[0m:\n'
cat "$AUDIT_LOG"
printf '\n\033[1mResult\033[0m: %d passed, %d failed, %d skipped in %ss\n' "$PASSED" "$FAILED" "$SKIPPED" "$SECONDS"
if [ "$FAILED" -gt 0 ]; then
  printf 'Failed checks: %s\n' "${FAILED_IDS[*]}"
  printf '\033[31mPOST-DEPLOY CHECK FAILED\033[0m\n'
  exit 1
fi
printf '\033[32mPOST-DEPLOY CHECK PASSED\033[0m\n'
exit 0
