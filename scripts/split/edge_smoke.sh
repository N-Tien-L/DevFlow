# Sourced by gate_a_smoke.sh with its running stack. Checks the public side: TLS, the web app and the proxy rules.
web_image="$COMPOSE_PROJECT_NAME-web:local"
edge() {  # From this machine through the published port, with the certificate verified.
    curl -sS --max-time 10 --cacert "$SPLIT_SECRETS/tls_fullchain" \
        --resolve "$DEVFLOW_EDGE_HOST:$DEVFLOW_EDGE_PORT:127.0.0.1" "$@"
}
edge_expect() {
    local expected=$1 actual
    shift
    actual=$(edge -o /dev/null -w '%{http_code} %{content_type}' "$@")
    # The expected value is a pattern.
    [[ "$actual" == $expected ]] || { echo "FAIL edge ${*: -1}: got $actual, expected $expected" >&2; return 1; }
}

published=$(docker ps --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" --format '{{.Ports}}' |
    tr ',' '\n' | grep -e '->' | tr -d ' ' | sort)
[[ "$published" == "127.0.0.1:$DEVFLOW_INBOX_PORT->8025/tcp"$'\n'"127.0.0.1:$DEVFLOW_EDGE_PORT->443/tcp" ]]

for path in / /boards/abc /workspaces/abc/settings; do
    edge_expect '200 text/html*' "$origin$path"
    page=$(edge "$origin$path")
    [[ "$page" == *'<div id="root"'* ]]
