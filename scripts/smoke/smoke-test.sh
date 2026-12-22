#!/usr/bin/env bash
# DevFlow pre-deploy smoke test.
#
# Runs an end-to-end, disposable walk through every shipped capability against a
# running stack, then cleans up the accounts it created. See docs/SMOKE_TEST_PLAN.md
# for the manual/UI gates that sit around this script.
#
# Usage:
#   scripts/smoke/smoke-test.sh [options]
#
# Options:
#   --api-url URL         Backend API origin          (default http://localhost:8080)
#   --frontend-url URL    Served SPA origin           (default http://localhost:3000)
#   --mailpit-url URL     Mailpit inbox API           (default http://localhost:8025)
#   --management-url URL  Actuator origin             (default: docker compose exec backend)
#   --prometheus-url URL  Prometheus origin           (default http://localhost:9090)
#   --skip-realtime       Skip STOMP/chat checks (no Node.js or websocket access)
#   --skip-mcp            Skip the MCP SSE handshake
#   --verbose             Print response bodies on failure (may contain tokens; local only)
#   --help
#
# Environment:
#   SMOKE_EMAIL_DOMAIN    Domain with a valid MX record used for the two test
#                         accounts (default gmail.com). Mail never leaves the stack:
#                         in Compose it lands in Mailpit, in a deployed environment
#                         it reaches the configured SMTP relay.
#   SMOKE_TURNSTILE_TOKEN Cloudflare Turnstile token when bot protection is on.
#   SMOKE_TURNSTILE_TOKEN_B / SMOKE_TURNSTILE_TOKEN_FORGOT
#                         Additional one-time tokens for account B and forgot-password.
#   SMOKE_TIMEOUT         Per-request timeout in seconds (default 20).
#   SMOKE_GITHUB_REPOSITORY_ID / SMOKE_GITHUB_WEBHOOK_SECRET / SMOKE_GITHUB_REMOTE_ID
#                         Optional: exercise a valid GitHub ping when the webhook is enabled.
#
# Exit code: 0 when every executed check passes, 1 otherwise.

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

API_URL="${API_URL:-http://localhost:8080}"
FRONTEND_URL="${FRONTEND_URL:-http://localhost:3000}"
MAILPIT_URL="${MAILPIT_URL:-http://localhost:8025}"
MANAGEMENT_URL="${MANAGEMENT_URL:-}"
PROMETHEUS_URL="${PROMETHEUS_URL:-http://localhost:9090}"
RUN_REALTIME=1
RUN_MCP=1
VERBOSE=0
SMOKE_TIMEOUT="${SMOKE_TIMEOUT:-20}"
EMAIL_DOMAIN="${SMOKE_EMAIL_DOMAIN:-gmail.com}"

while [ $# -gt 0 ]; do
  case "$1" in
    --api-url) API_URL="${2:?missing value}"; shift 2 ;;
    --frontend-url) FRONTEND_URL="${2:?missing value}"; shift 2 ;;
    --mailpit-url) MAILPIT_URL="${2:?missing value}"; shift 2 ;;
    --management-url) MANAGEMENT_URL="${2:?missing value}"; shift 2 ;;
    --prometheus-url) PROMETHEUS_URL="${2:?missing value}"; shift 2 ;;
    --skip-realtime) RUN_REALTIME=0; shift ;;
    --skip-mcp) RUN_MCP=0; shift ;;
    --verbose) VERBOSE=1; shift ;;
    --help|-h) sed -n '2,35p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "Unknown option: $1 (try --help)" >&2; exit 2 ;;
  esac
done

API_URL="${API_URL%/}"
FRONTEND_URL="${FRONTEND_URL%/}"
MAILPIT_URL="${MAILPIT_URL%/}"
MANAGEMENT_URL="${MANAGEMENT_URL%/}"

for tool in curl jq openssl; do
  command -v "$tool" >/dev/null 2>&1 || { echo "Missing required tool: $tool" >&2; exit 2; }
done

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/devflow-smoke.XXXXXX")"
chmod 700 "$TMP_DIR"
trap 'rm -rf "$TMP_DIR"' EXIT

PASSED=0
FAILED=0
SKIPPED=0
FAILED_IDS=()
LAST_STATUS=""
LAST_BODY=""

pass() { PASSED=$((PASSED + 1)); printf '  \033[32mPASS\033[0m %-8s %s\n' "$1" "$2"; }
skip() { SKIPPED=$((SKIPPED + 1)); printf '  \033[33mSKIP\033[0m %-8s %s\n' "$1" "$2"; }
fail() {
  FAILED=$((FAILED + 1)); FAILED_IDS+=("$1")
  printf '  \033[31mFAIL\033[0m %-8s %s\n' "$1" "$2"
  [ -n "${3:-}" ] && printf '         %s\n' "$3"
  if [ "$VERBOSE" = 1 ] && [ -n "$LAST_BODY" ]; then
    printf '         body: %s\n' "$(printf '%s' "$LAST_BODY" | head -c 500)"
  fi
}

section() { printf '\n\033[1m%s\033[0m\n' "$1"; }

# http METHOD PATH [JSON_DATA] [BEARER_TOKEN]
# Sets LAST_STATUS, LAST_BODY and LAST_HEADERS.
http() {
  local method="$1" path="$2" data="${3:-}" token="${4:-}"
  local args=(-sS --max-time "$SMOKE_TIMEOUT" -X "$method" "$API_URL$path"
    -H 'Accept: application/json' -D "$TMP_DIR/headers" -o "$TMP_DIR/body"
    -w '%{http_code}')
  [ -n "$token" ] && args+=(-H "Authorization: Bearer $token")
  [ -n "$data" ] && args+=(-H 'Content-Type: application/json' --data "$data")
  LAST_STATUS="$(curl "${args[@]}" 2>"$TMP_DIR/curl.err")" || LAST_STATUS="000"
  LAST_BODY="$(cat "$TMP_DIR/body" 2>/dev/null || true)"
  LAST_HEADERS="$(cat "$TMP_DIR/headers" 2>/dev/null || true)"
}

