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
    tr ',' '\n' | grep -e '->' | tr -d ' ')
[[ "$published" == "127.0.0.1:$DEVFLOW_EDGE_PORT->443/tcp" ]]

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