done
[[ "$page" =~ /assets/[^\"]+\.js ]]
script=${BASH_REMATCH[0]}
edge_expect '200 application/javascript*' "$origin$script"
headers=$(edge -o /dev/null -D - "$origin/")
grep -qi '^content-security-policy: default-src' <<<"$headers"
# An API path never falls back to the web page.
for path in /api/v1/unknown /api/v1/audit-logs /api/unknown; do
    edge_expect '404 application/problem+json*' "$origin$path"
done
for path in /actuator/health /sse /mcp/message; do
    edge_expect '404 *' "$origin$path"
done

edge_login() {
    edge -X POST -H 'Content-Type: application/json' -H "Origin: $origin" -d @- "$@" "$origin/api/v1/auth/login"
}
edge_access=$(edge_login <<<"{\"email\":\"$creator_email\",\"password\":\"$password\"}" | token accessToken)
edge_get() { edge -H @- "$@" <<<"Authorization: Bearer $edge_access"; }
edge_get "$origin/api/v1/auth/me" | python3 -c 'import json, sys; assert json.load(sys.stdin)["id"] == sys.argv[1]' "$creator_id"
# The edge drops identity headers, so the same request that the gateway refuses directly is an ordinary one here.
edge_get -H "X-DevFlow-Actor-Id: $user_id" "$origin/api/v1/auth/me" |
    python3 -c 'import json, sys; assert json.load(sys.stdin)["id"] == sys.argv[1]' "$creator_id"

# A stranger signs up, confirms the address, forgets the password and sets a new one, all with links from real emails.
newcomer=newcomer-$(openssl rand -hex 4)@fixture.devflow.local
public_post() {  # path, expected status; the body comes on standard input
    local actual
    actual=$(edge -X POST -H 'Content-Type: application/json' -H "Origin: $origin" -d @- \
        -o /dev/null -w '%{http_code}' "$origin/api/v1/auth/$1")
    [[ "$actual" == "$2" ]] || { echo "FAIL edge $1: got $actual, expected $2" >&2; return 1; }
}
mailed_token() {  # page of the web app that the link opens
    local i text
    for i in {1..20}; do
        text=$(curl -s --max-time 5 --get --data-urlencode "query=to:$newcomer" \
            "http://127.0.0.1:$DEVFLOW_INBOX_PORT/view/latest.txt") || true
        if [[ "$text" =~ $origin/$1\?token=([A-Za-z0-9_-]+) ]]; then
            echo "${BASH_REMATCH[1]}"
            return
        fi
        sleep 1
    done
    echo "FAIL no $1 email arrived" >&2
    return 1
}
first_password="Aa1$(openssl rand -hex 12)" second_password="Aa1$(openssl rand -hex 12)"
public_post register 201 <<<"{\"email\":\"$newcomer\",\"password\":\"$first_password\"}"
public_post login 403 <<<"{\"email\":\"$newcomer\",\"password\":\"$first_password\"}"
mail_token=$(mailed_token verify-email)
public_post verify-email 200 <<<"{\"token\":\"$mail_token\",\"newPassword\":\"$first_password\"}"
newcomer_access=$(edge_login <<<"{\"email\":\"$newcomer\",\"password\":\"$first_password\"}" | token accessToken)
newcomer_me() {
    edge -o /dev/null -w '%{http_code}' -H @- "$origin/api/v1/auth/me" <<<"Authorization: Bearer $newcomer_access"
}
[[ "$(newcomer_me)" == 200 ]]
public_post forgot-password 202 <<<"{\"email\":\"$newcomer\"}"
mail_token=$(mailed_token reset-password)
public_post reset-password 200 <<<"{\"token\":\"$mail_token\",\"newPassword\":\"$second_password\"}"
[[ "$(newcomer_me)" == 401 ]]
public_post login 401 <<<"{\"email\":\"$newcomer\",\"password\":\"$first_password\"}"
# This is the fifth sign-in from this address, and the limit refuses a sixth within a minute.
newcomer_access=$(edge_login <<<"{\"email\":\"$newcomer\",\"password\":\"$second_password\"}" | token accessToken)

# The first user invites the newcomer into a new workspace. Board, GitCI and Notification let the member in at once.
edge_as() {  # access token, method, path below /api/v1; a body may come on standard input
    curl -sS --max-time 10 --cacert "$SPLIT_SECRETS/tls_fullchain" \
        --resolve "$DEVFLOW_EDGE_HOST:$DEVFLOW_EDGE_PORT:127.0.0.1" -X "$2" -H "Origin: $origin" \
        -H 'Content-Type: application/json' -H "@"<(echo "Authorization: Bearer $1") "${@:4}" "$origin/api/v1$3"
}
status_as() { edge_as "$@" -o /dev/null -w '%{http_code}'; }
shared=$(edge_as "$edge_access" POST /auth/workspaces -d '{"name":"Edge smoke"}' | token id)
[[ "$(status_as "$newcomer_access" GET "/workspaces/$shared/boards")" == 403 ]]
[[ "$(status_as "$edge_access" POST "/auth/workspaces/$shared/invitations" \
    -d "{\"email\":\"$newcomer\",\"role\":\"MEMBER\"}")" == 201 ]]
invitation=$(mailed_token invitations/accept)
preview=$(edge "$origin/api/v1/auth/invitations/preview?token=$invitation")
[[ "$preview" == *'"workspaceName":"Edge smoke"'* && "$preview" != *@* && "$preview" != *"$shared"* ]]
[[ "$(status_as "$edge_access" POST /auth/invitations/accept -d "{\"token\":\"$invitation\"}")" == 40[0-9] ]]
[[ "$(status_as "$newcomer_access" POST /auth/invitations/accept -d "{\"token\":\"$invitation\"}")" == 200 ]]
for path in "/workspaces/$shared/boards" "/gitci/workspaces/$shared/task-summaries?taskIds=$user_id" /notifications; do
    [[ "$(status_as "$newcomer_access" GET "$path")" == 200 ]] ||
        { echo "FAIL a new member cannot read $path" >&2; exit 1; }
done
# A personal access token is for MCP only, so no REST route and no service accepts it.
access_token=$(edge_as "$edge_access" POST /auth/tokens -d '{"name":"smoke","expiresInDays":1}' | token token)
[[ "$access_token" == dfp_* && "$(edge_as "$edge_access" GET /auth/tokens)" != *"$access_token"* ]]
for path in /auth/me /auth/tokens "/workspaces/$shared/boards" "/gitci/workspaces/$shared/task-summaries?taskIds=$user_id" \
    /notifications; do
    [[ "$(status_as "$access_token" GET "$path")" == 401 ]] || { echo "FAIL $path accepts an access token" >&2; exit 1; }
done
# GitHub delivers without a sign-in, so only the signature over the exact bytes opens this path.
hook_board=$(edge_as "$edge_access" POST /boards -d "{\"workspaceId\":\"$shared\",\"name\":\"Webhook smoke\"}" | token id)
hook_name=devflow/edge-smoke hooks=/gitci/workspaces/$shared/repositories
connected=$(edge_as "$edge_access" POST "$hooks" -d "{\"repository\":\"$hook_name\",\"boardId\":\"$hook_board\"}")
hook_secret=$(token webhookSecret <<<"$connected")
read -r hook_repo hook_url < <(python3 -c '
import json, sys
repository = json.load(sys.stdin)["repository"]
print(repository["id"], repository["callbackUrl"])' <<<"$connected")
[[ "$hook_url" == "$origin/api/v1/gitci/webhook/github?repositoryId=$hook_repo" ]]
hook_result() { edge_as "$edge_access" POST "$hooks/$hook_repo/test" | token result; }
[[ "$(hook_result)" == WAITING_FOR_PING ]]
deliver() {  # expected status, event, secret, signed body, sent body (default: the signed one)
    local signature actual
    signature=$(python3 -c 'import hmac, sys
print(hmac.digest(open(sys.argv[1], "rb").read(), open(sys.argv[2], "rb").read(), "sha256").hex())' \
        <(printf %s "$3") <(printf %s "$4"))
    actual=$(printf %s "${5:-$4}" | edge -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
        -H "X-GitHub-Event: $2" -H "X-GitHub-Delivery: $(openssl rand -hex 16)" \
        -H "X-Hub-Signature-256: sha256=$signature" --data-binary @- "$hook_url")
    [[ "$actual" == "$1" ]] || { echo "FAIL edge webhook $2: got $actual, expected $1" >&2; return 1; }
}
hook_body="{\"zen\":\"Smoke.\",\"hook_id\":1,\"repository\":{\"id\":41002,\"full_name\":\"$hook_name\"}}"
deliver 401 ping "$hook_secret" "$hook_body" "${hook_body/41002/41003}"
deliver 401 ping "not-$hook_secret" "$hook_body"
deliver 200 ping "$hook_secret" "$hook_body"
[[ "$(hook_result)" == READY ]]
rotated=$(edge_as "$edge_access" POST "$hooks/$hook_repo/rotate-secret" | token webhookSecret)
[[ -n "$rotated" && "$rotated" != "$hook_secret" ]]
[[ "$(status_as "$newcomer_access" POST "$hooks/$hook_repo/rotate-secret")" == 403 ]]
hook_sha=$(openssl rand -hex 20)
# Longer than the 64 KiB that the private receiver on port 8082 reads.
hook_body=$(printf '{"repository":{"id":41002},"ref":"refs/heads/main","after":"%s","padding":"%0100000d","commits":[{"id":"%s","message":"Edge","timestamp":"%s"}]}' \
    "$hook_sha" 0 "$hook_sha" "$(date -u +%FT%TZ)")
deliver 204 push "$rotated" "$hook_body"
# The old secret stays valid for 24 hours. "Redeliver" sends the same body under a new ID.
deliver 204 push "$hook_secret" "$hook_body"
[[ "$(edge -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{}' "$hook_url")" == 401 ]]
head -c 1100000 /dev/zero > "$SPLIT_SECRETS/oversized"
[[ "$(edge -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
    --data-binary "@$SPLIT_SECRETS/oversized" "$hook_url")" == 413 ]]
rm "$SPLIT_SECRETS/oversized"
[[ "$(stack exec -T postgres psql -U postgres -d devflow_gitci -XAt -v ON_ERROR_STOP=1 -c "
    SELECT count(*), (SELECT count(*) FROM git_commits WHERE sha='$hook_sha')
    FROM github_webhook_receipts WHERE repository_id='$hook_repo'")" == '2|1' ]]
hook_logs=$(stack logs --no-log-prefix gitci gateway web 2>&1)
[[ "$hook_logs" == *'AUDIT gitci.repository.rotate'* && "$hook_logs" != *"$hook_secret"* && "$hook_logs" != *"$rotated"* ]]
echo "W5.1 signed GitHub delivery and secret rotation through the public edge: PASS"
# Opening a link must not leave its secret in the logs.
edge_expect '200 text/html*' "$origin/reset-password?token=$mail_token"
edge_expect '*' "$origin/api/v1/auth/invitations/preview?token=$mail_token"
web_log=$(stack logs --no-log-prefix web 2>&1)
[[ "$web_log" == *'GET /reset-password HTTP'* && "$web_log" != *"$mail_token"* && "$web_log" != *"$invitation"* &&
    "$web_log" != *'?token'* ]]

ws_status() {
    edge --http1.1 --max-time 2 -o /dev/null -w '%{http_code}' -H 'Connection: Upgrade' -H 'Upgrade: websocket' \
        -H 'Sec-WebSocket-Version: 13' -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' -H "$1" "$origin/ws" \
        2>/dev/null || [[ $? == 28 ]]
}
[[ "$(ws_status "Origin: $origin")" == 101 ]]
[[ "$(ws_status 'Origin: https://evil.example')" == 403 ]]
[[ "$(ws_status 'Origin: null')" == 403 ]]

# Each client address has its own login limit, and a forged X-Forwarded-For does not buy a new one.
web_address=$(docker inspect -f "{{(index .NetworkSettings.Networks \"${COMPOSE_PROJECT_NAME}_edge\").IPAddress}}" \
    "$(stack ps -q web)")
new_client() {  # Both run at once, because Docker reuses the address of a client that has left.
    docker run -d --rm --network "${COMPOSE_PROJECT_NAME}_edge" --entrypoint sleep "$web_image" 90
}
failed_logins() {
    local client=$1 count=$2 i
    for i in $(seq 1 "$count"); do
        docker exec "$client" curl -sk --max-time 10 -o /dev/null -w '%{http_code} ' -X POST \
            -H 'Content-Type: application/json' -H "X-Forwarded-For: 203.0.113.$i" \
            --resolve "$DEVFLOW_EDGE_HOST:443:$web_address" \
            -d "{\"email\":\"nobody$i@fixture.devflow.local\",\"password\":\"not-a-real-password\"}" \
            "https://$DEVFLOW_EDGE_HOST/api/v1/auth/login"
    done
}
first_client=$(new_client)
helpers+=("$first_client")
second_client=$(new_client)
helpers+=("$second_client")
first_codes=$(failed_logins "$first_client" 8)
second_codes=$(failed_logins "$second_client" 1)
docker rm -f "$first_client" "$second_client" >/dev/null
[[ "$first_codes" == "401 "*"429 " && "$second_codes" == "401 " ]] ||
    { echo "FAIL login limit per client address: $first_codes/ $second_codes" >&2; exit 1; }
echo "Web edge, TLS, headers, WebSocket origin and client addresses: PASS"

# Two signed-in people on one board, through the edge: a card hint, one inbox item, and a socket that ends with its session.
# This address has used its five sign-ins, so the creator keeps the token from above. The assignee signs in inside the
# gateway container, which is another address with its own limit.
assignee=$(auth_post /login "{\"email\":\"$user_email\",\"password\":\"$password\"}")
probe_context="$SPLIT_SECRETS/realtime-probe.json"
(
    umask 077
    REALTIME_TOKENS="$edge_access $(token accessToken <<<"$assignee") $(token refreshToken <<<"$assignee")" \
        python3 -c 'import json, os, sys
api, workspace, board, column, assignee = sys.argv[1:]
creator_token, assignee_token, refresh_token = os.environ["REALTIME_TOKENS"].split()
json.dump({"api": api, "connectTo": "127.0.0.1", "chat": False, "workspaceId": workspace, "boardId": board,
           "columnId": column, "bUserId": assignee, "aToken": creator_token, "bToken": assignee_token,
           "bRefreshToken": refresh_token}, sys.stdout)' \
        "$origin" "$workspace_id" "$board_id" "$(new_column 'Smoke realtime' TODO)" "$user_id" > "$probe_context"
)
# Node.js 20 has the WebSocket client only behind this flag.
node_flags=()
[[ "$(node -p 'typeof WebSocket')" == function ]] || node_flags=(--experimental-websocket)
NODE_EXTRA_CA_CERTS="$SPLIT_SECRETS/tls_fullchain" node "${node_flags[@]}" scripts/smoke/realtime-probe.mjs "$probe_context"
rm -f "$probe_context"
echo "Card hint, inbox item and the end of a session over the WebSocket: PASS"