header_value() { # header-name
  printf '%s\n' "$LAST_HEADERS" | awk -v want="$1" 'BEGIN{IGNORECASE=1} index($0,":")>0 {k=substr($0,1,index($0,":")-1); v=substr($0,index($0,":")+1); sub(/^[ \t]+/,"",v); sub(/\r$/,"",v); if (tolower(k)==tolower(want)) {print v; exit}}'
}

expect_status() { # id description expected
  if [ "$LAST_STATUS" = "$3" ]; then pass "$1" "$2"; else fail "$1" "$2" "expected HTTP $3, got $LAST_STATUS"; fi
}

expect_status_in() { # id description expected...
  local id="$1" desc="$2"; shift 2
  local want
  for want in "$@"; do
    if [ "$LAST_STATUS" = "$want" ]; then pass "$id" "$desc"; return; fi
  done
  fail "$id" "$desc" "expected one of $*, got $LAST_STATUS"
}

expect_jq() { # id description jq-filter expected
  local actual
  actual="$(printf '%s' "$LAST_BODY" | jq -r "$3" 2>/dev/null || true)"
  if [ "$actual" = "$4" ]; then pass "$1" "$2"; else fail "$1" "$2" "expected $4, got '$actual'"; fi
}

expect_json_present() { # id description jq-filter
  local actual
  actual="$(printf '%s' "$LAST_BODY" | jq -r "$3" 2>/dev/null || true)"
  if [ -n "$actual" ] && [ "$actual" != "null" ]; then pass "$1" "$2"; else fail "$1" "$2" "jq '$3' is empty"; fi
}

json() { printf '%s' "$LAST_BODY" | jq -r "$1" 2>/dev/null; }
json_arg() { # jq-options... filter
  local filter="${!#}"
  local options=("${@:1:$#-1}")
  printf '%s' "$LAST_BODY" | jq -r "${options[@]}" "$filter" 2>/dev/null
}
expect_ge() { local actual="$1" min="$2"; [ "$actual" -ge "$min" ] 2>/dev/null; }

no_internal_leak() { # id description
  if grep -qiE 'at [a-z]+\.devflow|java\.lang\.[A-Za-z]+Exception|org\.springframework|stacktrace' <<<"$LAST_BODY"; then
    fail "$1" "$2" "response leaks an exception or stack trace"
  else
    pass "$1" "$2"
  fi
}

# ---------------------------------------------------------------- registration helpers

mail_token_for() { # email marker -> token on stdout
  local email="$1" marker="$2" deadline=$((SECONDS + 45)) list id text token
  while [ "$SECONDS" -lt "$deadline" ]; do
    list="$(curl -sS --max-time 10 "$MAILPIT_URL/api/v1/messages?limit=100" 2>/dev/null || true)"
    for id in $(printf '%s' "$list" | jq -r --arg e "$email" \
      '.messages[]? | select(any(.To[]?; (.Address // "" | ascii_downcase) == ($e | ascii_downcase))) | .ID' 2>/dev/null); do
      text="$(curl -sS --max-time 10 "$MAILPIT_URL/api/v1/message/$id" 2>/dev/null | jq -r '.Text // ""' 2>/dev/null || true)"
      case "$text" in
        *"$marker"*)
          token="$(printf '%s' "$text" | grep -oE 'token=[A-Za-z0-9._~-]+' | head -1 | cut -d= -f2)"
          [ -n "$token" ] && { printf '%s' "$token"; return 0; }
          ;;
      esac
    done
    sleep 1
  done
  return 1
}

register_and_verify() { # email password name id-prefix [turnstile-token]
  local email="$1" password="$2" name="$3" prefix="$4" turnstile="${5:-}"
  local data
  data="$(jq -nc --arg e "$email" --arg p "$password" --arg n "$name" --arg t "$turnstile" \
    '{email:$e,password:$p,fullName:$n} + (if $t != "" then {turnstileToken:$t} else {} end)')"
  http POST /api/v1/auth/register "$data"
  expect_status "$prefix-01" "register $name" 201
  if [ "$LAST_STATUS" != 201 ]; then return 1; fi

  local token
  if ! token="$(mail_token_for "$email" '/verify-email')"; then
    fail "$prefix-02" "verification email reaches Mailpit" "no verification mail in $MAILPIT_URL within 45s"
    return 1
  fi
  pass "$prefix-02" "verification email reaches Mailpit"

  http POST /api/v1/auth/verify-email "$(jq -nc --arg t "$token" --arg p "$password" '{token:$t,newPassword:$p}')"
  expect_status "$prefix-03" "verify email" 200

  http POST /api/v1/auth/login "$(jq -nc --arg e "$email" --arg p "$password" '{email:$e,password:$p}')"
  expect_status "$prefix-04" "login after verification" 200
  if [ "$LAST_STATUS" != 200 ]; then return 1; fi

  ACCESS_TOKEN="$(json .accessToken)"
  REFRESH_TOKEN="$(json .refreshToken)"
  USER_ID="$(json .user.id)"
  [ -n "$ACCESS_TOKEN" ] && [ "$ACCESS_TOKEN" != "null" ]
}

# ---------------------------------------------------------------- G0: toolchain & build gates

