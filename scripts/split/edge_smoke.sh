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
[[ "$published" == "127.0.0.1:$DEVFLOW_INBOX_PORT->8025/tcp"$'\n'"127.0.0.1:$DEVFLOW_EDGE_PORT->443/tcp"$'\n'"127.0.0.1:$DEVFLOW_STORAGE_PORT->9000/tcp" ]]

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
storage_origin="http://$DEVFLOW_STORAGE_HOST:$DEVFLOW_STORAGE_PORT"
[[ "$headers" == *"connect-src 'self' $storage_origin;"* && "$headers" == *"avatars.githubusercontent.com $storage_origin;"* ]]
# An API path never falls back to the web page.
for path in /api/v1/unknown /api/v1/boards/health /api/unknown; do
    edge_expect '404 application/problem+json*' "$origin$path"
done
for path in /actuator/health /sse/x /mcp/other; do
    edge_expect '404 *' "$origin$path"
done
edge_expect '401 application/problem+json*' "$origin/sse"
edge_expect '401 application/problem+json*' -X POST -H 'Content-Type: application/json' -d '{}' "$origin/mcp/message?sessionId=x"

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

# An attachment goes up and comes down through the public addresses only. The newcomer is in no workspace.
files() { curl -sS --max-time 10 --resolve "$DEVFLOW_STORAGE_HOST:$DEVFLOW_STORAGE_PORT:127.0.0.1" "$@"; }
expect_code() {  # expected status, then a command that prints one
    local expected=$1 actual
    shift
    actual=$("$@" -o /dev/null -w '%{http_code}')
    [[ "$actual" == "$expected" ]] || { echo "FAIL attachment: got $actual, expected $expected" >&2; return 1; }
}
json_post() { edge_get -X POST -H 'Content-Type: application/json' -H "Origin: $origin" --data "$@"; }
upload_file=$(mktemp)
{ printf '\x89PNG\r\n\x1a\n'; head -c 200 /dev/urandom; } > "$upload_file"
attachments="$origin/api/v1/tasks/$task_id/attachments"
reservation="{\"filename\":\"smoke.png\",\"contentType\":\"image/png\",\"byteSize\":$(stat -c %s "$upload_file")}"
presigned=$(json_post "$reservation" --fail-with-body "$attachments/presign")
attachment_id=$(field attachmentId <<<"$presigned")
upload_url=$(field uploadUrl <<<"$presigned")
[[ "$upload_url" == "$storage_origin/devflow-attachments/"* ]]
preflight() {
    files -o /dev/null -D - -X OPTIONS -H "Origin: $1" -H 'Access-Control-Request-Method: PUT' \
        -H 'Access-Control-Request-Headers: content-type' "$upload_url"
}
allowed=$(preflight "$origin")
grep -qi "^access-control-allow-origin: $origin" <<<"$allowed"
refused=$(preflight https://evil.example)
[[ "${refused,,}" != *access-control-allow-origin:* ]]
expect_code 200 files -X PUT -H 'Content-Type: image/png' -H "Origin: $origin" --data-binary @"$upload_file" "$upload_url"
expect_code 201 json_post "{\"attachmentId\":\"$attachment_id\"}" "$attachments"
attachment="$origin/api/v1/attachments/$attachment_id"
download_url=$(edge_get --fail-with-body "$attachment/download" | field downloadUrl)
files "$download_url" | cmp - "$upload_file"
expect_code 403 files "${download_url%%\?*}"  # Signed or nothing.
# MinIO alone accepts these writes (CVE-2026-41145): a copied URL, or only its key ID, and headers that skip the check.
forged() { files -X PUT -H 'x-amz-content-sha256: STREAMING-UNSIGNED-PAYLOAD-TRAILER' -H 'Content-Encoding: aws-chunked' \
    -H 'x-amz-decoded-content-length: 6' --data-binary $'6\r\nforged\r\n0\r\n\r\n\r\n' "$@"; }
expect_code 403 forged "$download_url"
expect_code 403 forged "${download_url%%\?*}?$(grep -o 'X-Amz-Credential=[^&]*' <<<"$download_url")"
files "$download_url" | cmp - "$upload_file"
expect_code 404 files "$storage_origin/minio/health/live"
newcomer_call() { edge -H @- "$@" <<<"Authorization: Bearer $newcomer_access"; }
expect_code 404 newcomer_call "$attachments"
expect_code 404 newcomer_call "$attachment/download"
expect_code 404 newcomer_call -X DELETE -H "Origin: $origin" "$attachment"
expect_code 404 newcomer_call -X POST -H 'Content-Type: application/json' -H "Origin: $origin" \
    --data "$reservation" "$attachments/presign"
expect_code 204 edge_get -X DELETE -H "Origin: $origin" "$attachment"
for i in {1..20}; do
    [[ $(files -o /dev/null -w '%{http_code}' "$download_url") != 404 ]] || break
    sleep 1
done
expect_code 404 files "$download_url"
rm -f "$upload_file"

# Without storage, attachment routes refuse and the board keeps working.
stack stop minio >/dev/null
expect_code 503 json_post "$reservation" "$attachments/presign"
expect_code 200 edge_get "$origin/api/v1/boards/$board_id"
stack exec -T board curl -fsS --max-time 4 -o /dev/null http://localhost:8081/actuator/health/readiness
stack up -d --wait --no-deps minio >/dev/null
expect_code 200 edge_get "$attachments"
echo "Attachments through the public addresses, refused foreign user, storage outage: PASS"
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
# MCP takes that token and nothing else. The first event must pass Nginx and the gateway while the stream is open.
mcp_stream="$SPLIT_SECRETS/mcp-stream.log"
mcp_status() {  # token, path, more curl options
    edge -o /dev/null -w '%{http_code}' -H "@"<(echo "Authorization: Bearer $1") "${@:3}" "$origin$2"
}
mcp_message() {  # JSON-RPC body
    mcp_status "$access_token" "$mcp_path" -X POST -H 'Content-Type: application/json' -d "$1"
}
mcp_wait() {  # text, seconds
    local i
    for ((i = 0; i < $2 * 4; i++)); do
        ! grep -qF -- "$1" "$mcp_stream" || return 0
        sleep 0.25
    done
    echo "FAIL MCP stream: no $1 within $2 seconds" >&2
    return 1
}
mcp_expect() {  # label, expected status, actual
    [[ "$3" == "$2" ]] || { echo "FAIL MCP, $1: got $3, expected $2" >&2; return 1; }
}
mcp_expect 'stream with a session token' 401 "$(mcp_status "$edge_access" /sse)"
mcp_expect 'stream with a token in the address' 401 "$(edge -o /dev/null -w '%{http_code}' "$origin/sse?access_token=$access_token")"
edge -N --max-time 90 -H "@"<(echo "Authorization: Bearer $access_token") "$origin/sse" > "$mcp_stream" 2>/dev/null &
mcp_pid=$!
mcp_wait 'data:/mcp/message?sessionId=' 10
kill -0 "$mcp_pid"
mcp_path=$(sed -n 's/^data: *\(\/mcp\/message?sessionId=[^[:space:]]*\).*/\1/p' "$mcp_stream" | head -1)
mcp_expect 'message with a session token' 401 "$(mcp_status "$edge_access" "$mcp_path" -X POST -d '{}')"
mcp_expect 'initialize' 200 "$(mcp_message '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"edge-smoke","version":"1"}}}')"
mcp_wait '"id":1' 10
mcp_expect 'initialized' 200 "$(mcp_message '{"jsonrpc":"2.0","method":"notifications/initialized"}')"
mcp_call='{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"getMyTasks","arguments":{"workspaceId":"'$shared'"}}}'
mcp_expect 'tool call' 200 "$(mcp_message "$mcp_call")"
mcp_wait '"id":2' 15
grep -F '"id":2' "$mcp_stream" | grep -qF '"isError":false'
# Another token of the same person cannot use the session, and gets the answer of a session that does not exist.
other_token=$(edge_as "$edge_access" POST /auth/tokens -d '{"name":"smoke other","expiresInDays":1}' | token token)
mcp_expect 'stolen session' 404 "$(mcp_status "$other_token" "$mcp_path" -X POST -H 'Content-Type: application/json' -d "$mcp_call")"
mcp_expect 'unknown session' 404 "$(mcp_status "$other_token" "/mcp/message?sessionId=$user_id" -X POST -H 'Content-Type: application/json' -d "$mcp_call")"
access_token_id=$(edge_as "$edge_access" GET /auth/tokens | python3 -c '
import json, sys
print(next(entry["id"] for entry in json.load(sys.stdin) if entry["name"] == "smoke"))')
mcp_expect 'revocation' 204 "$(status_as "$edge_access" DELETE "/auth/tokens/$access_token_id")"
mcp_expect 'tool call after the revocation' 401 "$(mcp_message "$mcp_call")"
mcp_expect 'stream after the revocation' 401 "$(mcp_status "$access_token" /sse)"
for i in {1..48}; do  # The gateway asks Auth again every 5 s, so 12 s leaves room for a slow answer.
    kill -0 "$mcp_pid" 2>/dev/null || break
    sleep 0.25
done
! kill -0 "$mcp_pid" 2>/dev/null || { echo "FAIL the MCP stream outlives its token" >&2; exit 1; }
mcp_logs=$(stack logs --no-log-prefix web gateway auth ai 2>&1)
for secret in "$access_token" "$other_token" "${mcp_path#*=}"; do
    [[ "$mcp_logs" != *"$secret"* ]] || { echo "FAIL a log holds an MCP token or session" >&2; exit 1; }
done
rm -f "$mcp_stream"
echo "One MCP stream, one tool call and the end of both with the token: PASS"
# The stack has no provider key, so a board draft is the offline answer and says so.
draft=$(edge_as "$edge_access" POST /ai/board-drafts \
    -d "{\"workspaceId\":\"$shared\",\"description\":\"A small todo app\"}")
[[ "$draft" == *'offline mode'* && "$draft" == *'"boardName"'* ]] ||
    { echo "FAIL the board draft without a key is not the labelled offline answer" >&2; exit 1; }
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
# A comment that mentions the newcomer, who also watches the task, reaches their inbox once through the real broker.
newcomer_id=$(edge_as "$newcomer_access" GET /auth/me | token id)
talk_board=$(edge_as "$edge_access" POST /boards -d "{\"workspaceId\":\"$shared\",\"name\":\"Comments\"}" | token id)
talk_column=$(edge_as "$edge_access" POST "/boards/$talk_board/columns" -d '{"name":"To do","statusCategory":"TODO"}' | token id)
talk_task=$(edge_as "$edge_access" POST "/columns/$talk_column/tasks" -d '{"title":"Talk"}' | token id)
[[ "$(status_as "$newcomer_access" POST "/tasks/$talk_task/watchers")" == 201 ]]
# Mentions are mailed at once and other comments wait for the digest.
# A digest covers everything before midnight of its day. At 00:00 the next one always includes today, at 08:00 only after 08:00.
[[ "$(status_as "$newcomer_access" PUT /notifications/preferences -d '{"version":0,"zoneId":"UTC","digestTime":"00:00","emailLanguage":"en",
    "channels":{"ASSIGNMENT":{"inApp":true,"email":"OFF"},"COMMENT":{"inApp":true,"email":"DAILY"},
    "MENTION":{"inApp":true,"email":"IMMEDIATE"},"CI_FAILURE":{"inApp":true,"email":"OFF"},
    "DEADLINE_RISK":{"inApp":true,"email":"OFF"}}}')" == 200 ]]
[[ "$(status_as "$edge_access" POST "/tasks/$talk_task/comments" -d "{\"content\":\"@new look <b>here</b>\",
    \"mentions\":[{\"userId\":\"$newcomer_id\",\"start\":0,\"end\":4}]}")" == 201 ]]
# A task summary without a key reads the comment from Board, its author from Auth and the Git facts from GitCI.
summary=$(edge_as "$edge_access" POST "/ai/tasks/$talk_task/summary" -d '{}')
[[ "$summary" == *'offline mode'* && "$summary" == *'"includedCommentCount":1'* ]] ||
    { echo "FAIL the task summary without a key is not the labelled offline answer" >&2; exit 1; }
comment_alerts() {  # access token; prints type and content of each item about the task
    edge_as "$1" GET '/notifications?size=100' | python3 -c 'import json, sys
for item in json.load(sys.stdin)["content"]:
    if item["referenceId"] == sys.argv[1]: print(item["type"], item["content"])' "$talk_task"
}
for i in {1..20}; do
    alerts=$(comment_alerts "$newcomer_access")
    [[ -z "$alerts" ]] || break
    sleep 1
done
[[ "$alerts" == 'task.comment_mentioned You were mentioned in a comment on T-'*': @new look <b>here</b>' &&
    "$alerts" != *$'\n'* && -z "$(comment_alerts "$edge_access")" ]] ||
    { echo "FAIL comment alert: ${alerts:-none}" >&2; exit 1; }
# The same mention arrives once by email, with a link to the task and none of the comment's text.
alert_mail=
for i in {1..20}; do
    alert_mail=$(curl -s --max-time 5 --get --data-urlencode "query=to:$newcomer subject:mention" \
        "http://127.0.0.1:$DEVFLOW_INBOX_PORT/view/latest.txt") || true
    [[ "$alert_mail" != *"$origin/boards/$talk_board?task=$talk_task"* ]] || break
    sleep 1
done
[[ "$alert_mail" == *"Comment mention"*"$origin/boards/$talk_board?task=$talk_task"* && "$alert_mail" != *look* ]] ||
    { echo "FAIL no usable alert email arrived" >&2; exit 1; }
[[ "$(status_as "$edge_access" POST "/tasks/$talk_task/comments" -d '{"content":"For the digest"}')" == 201 ]]
digest_total() { edge_as "$1" GET /notifications/digest/preview | token total; }
for i in {1..8}; do  # The preview allows ten requests per minute.
    waiting=$(digest_total "$newcomer_access")
    [[ "$waiting" != 1 ]] || break
    sleep 2
done
[[ "$waiting" == 1 && "$(digest_total "$edge_access")" == 0 ]] ||
    { echo "FAIL digest preview: got $waiting, expected 1 for the watcher and 0 for the author" >&2; exit 1; }
alert_count=$(curl -s --max-time 5 --get --data-urlencode "query=to:$newcomer subject:mention" \
    "http://127.0.0.1:$DEVFLOW_INBOX_PORT/api/v1/search" | token messages_count)
[[ "$alert_count" == 1 ]] || { echo "FAIL $alert_count alert emails for one mention" >&2; exit 1; }
echo "Alert email and digest preview: PASS"
# A bulk move into "Done" starts a rule that assigns the newcomer, who hears about it once.
done_column=$(edge_as "$edge_access" POST "/boards/$talk_board/columns" -d '{"name":"Done","statusCategory":"DONE"}' | token id)
[[ "$(status_as "$edge_access" POST "/boards/$talk_board/automation-rules" -d "{\"name\":\"Review\",
    \"triggerType\":\"TASK_MOVED_TO_CATEGORY\",\"triggerConfig\":{\"statusCategory\":\"DONE\"},
    \"actionType\":\"ASSIGN_USER\",\"actionConfig\":{\"assigneeId\":\"$newcomer_id\"}}")" == 201 ]]
[[ "$(status_as "$edge_access" POST "/boards/$talk_board/bulk-actions" -d "{\"taskIds\":[\"$talk_task\"],
    \"action\":\"MOVE\",\"destinationColumnId\":\"$done_column\"}")" == 200 ]]
for i in {1..20}; do
    alerts=$(comment_alerts "$newcomer_access" | grep -c '^TASK_ASSIGNED ') || true
    [[ "$alerts" == 0 ]] || break
    sleep 1
done
executions=$(edge_as "$edge_access" GET "/boards/$talk_board/automation-rules/executions")
[[ "$alerts" == 1 && "$executions" == *'"SUCCEEDED"'* && "$executions" != *'"FAILED"'* ]] ||
    { echo "FAIL automation: $alerts alerts" >&2; exit 1; }
# A task that is due soon alerts its assignee once, although the scan runs every five seconds here.
due_soon=$(date -u -d '+3 hours' +%Y-%m-%dT%H:%M:%SZ)
due_task=$(edge_as "$edge_access" POST "/columns/$talk_column/tasks" \
    -d "{\"title\":\"Due soon\",\"assigneeIds\":[\"$newcomer_id\"],\"dueDate\":\"$due_soon\"}" | token id)
due_alerts() {
    edge_as "$newcomer_access" GET '/notifications?size=100' | python3 -c 'import json, sys
print(sum(item["referenceId"] == sys.argv[1] and item["type"] == "risk.deadline_flagged"
          for item in json.load(sys.stdin)["content"]))' "$due_task"
}
risk_scans() { stack logs --no-log-prefix ai 2>&1 | grep -c 'Deadline risk scan outcome=success' || true; }
for i in {1..15}; do
    alerts=$(due_alerts)
    [[ "$alerts" == 0 ]] || break
    sleep 1
done
scans_before=$(risk_scans)
for i in {1..15}; do
    scans=$(( $(risk_scans) - scans_before ))
    (( scans < 2 )) || break
    sleep 1
done
risk_events=$(stack exec -T postgres psql -U postgres -d devflow_ai -XAt -v ON_ERROR_STOP=1 -c "
    SELECT count(*) FROM split_transport_outbox WHERE event_type='risk.deadline_flagged' AND aggregate_id='$due_task'")
[[ "$alerts" == 1 && "$(due_alerts)" == 1 && "$risk_events" == 1 ]] && (( scans >= 2 )) ||
    { echo "FAIL deadline alert: $alerts alerts, $risk_events events, $scans further scans" >&2; exit 1; }
echo "Deadline at risk: one alert and no second one after two more scans: PASS"
# Chat webhooks: Notification has its key here but no way out, and two names that lead nowhere. See gate_a_smoke.sh.
chat_hooks=/workspaces/$shared/webhooks chat_token=$(openssl rand -hex 12)
chat_body() {  # label, platform, URL
    echo "{\"label\":\"$1\",\"platform\":\"$2\",\"url\":\"$3\",\"events\":[\"CI_FAILURE\"],\"enabled\":true}"
}
[[ "$(status_as "$newcomer_access" GET "$chat_hooks")" == 403 ]]
[[ "$(status_as "$newcomer_access" POST "$chat_hooks" \
    -d "$(chat_body Member SLACK "https://hooks.slack.com/services/T1/B1/$chat_token")")" == 403 ]]
for refused in 'SLACK https://10.0.0.1/services' 'SLACK https://intranet.example/services' \
    'DISCORD https://discord.com/api/webhooks/1' 'SLACK http://hooks.slack.com/services'; do
    chat_answer=$(edge_as "$edge_access" POST "$chat_hooks" -d "$(chat_body Refused "${refused% *}" "${refused#* }/$chat_token")")
    [[ "$(token code <<<"$chat_answer")" == WEBHOOK_TARGET_BLOCKED && "$chat_answer" != *"$chat_token"* ]] ||
        { echo "FAIL chat webhook to ${refused#* } was not refused" >&2; exit 1; }
done
chat_answer=$(edge_as "$edge_access" POST "$chat_hooks" \
    -d "$(chat_body Smoke SLACK "https://hooks.slack.com/services/T1/B1/$chat_token")")
chat_id=$(token id <<<"$chat_answer")
chat_list=$(edge_as "$edge_access" GET "$chat_hooks")
[[ "$chat_list" == *"$chat_id"* && "$chat_answer$chat_list" != *"$chat_token"* ]]
chat_test=$(edge_as "$edge_access" POST "$chat_hooks/$chat_id/test")
[[ "$chat_test" == *'"success":false'* && "$chat_test" == *'"outcome":"WEBHOOK_NETWORK"'* ]] ||
    { echo "FAIL chat test message without a way out: $chat_test" >&2; exit 1; }
[[ "$(status_as "$newcomer_access" DELETE "$chat_hooks/$chat_id")" == 403 ]]
chat_stored=$(stack exec -T postgres psql -U postgres -d devflow_notification -XAt -v ON_ERROR_STOP=1 -c "
    SELECT url_ciphertext, masked_url FROM chat_webhook_destinations WHERE workspace_id='$shared'")
[[ "$chat_stored" == v1:1:* && "$chat_stored" != *$'\n'* && "$chat_stored" != *"$chat_token"* ]]
[[ "$(status_as "$edge_access" DELETE "$chat_hooks/$chat_id")" == 204 ]]
[[ "$(edge_as "$edge_access" GET "$chat_hooks")" == '[]' ]]
chat_logs=$(stack logs --no-log-prefix notification gateway web auth 2>&1)
[[ "$chat_logs" != *"$chat_token"* ]]
echo "Chat webhook: roles, refused addresses, masked URL and no way out: PASS"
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

# Two signed-in people on one board, through the edge: a card hint, one inbox item, an offline chat answer, and a socket
# that ends with its session.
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
json.dump({"api": api, "connectTo": "127.0.0.1", "chatOffline": True, "workspaceId": workspace, "boardId": board,
           "columnId": column, "bUserId": assignee, "aToken": creator_token, "bToken": assignee_token,
           "bRefreshToken": refresh_token}, sys.stdout)' \
        "$origin" "$workspace_id" "$board_id" "$(new_column 'Smoke realtime' TODO)" "$user_id" > "$probe_context"
)
# Node.js 20 has the WebSocket client only behind this flag.
node_flags=()
[[ "$(node -p 'typeof WebSocket')" == function ]] || node_flags=(--experimental-websocket)
NODE_EXTRA_CA_CERTS="$SPLIT_SECRETS/tls_fullchain" node "${node_flags[@]}" scripts/smoke/realtime-probe.mjs "$probe_context"
rm -f "$probe_context"
echo "Card hint, inbox item, offline chat and the end of a session over the WebSocket: PASS"

# The newcomer loses a role and then the workspace. Every service must notice on the next request, with the same token.
member_path="/auth/workspaces/$shared/members/$(edge_as "$newcomer_access" GET /auth/me | token id)"
shared_board=$(edge_as "$edge_access" POST /boards -d "{\"workspaceId\":\"$shared\",\"name\":\"Edge members\"}" | token id)
add_field() {
    status_as "$newcomer_access" POST "/boards/$shared_board/custom-fields" -d "{\"name\":\"$1\",\"fieldType\":\"TEXT\"}"
}
expect_status() {  # label, expected pattern, actual
    [[ "$3" == $2 ]] || { echo "FAIL member change, $1: got $3, expected $2" >&2; return 1; }
}
expect_status 'promotion' 204 "$(status_as "$edge_access" PATCH "$member_path/role" -d '{"role":"ADMIN"}')"
expect_status 'admin action' 201 "$(add_field 'As admin')"
expect_status 'demotion' 204 "$(status_as "$edge_access" PATCH "$member_path/role" -d '{"role":"MEMBER"}')"
expect_status 'admin action of a member' 403 "$(add_field 'As member')"
expect_status 'removal by a member' 403 "$(status_as "$newcomer_access" DELETE "$member_path")"

member_reads=("GET /workspaces/$shared/boards" "GET /gitci/workspaces/$shared/task-summaries?taskIds=$user_id"
    "POST /notifications/mute")
member_read() {
    local method=${1%% *} path=${1#* } body=()
    [[ "$method" == GET ]] || body=(-d "{\"workspaceId\":\"$shared\",\"scope\":\"BOARD\",\"targetId\":\"$shared_board\",\"muted\":true}")
    status_as "$newcomer_access" "$method" "$path" "${body[@]}"
}
for call in "${member_reads[@]}"; do expect_status "$call as a member" '20[04]' "$(member_read "$call")"; done

socket_log="$SPLIT_SECRETS/member-socket.log"
# The token goes through the environment, so it appears in no process list.
MEMBER_TOKEN="$newcomer_access" NODE_EXTRA_CA_CERTS="$SPLIT_SECRETS/tls_fullchain" \
    node "${node_flags[@]}" - "$origin" "$shared_board" > "$socket_log" 2>&1 <<'JS' &
const dns = require('node:dns');
const [origin, board] = process.argv.slice(2);
const lookup = dns.lookup;
dns.lookup = (host, options, done) => lookup(host === new URL(origin).hostname ? '127.0.0.1' : host, options, done);
const frame = (command, headers) => `${command}\n${headers.join('\n')}\n\n\0`;
const socket = new WebSocket(`${origin.replace(/^http/, 'ws')}/ws`);
socket.onopen = () => socket.send(frame('CONNECT', ['accept-version:1.2', 'host:localhost', 'heart-beat:10000,10000',
  `Authorization:Bearer ${process.env.MEMBER_TOKEN}`]));
socket.onmessage = ({ data }) => {
  const command = String(data).trimStart().split('\n')[0];
  if (command === 'CONNECTED') {
    socket.send(frame('SUBSCRIBE', ['id:board', `destination:/topic/boards/${board}`, 'receipt:joined']));
    setInterval(() => socket.send('\n'), 5000);
  } else if (command && command !== '\0') console.log(command);
};
socket.onclose = ({ code }) => { console.log(`CLOSED ${code}`); process.exit(0); };
setTimeout(() => { console.log('OPEN'); process.exit(1); }, 40000);
JS
socket_pid=$!
wait_for_line() {  # pattern, seconds
    local i
    for ((i = 0; i < $2 * 4; i++)); do
        ! grep -q "$1" "$socket_log" || return 0
        sleep 0.25
    done
    echo "FAIL member socket: no $1 within $2 seconds, got $(tr '\n' ' ' < "$socket_log")" >&2
    return 1
}
wait_for_line '^RECEIPT' 10
expect_status 'removal' 204 "$(status_as "$edge_access" DELETE "$member_path")"
for call in "${member_reads[@]}"; do expect_status "$call after the removal" '40[34]' "$(member_read "$call")"; done
expect_status 'own account after the removal' 200 "$(status_as "$newcomer_access" GET /auth/me)"
wait_for_line '^CLOSED 1008$' 12
wait "$socket_pid"
rm -f "$socket_log"
expect_status 'the last owner leaving' 409 \
    "$(status_as "$edge_access" DELETE "/auth/workspaces/$shared/members/$creator_id")"
echo "A lowered role and a removed member lose access in three services and on the open socket: PASS"
