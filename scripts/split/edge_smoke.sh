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
for path in /api/v1/unknown /api/v1/auth/invitations/preview /api/unknown; do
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
public_post login 200 <<<"{\"email\":\"$newcomer\",\"password\":\"$second_password\"}"
# Opening a link must not leave its secret in the logs.
edge_expect '200 text/html*' "$origin/reset-password?token=$mail_token"
edge_expect '*' "$origin/api/v1/auth/invitations/preview?token=$mail_token"
web_log=$(stack logs --no-log-prefix web 2>&1)
[[ "$web_log" == *'GET /reset-password HTTP'* && "$web_log" != *"$mail_token"* && "$web_log" != *'?token'* ]]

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