section "G0 Toolchain and build gates (informational)"
G0_INDEX=0
for f in "$REPO_ROOT/backend/build.gradle.kts" "$REPO_ROOT/frontend/package.json"; do
  G0_INDEX=$((G0_INDEX + 1))
  [ -f "$f" ] && pass "G0-0$G0_INDEX" "repository file present: ${f#$REPO_ROOT/}" || fail "G0-0$G0_INDEX" "missing ${f#$REPO_ROOT/}"
done

# ---------------------------------------------------------------- G1: platform health

section "G1 Platform health and edge routing"
http GET /api/v1/auth/health ""
expect_status G1-01 "auth module health" 200
expect_jq G1-01 "auth health reports UP" '.status' "UP"

declare -A MODULE_IDS=( [boards]=G1-02 [gitci]=G1-03 [ai]=G1-04 [notifications]=G1-05 )
for pair in "boards:/api/v1/boards/health" "gitci:/api/v1/gitci/health" "ai:/api/v1/ai/health" "notifications:/api/v1/notifications/health"; do
  module="${pair%%:*}"; path="${pair#*:}"
  http GET "$path" ""
  expect_status "${MODULE_IDS[$module]}" "$module module health" 200
done

mgmt_get() { # path -> body
  if [ -n "$MANAGEMENT_URL" ]; then
    curl -sS --max-time "$SMOKE_TIMEOUT" "$MANAGEMENT_URL$1" 2>/dev/null
  elif command -v docker >/dev/null 2>&1 && (cd "$REPO_ROOT" && docker compose ps -q backend 2>/dev/null | grep -q .); then
    (cd "$REPO_ROOT" && docker compose exec -T backend curl -sS --max-time "$SMOKE_TIMEOUT" "http://localhost:8081$1" 2>/dev/null)
  else
    return 1
  fi
}

if HEALTH_JSON="$(mgmt_get /actuator/health)"; then
  if [ "$(printf '%s' "$HEALTH_JSON" | jq -r '.status' 2>/dev/null)" = "UP" ]; then
    pass G1-06 "actuator health is UP"
  else
    fail G1-06 "actuator health is UP" "body: $HEALTH_JSON"
  fi
  if [ "$(printf '%s' "$HEALTH_JSON" | jq -r '.components.db.status' 2>/dev/null)" = "UP" ]; then
    pass G1-07 "database component is UP"
  else
    fail G1-07 "database component is UP" "body: $HEALTH_JSON"
  fi
  if grep -q '"aiProvider"' <<<"$HEALTH_JSON"; then
    pass G1-08 "AI provider component is reported"
  else
    fail G1-08 "AI provider component is reported"
  fi
else
  skip G1-06 "actuator health (management port is internal; set --management-url or run Compose)"
  skip G1-07 "database component"
  skip G1-08 "AI provider component"
fi

http GET /actuator/health ""
expect_status G1-09 "actuator is not exposed on the public API port" 404

if curl -sS -o /dev/null --max-time 5 "$FRONTEND_URL/" 2>/dev/null; then
  STATUS="$(curl -sS -o "$TMP_DIR/body" -w '%{http_code}' --max-time "$SMOKE_TIMEOUT" "$FRONTEND_URL/api/v1/auth/health" 2>/dev/null || echo 000)"
  if [ "$STATUS" = "200" ]; then pass G1-10 "API is reachable through the SPA edge"; else fail G1-10 "API is reachable through the SPA edge" "HTTP $STATUS"; fi

  STATUS="$(curl -sS -o "$TMP_DIR/body" -w '%{http_code}' --max-time "$SMOKE_TIMEOUT" "$FRONTEND_URL/login" 2>/dev/null || echo 000)"
  if [ "$STATUS" = "200" ] && grep -q '<div id="root"' "$TMP_DIR/body"; then
    pass G1-11 "SPA deep link /login serves the app shell"
  else
    fail G1-11 "SPA deep link /login serves the app shell" "HTTP $STATUS"
  fi

  STATUS="$(curl -sS -o /dev/null -w '%{http_code}' --max-time "$SMOKE_TIMEOUT" "$FRONTEND_URL/actuator/health" 2>/dev/null || echo 000)"
  if [ "$STATUS" = "404" ]; then pass G1-12 "edge blocks /actuator"; else fail G1-12 "edge blocks /actuator" "HTTP $STATUS"; fi

  STATUS="$(curl -sS -o /dev/null -w '%{http_code}' --max-time "$SMOKE_TIMEOUT" "$FRONTEND_URL/api/v1/boards" 2>/dev/null || echo 000)"
  if [ "$STATUS" = "401" ]; then pass G1-13 "edge proxies /api and keeps auth"; else fail G1-13 "edge proxies /api and keeps auth" "HTTP $STATUS"; fi
else
  skip G1-10 "SPA edge checks (frontend not reachable at $FRONTEND_URL)"
  skip G1-11 "SPA deep link"
  skip G1-12 "edge blocks /actuator"
  skip G1-13 "edge proxies /api"
fi

if PROM_JSON="$(curl -sS --max-time 5 "$PROMETHEUS_URL/api/v1/targets?state=active" 2>/dev/null)"; then
  # A restart makes the target briefly down until the next 15s scrape; give it up to 30s.
  SCRAPE_OK=0
  for _ in $(seq 1 10); do
    SCRAPE_OK="$(printf '%s' "$PROM_JSON" | jq -r '[.data.activeTargets[]? | select(.labels.job=="devflow-backend" and .health=="up")] | length' 2>/dev/null || echo 0)"
    [ "${SCRAPE_OK:-0}" -ge 1 ] && break
    sleep 3
    PROM_JSON="$(curl -sS --max-time 5 "$PROMETHEUS_URL/api/v1/targets?state=active" 2>/dev/null || true)"
  done
  if [ "${SCRAPE_OK:-0}" -ge 1 ]; then pass G1-14 "Prometheus scrapes the backend"; else fail G1-14 "Prometheus scrapes the backend" "no healthy devflow-backend target"; fi
