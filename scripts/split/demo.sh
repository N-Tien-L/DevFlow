#!/usr/bin/env bash
# Run the split stack with the web UI on this machine: https://devflow.localhost:8443
# Data and credentials survive restarts. Nothing listens outside loopback.
set -euo pipefail
cd "$(dirname "$0")/../.."
source scripts/split/auth_secrets.sh

usage() {
    cat >&2 <<'TEXT'
Usage: scripts/split/demo.sh COMMAND
  build    Compile the six services in the JDK 21 container
  init     Create missing credentials without starting anything
  up       Create missing credentials, build the images and start everything
  seed     Create the demo users, a workspace and a board. Repeating it changes nothing
  status   Show the containers and their memory use
  replay, ci-summaries   Operator commands, see "Backup, restore and replay" in README.md
  stop     Remove the containers and keep all data
  reset    Delete all demo data, after you type the project name
TEXT
    exit 2
}
[[ $# == 1 || "${1:-}" == replay || "${1:-}" == ci-summaries ]] || usage

state=${DEVFLOW_DEMO_STATE:-$HOME/.local/state/devflow-demo}
host=devflow.localhost
target=devflow-demo
# A second stack beside the demo needs its own project, state folder, ports and DEVFLOW_APPS_PREFIX.
export COMPOSE_PROJECT_NAME=${DEVFLOW_DEMO_PROJECT:-devflow-demo} SPLIT_SECRETS=$state/secrets
export DEVFLOW_EDGE_HOST=$host DEVFLOW_EDGE_PORT=${DEVFLOW_EDGE_PORT:-8443}
if [[ -n "${DEVFLOW_APPS_PREFIX:-}" ]]; then
    # The gateway trusts the web container only, and its address follows the prefix.
    export DEVFLOW_APPS_PREFIX DEVFLOW_SPLIT_TRUSTED_PROXIES="${DEVFLOW_APPS_PREFIX//./\\.}\\.10"
fi
# Opens the webhook receiver for deliveries signed on this machine. GitHub cannot reach this address.
export GITCI_PUBLIC_BASE_URL=${GITCI_PUBLIC_BASE_URL:-https://$host:$DEVFLOW_EDGE_PORT}
# Who may use MCP: user IDs separated by commas, or * for every active account. Empty means nobody.
export MCP_APPROVED_USERS=${MCP_APPROVED_USERS:-}
export DEVFLOW_STORAGE_HOST=storage.localhost DEVFLOW_STORAGE_PORT=${DEVFLOW_STORAGE_PORT:-9000}
# Lets Notification post to Slack, Discord and Teams. See "Chat webhooks" in README.md.
if [[ "${DEVFLOW_CHAT_WEBHOOKS:-false}" == true ]]; then
    export DEVFLOW_CHAT_WEBHOOKS_OFFLINE=false DEVFLOW_CHAT_WEBHOOK_KEY_FILE=/run/secrets/chat_webhook_key
fi
overlays=(-f compose.split.yml -f compose.split.web.yml)
# Real CI logs need a token file that you create first. See "CI logs from GitHub" in README.md.
[[ "${DEVFLOW_GITHUB_LOGS:-false}" != true ]] || overlays+=(-f compose.split.github-logs.yml)
# Reviewers and checks of pull requests need a GitHub App. See "Pull request details from GitHub" in README.md.
[[ "${DEVFLOW_GITHUB_APP:-false}" != true ]] || overlays+=(-f compose.split.github-app.yml)
# Shows how CI failures were solved, with CI logs from a folder on this machine. See "Solved CI failures" in README.md.
if [[ "${DEVFLOW_CI_MEMORY:-false}" == true ]]; then
    export DEVFLOW_GITCI_RESOLUTIONS_ENABLED=${DEVFLOW_GITCI_RESOLUTIONS_ENABLED:-true}
    export DEVFLOW_AI_OUTCOMES_ENABLED=${DEVFLOW_AI_OUTCOMES_ENABLED:-true}
    export DEVFLOW_AI_AUTO_ANALYSIS_ENABLED=${DEVFLOW_AI_AUTO_ANALYSIS_ENABLED:-true}
    overlays+=(-f compose.split.local-logs.yml)
fi
# Sends all email through a real server. See "Real email" in README.md.
[[ "${DEVFLOW_SMTP:-false}" != true ]] || overlays+=(-f compose.split.smtp.yml)
# Prometheus and Grafana are optional. recovery.py never needs them, so they stay out of the overlays it receives.
monitoring=(-f compose.split.metrics.yml)
metrics=()
[[ "${DEVFLOW_METRICS:-false}" != true ]] || metrics=("${monitoring[@]}")
stack() { docker compose "${overlays[@]}" "${metrics[@]}" "$@"; }
sql() { stack exec -T postgres psql -U postgres -d devflow_auth -XAt -v ON_ERROR_STOP=1 "$@"; }

create_credentials() {
    if [[ -e "$SPLIT_SECRETS" ]]; then
        # A state from before attachments has no storage keys yet.
        add_storage_secrets "$SPLIT_SECRETS"
        return 0
    fi
    # The database keeps the passwords of its first start, so new ones would lock every service out.
    if docker volume inspect "${COMPOSE_PROJECT_NAME}_pgdata" >/dev/null 2>&1; then
        echo "Demo data exists but $SPLIT_SECRETS is missing. Restore it or run: $0 reset" >&2
        exit 1
    fi
    mkdir -p "$state"
    chmod 0700 "$state"
    rm -rf "$state"/new.*  # From an interrupted run. Nothing ever used these.
    local new
    new=$(mktemp -d "$state/new.XXXXXX")
    new_stack_secrets "$new"
    new_edge_certificate "$new" "$host"
    # Cloudflare's published test secret. It accepts everybody, so it must never reach a public host.
    echo 1x0000000000000000000000000000000AA > "$new/auth_turnstile"
    mkdir "$new/logins"
    for user in owner member outsider; do
        openssl rand -hex 12 > "$new/logins/$user"
    done
    # Containers read these as other users. The parent directory keeps everybody else out.
    chmod 0444 "$new"/[a-z]*_* "$new"/{admin,broker,cache}
    chmod 0755 "$new"
    mv "$new" "$SPLIT_SECRETS"
}

# Docker would answer a missing file with an error that does not say where it comes from.
need_secret() {
    [[ -s "$SPLIT_SECRETS/$1" ]] || { echo "$SPLIT_SECRETS/$1 is missing or empty. See scripts/split/README.md" >&2; exit 1; }
}

up() {
    local module
    for module in gateway service-{auth,board,gitci,ai,notification}; do
        [[ -f "backend/$module/build/libs/boot.jar" ]] || { echo "Run first: $0 build" >&2; exit 1; }
    done
    create_credentials
    local review=(--web)
    if [[ ${#metrics[@]} != 0 ]]; then
        add_grafana_secret "$SPLIT_SECRETS"
        review+=(--metrics)
    fi
    add_ai_secret "$SPLIT_SECRETS"  # Also for demo data made before AI had a key file.
    add_chat_secret "$SPLIT_SECRETS"
    # GitCI reads the logs as another user.
    [[ "${DEVFLOW_CI_MEMORY:-false}" != true ]] || mkdir -p -m 0755 "$SPLIT_SECRETS/logs"
    if [[ ! -e "$SPLIT_SECRETS/replay_token" ]]; then
        openssl rand -hex 32 > "$SPLIT_SECRETS/replay_token"
        chmod 0444 "$SPLIT_SECRETS/replay_token"
    fi
    [[ "${DEVFLOW_SMTP:-false}" != true ]] || need_secret smtp_password
    if [[ "${DEVFLOW_GITHUB_APP:-false}" == true ]]; then
        need_secret gitci_github_app
        need_secret gitci_github_app_key
    fi
    # AI refuses to start with a usable key and the fixture. With a key, CI summaries come from the provider.
    local summaries='labelled test values'
    export SPLIT_AI_DETERMINISTIC_FIXTURE=true
    local key_words
    key_words=$(wc -w < "$SPLIT_SECRETS/ai_provider_key")
    if (( key_words > 1 )); then
        echo "Warning: ai_provider_key must hold one key and nothing else. AI ignores it." >&2
    elif (( key_words == 1 )) && [[ "${DEVFLOW_AI_PROVIDER:-gemini}" != deterministic ]]; then
        SPLIT_AI_DETERMINISTIC_FIXTURE=false
        summaries='the provider of your key'
        if [[ "${DEVFLOW_AI_OFFLINE:-true}" != false ]]; then
            echo "Warning: there is an AI key but no way out, so AI requests will answer 503." >&2
            summaries='nowhere, and a failed run keeps the text that no summary is available'
            echo "Set DEVFLOW_AI_OFFLINE=false to use the provider, or empty the key file for offline answers." >&2
        fi
    fi
    stack --profile provision config --format json | python3 scripts/split/verify_stack.py "${review[@]}"
    stack build --quiet
    stack up -d --wait postgres
    stack run -T --rm --no-deps provision 2>&1 | python3 scripts/split/scan_leaks.py --redact
    # Compose would leave them running, with their ports open, when an earlier start had asked for them.
    [[ ${#metrics[@]} != 0 ]] ||
        docker compose "${overlays[@]}" "${monitoring[@]}" rm --stop --force prometheus grafana
    stack up -d --wait --wait-timeout 240
    echo "Ready: https://$host:$DEVFLOW_EDGE_PORT"
    echo "The certificate is self-signed: $SPLIT_SECRETS/tls_fullchain"
    echo "Attachments are stored locally; the browser reaches them at http://$DEVFLOW_STORAGE_HOST:$DEVFLOW_STORAGE_PORT"
    if [[ "${DEVFLOW_SMTP:-false}" == true ]]; then
        echo "Emails are really sent, through $DEVFLOW_MAIL_HOST"
    else
        echo "Emails stay in a local inbox: http://127.0.0.1:${DEVFLOW_INBOX_PORT:-8026}"
    fi
    echo "The bot check uses published test values. CI summaries come from: $summaries."
    if [[ ${#metrics[@]} != 0 ]]; then
        echo "Grafana: http://127.0.0.1:${DEVFLOW_GRAFANA_PORT:-3001} (admin, password in $SPLIT_SECRETS/grafana_admin_password)"
        echo "Prometheus: http://127.0.0.1:${DEVFLOW_PROMETHEUS_PORT:-9090}"
    fi
}

seed() {
    # The passwords travel on standard input into the container's memory, never as arguments.
    tar -C "$SPLIT_SECRETS" -c logins | stack exec -T -e FIXTURE_TARGET_ALLOWLIST=$target \
        -e FIXTURE_OWNER_PASSWORD_FILE=/tmp/logins/owner -e FIXTURE_MEMBER_PASSWORD_FILE=/tmp/logins/member \
        -e FIXTURE_OUTSIDER_PASSWORD_FILE=/tmp/logins/outsider auth sh -ec "
            umask 077
            trap 'rm -rf /tmp/logins' EXIT
            tar -C /tmp -x
            java -jar /opt/devflow/boot.jar bootstrap --env LOCAL_ISOLATED --target $target \
                --version v1 --operator demo"
    local owner workspace
    IFS='|' read -r owner workspace < <(sql -c "
        SELECT u.id, w.id FROM public.users u JOIN public.workspaces w ON w.owner_id = u.id
        WHERE u.email LIKE 'owner+%@fixture.devflow.local' AND w.slug LIKE 'fixture-ws-a-%'")
    [[ -n "$owner" && -n "$workspace" ]]
    stack exec -T -e FIXTURE_TARGET_ALLOWLIST=$target board java -jar /opt/devflow/boot.jar fixture \
        --env LOCAL_ISOLATED --target $target --version v1 --operator demo \
        --workspace-id "$workspace" --assignee-id "$owner"
    echo "Sign in with these addresses. Each password is in $SPLIT_SECRETS/logins/<name>:"
    sql -c "SELECT split_part(email, '+', 1) || ': ' || email FROM public.users
        WHERE email LIKE '%@fixture.devflow.local' ORDER BY 1"
}

case $1 in
    build)
        docker compose -f docker-compose.test.yml run -T --rm backend-check \
            bash -ec './gradlew :splitBootJars --console=plain' ;;
    init) create_credentials ;;
    up) up ;;
    seed) seed ;;
    status)
        stack ps --format 'table {{.Service}}\t{{.Status}}\t{{.Ports}}'
        stack stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}' ;;
    replay|ci-summaries)
        COMPOSE_FILE=$(printf '%s\n' "${overlays[@]}" | grep -vx -- -f | paste -sd:) \
            exec python3 scripts/split/recovery.py "$@" ;;
    stop)
        metrics=("${monitoring[@]}")  # Also when it was started with the switch and stopped without it.
        stack --profile provision down --remove-orphans ;;
    reset)
        read -rp "Type $COMPOSE_PROJECT_NAME to delete its database, broker data and credentials: " answer
        [[ "$answer" == "$COMPOSE_PROJECT_NAME" ]] || { echo 'Nothing was deleted.' >&2; exit 1; }
        metrics=("${monitoring[@]}")
        stack --profile provision down -v --remove-orphans
        rm -rf "$SPLIT_SECRETS" "$state"/new.* ;;
    *) usage ;;
esac