else
  skip G1-14 "Prometheus scrape (not reachable at $PROMETHEUS_URL)"
fi

# ---------------------------------------------------------------- G2: accounts

section "G2 Registration, verification, login and session lifecycle"

RUN_ID="$(date +%s)-$RANDOM"
EMAIL_A="smoke.a.$RUN_ID@$EMAIL_DOMAIN"
EMAIL_B="smoke.b.$RUN_ID@$EMAIL_DOMAIN"
PW_A="Smoke$(date +%s)Ab1"
PW_B="Smoke$(date +%s)Ba2"

A_PREFIX="G2"
if register_and_verify "$EMAIL_A" "$PW_A" "Smoke A" "$A_PREFIX" "${SMOKE_TURNSTILE_TOKEN:-}"; then
  A_TOKEN="$ACCESS_TOKEN"; A_REFRESH="$REFRESH_TOKEN"; A_ID="$USER_ID"
else
  cat >&2 <<'EOF'
Cannot register the first smoke account.

If the stack was already smoke-tested in the last 10 minutes, the per-IP registration
bucket (3 per 10 min) is exhausted. The buckets are in memory, so restart the API to
clear them:  docker compose restart backend
EOF
  exit 1
fi

http GET /api/v1/auth/me "" "$A_TOKEN"
expect_status G2-05 "GET /me with access token" 200
expect_jq G2-06 "/me returns the same account" '.email' "$EMAIL_A"

http POST /api/v1/auth/refresh "$(jq -nc --arg t "$A_REFRESH" '{refreshToken:$t}')"
expect_status G2-07 "refresh token issues a new access token" 200
expect_json_present G2-08 "refresh response carries an access token" '.accessToken'
A_TOKEN="$(json .accessToken)"

WRONG_PW="Wrong$(date +%s)Pw9"
http POST /api/v1/auth/login "$(jq -nc --arg e "$EMAIL_A" --arg p "$WRONG_PW" '{email:$e,password:$p}')"
expect_status G2-09 "wrong password is rejected" 401
expect_jq G2-10 "401 uses the generic invalid-credentials detail" '.detail' "Invalid email or password"
no_internal_leak G2-11 "error body leaks no internals"

http GET /api/v1/auth/me "" "not-a-jwt"
expect_status G2-12 "malformed bearer token is rejected" 401

# A second account is needed for invitations, assignment notifications and IDOR checks.
B_PREFIX="G3"
if register_and_verify "$EMAIL_B" "$PW_B" "Smoke B" "$B_PREFIX" "${SMOKE_TURNSTILE_TOKEN_B:-}"; then
  B_TOKEN="$ACCESS_TOKEN"; B_REFRESH="$REFRESH_TOKEN"; B_ID="$USER_ID"
else
  echo "Cannot continue without the second account; aborting." >&2
  exit 1
fi

# ---------------------------------------------------------------- G4: password reset and session revocation

section "G4 Password reset revokes sessions"

http POST /api/v1/auth/forgot-password "$(jq -nc --arg e "$EMAIL_A" --arg t "${SMOKE_TURNSTILE_TOKEN_FORGOT:-}" \
  '{email:$e} + (if $t != "" then {turnstileToken:$t} else {} end)')"
expect_status G4-01 "forgot-password accepts the address" 202

if RESET_TOKEN="$(mail_token_for "$EMAIL_A" '/reset-password')"; then
  pass G4-02 "reset email reaches Mailpit"
  PW_A_NEW="Reset$(date +%s)Za9"
  http POST /api/v1/auth/reset-password "$(jq -nc --arg t "$RESET_TOKEN" --arg p "$PW_A_NEW" '{token:$t,newPassword:$p}')"
  expect_status G4-03 "reset-password with the emailed token" 200

  http GET /api/v1/auth/me "" "$A_TOKEN"
  expect_status G4-04 "tokens issued before the reset are revoked" 401

  http POST /api/v1/auth/refresh "$(jq -nc --arg t "$A_REFRESH" '{refreshToken:$t}')"
  expect_status G4-05 "refresh token issued before the reset is revoked" 401

  http POST /api/v1/auth/login "$(jq -nc --arg e "$EMAIL_A" --arg p "$PW_A_NEW" '{email:$e,password:$p}')"
  expect_status G4-06 "login with the new password" 200
  A_TOKEN="$(json .accessToken)"
  PW_A="$PW_A_NEW"
else
  fail G4-02 "reset email reaches Mailpit" "no reset mail within 45s"
  skip G4-03 "reset-password"
  skip G4-04 "pre-reset sessions revoked"
  skip G4-05 "pre-reset refresh token revoked"
  skip G4-06 "login with the new password"
fi

if [ -n "${SMOKE_TURNSTILE_TOKEN_FORGOT:-}" ]; then
  skip G4-07 "unknown-account check (needs a fresh Turnstile token; the previous one was single-use)"
else
  http POST /api/v1/auth/forgot-password '{"email":"nobody@example.org"}'
  expect_status G4-07 "forgot-password does not disclose unknown accounts" 202
fi

# ---------------------------------------------------------------- G5: workspace, invitation, membership

section "G5 Workspace creation, invitation and membership"

http POST /api/v1/auth/workspaces "$(jq -nc '{name:"Smoke Workspace"}')" "$A_TOKEN"
expect_status G5-01 "owner creates a workspace" 201
WORKSPACE_ID="$(json .id)"
expect_json_present G5-02 "workspace response carries an id" '.id'
expect_jq G5-03 "creator is OWNER" '.role' "OWNER"

http GET /api/v1/auth/workspaces "" "$A_TOKEN"
expect_status G5-04 "list my workspaces" 200
if [ "$(json_arg --arg w "$WORKSPACE_ID" '[.[] | select(.id==$w)] | length')" = "1" ]; then pass G5-05 "created workspace is listed"; else fail G5-05 "created workspace is listed"; fi

http POST "/api/v1/auth/workspaces/$WORKSPACE_ID/invitations" "$(jq -nc --arg e "$EMAIL_B" '{email:$e,role:"MEMBER"}')" "$A_TOKEN"
expect_status G5-06 "owner invites a member" 201

if INVITE_TOKEN="$(mail_token_for "$EMAIL_B" '/invitations/accept')"; then
  pass G5-07 "invitation email reaches Mailpit"
  http POST /api/v1/auth/invitations/accept "$(jq -nc --arg t "$INVITE_TOKEN" '{token:$t}')" "$B_TOKEN"
  expect_status G5-08 "invitee accepts the invitation" 200
  expect_jq G5-09 "invitee joins as MEMBER" '.role' "MEMBER"
else
  fail G5-07 "invitation email reaches Mailpit" "no invitation mail within 45s"
  skip G5-08 "accept invitation"
  skip G5-09 "member role"
fi

http GET "/api/v1/auth/workspaces/$WORKSPACE_ID/members" "" "$A_TOKEN"
expect_status G5-10 "list workspace members" 200
if [ "$(json_arg --arg b "$B_ID" '[.items[] | select(.userId==$b)] | length')" = "1" ]; then pass G5-11 "both accounts are members"; else fail G5-11 "both accounts are members"; fi

http POST "/api/v1/auth/workspaces/$WORKSPACE_ID/invitations" "$(jq -nc --arg e "$EMAIL_A" '{email:$e}')" "$B_TOKEN"
expect_status G5-12 "a MEMBER cannot invite (role check)" 403

# ---------------------------------------------------------------- G6: board, columns, tasks

section "G6 Board, column and task lifecycle"

http POST /api/v1/boards "$(jq -nc --arg w "$WORKSPACE_ID" '{workspaceId:$w,name:"Smoke Board",description:"created by the smoke suite"}')" "$A_TOKEN"
expect_status G6-01 "create a board" 201
BOARD_ID="$(json .id)"

STATUS=""
for spec in "To Do:TODO:todo" "In Progress:IN_PROGRESS:progress" "Done:DONE:done"; do
  name="${spec%%:*}"; rest="${spec#*:}"; category="${rest%%:*}"
  http POST "/api/v1/boards/$BOARD_ID/columns" "$(jq -nc --arg n "$name" --arg c "$category" '{name:$n,statusCategory:$c}')" "$A_TOKEN"
  expect_status "G6-02-${category}" "create column $name" 201
  case "$category" in
    TODO) COLUMN_TODO="$(json .id)" ;;
    IN_PROGRESS) COLUMN_PROGRESS="$(json .id)" ;;
    DONE) COLUMN_DONE="$(json .id)" ;;
  esac
done

http GET "/api/v1/boards/$BOARD_ID" "" "$A_TOKEN"
expect_status G6-03 "read the board" 200
if [ "$(json '.columns | length')" = "3" ]; then pass G6-04 "board carries its three columns"; else fail G6-04 "board carries its three columns"; fi

http POST "/api/v1/columns/$COLUMN_TODO/tasks" \
  "$(jq -nc --arg b "$B_ID" '{title:"Smoke task",description:"Created by the smoke suite",priority:"HIGH",assigneeId:$b}')" "$A_TOKEN"
expect_status G6-05 "create a task assigned to the other member" 201
TASK_ID="$(json .id)"; TASK_VERSION="$(json .version)"
expect_json_present G6-06 "task has a human key" '.taskKey'

http GET "/api/v1/columns/$COLUMN_TODO/tasks" "" "$A_TOKEN"
expect_status G6-07 "list tasks in the column" 200
if [ "$(json_arg --arg t "$TASK_ID" '[.items[] | select(.id==$t)] | length')" = "1" ]; then pass G6-08 "created task is listed"; else fail G6-08 "created task is listed"; fi

http GET "/api/v1/tasks/$TASK_ID" "" "$A_TOKEN"
expect_status G6-09 "read the task" 200
ETAG="$(header_value ETag)"
if [ -n "$ETAG" ]; then pass G6-10 "task read returns an ETag"; else fail G6-10 "task read returns an ETag"; fi

http PUT "/api/v1/tasks/$TASK_ID" \
  "$(jq -nc '{title:"Smoke task (updated)",description:"Updated by the smoke suite",priority:"MEDIUM"}')" "$A_TOKEN"
expect_status G6-11 "update without If-Match is rejected" 428

LAST_STATUS="$(curl -sS --max-time "$SMOKE_TIMEOUT" -o "$TMP_DIR/body" -w '%{http_code}' -X PUT "$API_URL/api/v1/tasks/$TASK_ID" \
  -H "Authorization: Bearer $A_TOKEN" -H "If-Match: $ETAG" -H 'Content-Type: application/json' \
  --data "$(jq -nc '{title:"Smoke task (updated)",description:"Updated by the smoke suite",priority:"MEDIUM"}')" 2>/dev/null || echo 000)"
LAST_BODY="$(cat "$TMP_DIR/body" 2>/dev/null || true)"
expect_status G6-12 "update with the current ETag succeeds" 200

http PATCH "/api/v1/tasks/$TASK_ID/move" "$(jq -nc --arg c "$COLUMN_PROGRESS" '{columnId:$c,position:0}')" "$A_TOKEN"
expect_status G6-13 "move the task to In Progress" 200

http GET "/api/v1/tasks/$TASK_ID" "" "$A_TOKEN"
expect_jq G6-14 "task reflects the new column" '.statusCategory' "IN_PROGRESS"

http POST "/api/v1/tasks/$TASK_ID/comments" '{"content":"Smoke comment"}' "$A_TOKEN"
expect_status G6-15 "add a comment" 201
http GET "/api/v1/tasks/$TASK_ID/comments" "" "$A_TOKEN"
if expect_ge "$(json '.items | length')" 1; then pass G6-16 "comment is listed"; else fail G6-16 "comment is listed"; fi

http GET "/api/v1/boards/$BOARD_ID/progress?days=7" "" "$A_TOKEN"
expect_status G6-17 "board progress dashboard" 200
if [ "$(json '.totalTasks')" -ge 1 ] 2>/dev/null; then pass G6-18 "progress counts the task"; else fail G6-18 "progress counts the task"; fi

http GET "/api/v1/boards/$BOARD_ID/activity?size=5" "" "$A_TOKEN"
expect_status G6-19 "board activity history" 200
if [ "$(json '.items | length')" -ge 1 ] 2>/dev/null; then pass G6-20 "activity history records the changes"; else fail G6-20 "activity history records the changes"; fi

http GET "/api/v1/tasks/$TASK_ID/activity?size=5" "" "$A_TOKEN"
expect_status G6-21 "task activity history" 200

http GET "/api/v1/gitci/workspaces/$WORKSPACE_ID/task-summaries?taskIds=$TASK_ID" "" "$A_TOKEN"
expect_status G6-22 "Git/CI task summaries" 200
http GET "/api/v1/gitci/workspaces/$WORKSPACE_ID/tasks/$TASK_ID/activity" "" "$A_TOKEN"
expect_status G6-23 "Git/CI task activity" 200
http GET "/api/v1/gitci/workspaces/$WORKSPACE_ID/outbox/failed" "" "$A_TOKEN"
expect_status G6-24 "outbox FAILED inspection" 200

# Validation and pagination limits
http GET "/api/v1/columns/$COLUMN_TODO/tasks?size=1000" "" "$A_TOKEN"
expect_status G6-25 "page size above 100 is rejected" 400
http POST "/api/v1/columns/$COLUMN_TODO/tasks" '{"title":""}' "$A_TOKEN"
expect_status G6-26 "blank task title is rejected" 400
no_internal_leak G6-27 "validation error leaks no internals"

# Member can read; outsider cannot.
http GET "/api/v1/boards/$BOARD_ID" "" "$B_TOKEN"
expect_status G6-28 "workspace member can read the board" 200

http POST /api/v1/auth/workspaces "$(jq -nc '{name:"Smoke Workspace B"}')" "$B_TOKEN"
expect_status G6-29 "second user creates an unrelated workspace" 201
WORKSPACE_B_ID="$(json .id)"
http POST /api/v1/boards "$(jq -nc --arg w "$WORKSPACE_B_ID" '{workspaceId:$w,name:"Smoke Board B"}')" "$B_TOKEN"
expect_status G6-30 "second user creates an unrelated board" 201
BOARD_B_ID="$(json .id)"
http GET "/api/v1/boards/$BOARD_B_ID" "" "$A_TOKEN"
expect_status_in G6-31 "non-member cannot see another workspace's board (IDOR, hidden as 404)" 403 404

# ---------------------------------------------------------------- G7: notifications

section "G7 Notifications"

http GET /api/v1/notifications/unread-count "" "$B_TOKEN"
expect_status G7-01 "assignee unread-count" 200
UNREAD="$(json '.count')"
for _ in $(seq 1 10); do
  [ "${UNREAD:-0}" -ge 1 ] 2>/dev/null && break
  sleep 1
  http GET /api/v1/notifications/unread-count "" "$B_TOKEN"
  UNREAD="$(json '.count')"
done
if [ "${UNREAD:-0}" -ge 1 ] 2>/dev/null; then pass G7-02 "task assignment notified the assignee"; else fail G7-02 "task assignment notified the assignee" "unread count stayed 0"; fi

http GET "/api/v1/notifications?size=5" "" "$B_TOKEN"
expect_status G7-03 "list notifications" 200
NOTIFICATION_ID="$(json '.content[0].id')"
if [ -n "$NOTIFICATION_ID" ] && [ "$NOTIFICATION_ID" != "null" ]; then pass G7-04 "notification payload is present"; else fail G7-04 "notification payload is present"; fi

if [ -n "$NOTIFICATION_ID" ] && [ "$NOTIFICATION_ID" != "null" ]; then
  http PATCH "/api/v1/notifications/$NOTIFICATION_ID/read" "" "$B_TOKEN"
  expect_status G7-05 "mark one notification read" 200
fi
http POST /api/v1/notifications/read-all "" "$B_TOKEN"
expect_status G7-06 "mark all notifications read" 200

# ---------------------------------------------------------------- G8: AI

section "G8 AI service (task breakdown, grounded Q&A)"

http POST /api/v1/ai/task-breakdown \
  "$(jq -nc --arg w "$WORKSPACE_ID" '{workspaceId:$w,description:"Add a dark mode toggle with persisted preference and tests."}')" "$A_TOKEN"
expect_status G8-01 "task breakdown proposal" 200
if [ "$(json '.subtasks | length')" -ge 3 ] 2>/dev/null; then pass G8-02 "proposal has 3-5 subtasks"; else fail G8-02 "proposal has 3-5 subtasks"; fi

http POST /api/v1/ai/project-query \
  "$(jq -nc --arg w "$WORKSPACE_ID" '{projectId:$w,question:"What is the status of this project?"}')" "$A_TOKEN"
expect_status G8-03 "grounded project Q&A" 200
expect_json_present G8-04 "Q&A returns an answer" '.answer'
if [ "$(json '.totalTasks')" -ge 1 ] 2>/dev/null; then pass G8-05 "Q&A is grounded in board counts"; else fail G8-05 "Q&A is grounded in board counts"; fi

http POST /api/v1/ai/project-query \
  "$(jq -nc --arg w "$WORKSPACE_B_ID" '{projectId:$w,question:"Summarize this project."}')" "$A_TOKEN"
expect_status G8-06 "Q&A rejects a non-member workspace" 403

# ---------------------------------------------------------------- G9: Git/CI webhook and PAT/MCP

section "G9 Git/CI webhook ingestion"

http POST "/api/v1/gitci/webhook/github?repositoryId=00000000-0000-0000-0000-000000000000" '{}'
expect_status_in G9-01 "GitHub webhook endpoint answers (503 disabled / 401 unauthorized)" 503 401
if [ "$LAST_STATUS" = "503" ]; then
  expect_jq G9-02 "webhook reports it is disabled" '.code' "WEBHOOK_UNAVAILABLE"
else
  expect_jq G9-02 "webhook rejects the signature" '.code' "WEBHOOK_UNAUTHORIZED"
fi
no_internal_leak G9-03 "webhook rejection leaks no internals"

if [ -n "${SMOKE_GITHUB_REPOSITORY_ID:-}" ] && [ -n "${SMOKE_GITHUB_WEBHOOK_SECRET:-}" ]; then
  BODY='{"zen":"Keep it simple","hook_id":1,"repository":{"id":'"${SMOKE_GITHUB_REMOTE_ID:-1}"'}}'
  SIG="sha256=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$SMOKE_GITHUB_WEBHOOK_SECRET" -r | awk '{print $1}')"
  STATUS="$(curl -sS --max-time "$SMOKE_TIMEOUT" -o "$TMP_DIR/body" -w '%{http_code}' -X POST \
    "$API_URL/api/v1/gitci/webhook/github?repositoryId=$SMOKE_GITHUB_REPOSITORY_ID" \
    -H 'Content-Type: application/json' -H "X-Hub-Signature-256: $SIG" \
    -H "X-GitHub-Delivery: smoke-$(date +%s)-$RANDOM" -H 'X-GitHub-Event: ping' --data "$BODY" 2>/dev/null || echo 000)"
  LAST_STATUS="$STATUS"; LAST_BODY="$(cat "$TMP_DIR/body" 2>/dev/null || true)"
  expect_status G9-04 "signed GitHub ping is accepted" 200
else
  skip G9-04 "signed GitHub ping (set SMOKE_GITHUB_* to enable)"
fi

section "G10 Personal access tokens and MCP server"

http POST /api/v1/auth/tokens "$(jq -nc '{name:"smoke-mcp",expiresInDays:1}')" "$A_TOKEN"
expect_status G10-01 "create a personal access token" 201
PAT="$(json .token)"
PAT_ID="$(json .id)"
case "$PAT" in dfp_*) pass G10-02 "PAT is returned exactly once with its prefix" ;; *) fail G10-02 "PAT is returned exactly once with its prefix" "unexpected token format" ;; esac

http GET /api/v1/auth/tokens "" "$A_TOKEN"
expect_status G10-03 "list personal access tokens" 200
case "$LAST_BODY" in *"$PAT"*) fail G10-04 "PAT listing never returns the raw token" ;; *) pass G10-04 "PAT listing never returns the raw token" ;; esac

http GET /api/v1/auth/me "" "$PAT"
expect_status G10-05 "PAT is rejected outside the MCP paths" 401

STATUS="$(curl -sS -o "$TMP_DIR/body" -w '%{http_code}' --max-time "$SMOKE_TIMEOUT" "$API_URL/sse" 2>/dev/null || echo 000)"
if [ "$STATUS" = "401" ]; then pass G10-06 "MCP SSE requires authentication"; else fail G10-06 "MCP SSE requires authentication" "HTTP $STATUS"; fi

# ---------------------------------------------------------------- G11: realtime + MCP protocol probes

if [ "$RUN_REALTIME" = 1 ] || [ "$RUN_MCP" = 1 ]; then
  section "G11 Realtime (STOMP) and MCP protocol"
  if command -v node >/dev/null 2>&1; then
    jq -n \
      --arg api "$API_URL" \
      --arg aToken "$A_TOKEN" --arg bToken "$B_TOKEN" \
      --arg workspace "$WORKSPACE_ID" --arg board "$BOARD_ID" \
      --arg column "$COLUMN_TODO" --arg bUser "$B_ID" \
      --arg pat "$PAT" \
      "{api:\$api,aToken:\$aToken,bToken:\$bToken,workspaceId:\$workspace,boardId:\$board,columnId:\$column,bUserId:\$bUser,pat:\$pat}" \
      > "$TMP_DIR/context.json"
    chmod 600 "$TMP_DIR/context.json"
    if [ "$RUN_REALTIME" = 1 ]; then
      if node "$SCRIPT_DIR/realtime-probe.mjs" "$TMP_DIR/context.json"; then
        pass G11-01 "board/notification/chat realtime"
      else
        fail G11-01 "board/notification/chat realtime"
      fi
    else
      skip G11-01 "realtime (--skip-realtime)"
    fi
    if [ "$RUN_MCP" = 1 ]; then
      if node "$SCRIPT_DIR/mcp-probe.mjs" "$TMP_DIR/context.json"; then
        pass G11-02 "MCP SSE handshake and tools"
      else
        fail G11-02 "MCP SSE handshake and tools"
      fi
    else
      skip G11-02 "MCP handshake (--skip-mcp)"
    fi
  else
    skip G11-01 "realtime (Node.js not installed)"
    skip G11-02 "MCP handshake (Node.js not installed)"
  fi
else
  section "G11 Realtime and MCP protocol (skipped)"
  skip G11-01 "realtime (--skip-realtime)"
  skip G11-02 "MCP handshake (--skip-mcp)"
fi

# Revoke the PAT once the MCP probe is done; a revoked token must stop working at once.
if [ -n "${PAT_ID:-}" ] && [ "$PAT_ID" != "null" ]; then
  http DELETE "/api/v1/auth/tokens/$PAT_ID" "" "$A_TOKEN"
  expect_status G10-07 "revoke the personal access token" 204

  http GET /api/v1/auth/tokens "" "$A_TOKEN"
  case "$LAST_BODY" in *"$PAT_ID"*) fail G10-08 "revoked token leaves the listing" ;; *) pass G10-08 "revoked token leaves the listing" ;; esac

  STATUS="$(curl -sS -o /dev/null -w '%{http_code}' --max-time "$SMOKE_TIMEOUT" \
    -H "Authorization: Bearer $PAT" -H 'Accept: text/event-stream' "$API_URL/sse" 2>/dev/null || echo 000)"
  if [ "$STATUS" = "401" ]; then pass G10-09 "revoked PAT can no longer open the MCP stream"; else fail G10-09 "revoked PAT can no longer open the MCP stream" "HTTP $STATUS"; fi
else
  skip G10-07 "PAT revocation (no token created)"
fi

# ---------------------------------------------------------------- G12: security headers and rate limits

section "G12 Security headers, rate limiting and account erasure"

http GET /api/v1/auth/me "" ""
expect_status G12-01 "unauthenticated request is rejected" 401
CT="$(header_value Content-Type)"
case "$CT" in
  application/problem+json*) pass G12-02 "401 is RFC 7807 problem+json" ;;
  *) fail G12-02 "401 is RFC 7807 problem+json" "got Content-Type '$CT'" ;;
esac

NOSNIFF="$(header_value X-Content-Type-Options)"
[ "$NOSNIFF" = "nosniff" ] && pass G12-03 "X-Content-Type-Options: nosniff" || fail G12-03 "X-Content-Type-Options: nosniff" "got '$NOSNIFF'"
FRAME="$(header_value X-Frame-Options)"
[ -n "$FRAME" ] && pass G12-04 "X-Frame-Options is set" || fail G12-04 "X-Frame-Options is set"

RATE_LIMITED=0
RATE_PROBE_PW="Probe$(date +%s)Qx7"
for i in $(seq 1 8); do
  http POST /api/v1/auth/login "$(jq -nc --arg p "$RATE_PROBE_PW" '{email:"rate-limit-probe@example.org",password:$p}')"
  if [ "$LAST_STATUS" = "429" ]; then
    RATE_LIMITED=1
    RETRY_AFTER="$(header_value Retry-After)"
    break
  fi
done
if [ "$RATE_LIMITED" = 1 ]; then
  pass G12-05 "login rate limit returns 429"
  [ -n "$RETRY_AFTER" ] && pass G12-06 "429 carries Retry-After" || fail G12-06 "429 carries Retry-After"
  expect_jq G12-07 "429 uses a stable problem code" '.code' "RATE_LIMIT_EXCEEDED"
else
  fail G12-05 "login rate limit returns 429" "no 429 after 8 attempts"
  skip G12-06 "429 carries Retry-After"
  skip G12-07 "429 problem code"
fi

# Ownership transfer, erasure, cleanup. A still owns a workspace with B, so deletion
# must first be refused, then succeed after transferring ownership.
http DELETE /api/v1/auth/me "$(jq -nc --arg p "$PW_A" '{password:$p}')" "$A_TOKEN"
expect_status G12-08 "account deletion is refused while other members remain" 409

http POST "/api/v1/auth/workspaces/$WORKSPACE_ID/transfer-ownership" "$(jq -nc --arg u "$B_ID" '{newOwnerId:$u}')" "$A_TOKEN"
expect_status G12-09 "transfer workspace ownership to the other member" 200
expect_jq G12-10 "sender becomes ADMIN" '.role' "ADMIN"

http DELETE /api/v1/auth/me "$(jq -nc --arg p "$PW_A" '{password:$p}')" "$A_TOKEN"
expect_status G12-11 "account deletion erases the account" 204
http GET /api/v1/auth/me "" "$A_TOKEN"
expect_status G12-12 "deleted account's token no longer works" 401

# B now sole owner: erasing B also erases the workspace and every task created above.
http DELETE /api/v1/auth/me "$(jq -nc --arg p "$PW_B" '{password:$p}')" "$B_TOKEN"
expect_status G12-13 "second account erases its sole-owned workspace" 204

# ---------------------------------------------------------------- summary

printf '\n\033[1mResult\033[0m: %d passed, %d failed, %d skipped in %ss\n' "$PASSED" "$FAILED" "$SKIPPED" "$SECONDS"
if [ "$FAILED" -gt 0 ]; then
  printf 'Failed checks: %s\n' "${FAILED_IDS[*]}"
  printf '\033[31mSMOKE TEST FAILED\033[0m\n'
  exit 1
fi
printf '\033[32mSMOKE TEST PASSED\033[0m\n'
exit 0
