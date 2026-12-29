#!/usr/bin/env bash
# Disposable project, unique even when several checkouts share the Docker daemon.
set -euo pipefail
cd "$(dirname "$0")/../.."
source scripts/split/auth_secrets.sh
export SPLIT_SECRETS
SPLIT_SECRETS=$(mktemp -d)
export COMPOSE_PROJECT_NAME
COMPOSE_PROJECT_NAME="split-$(openssl rand -hex 6)"
stack() { docker compose -f compose.split.yml "$@"; }
cleanup() {
    if (( $? != 0 )); then
        stack logs --tail 100 auth board gitci ai notification gateway migrate-auth migrate-board migrate-gitci migrate-ai migrate-notification 2>&1 | python3 scripts/split/scan_leaks.py --redact | grep -E "Caused by:|Exception|ERROR|Failed" | cut -c1-220 || true
    fi
    stack down -v --remove-orphans
    for module in auth board gitci ai notification gateway; do
        docker image rm "$COMPOSE_PROJECT_NAME-$module:local" >/dev/null 2>&1 || true
    done
    rm -rf "$SPLIT_SECRETS"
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
new_auth_secrets "$SPLIT_SECRETS"
# The directory stays mode 0700. Read-only file binds must also work for the container UIDs.
chmod 0444 "$SPLIT_SECRETS"/*
stack --profile provision config --format json | python3 scripts/split/verify_stack.py
stack build
apps=(auth board gitci ai notification gateway)
start=$SECONDS
stack up -d --wait postgres
stack run -T --rm --no-deps provision
stack run -T --rm --no-deps provision
stack up -d --wait --wait-timeout 160
echo "Cold start $((SECONDS-start))s"
python3 scripts/split/probes.py
identities() {
    for app in auth gitci ai notification gateway; do
        docker inspect -f '{{.State.Pid}}' "$(stack ps -q "$app")"
    done
}
before=$(identities)
stack restart board
python3 scripts/split/probes.py
[[ $(identities) == "$before" ]]
stack restart "${apps[@]}"
python3 scripts/split/probes.py

# Recreate all containers without provisioning or replacing the database volume.
stack down
stack up -d --wait --wait-timeout 160
python3 scripts/split/probes.py
echo "Persistent restart passed without provision"

# A misconfigured process must fail before starting a listener.
reject_setting() {
    local setting=$1 expected=$2 log
    if log=$(timeout 35 docker compose -f compose.split.yml run -T --rm --no-deps -e "$setting" auth </dev/null 2>&1); then
        echo "Invalid runtime setting was accepted" >&2
        exit 1
    fi
    [[ "$log" == *"$expected"* && "$log" != *"Tomcat started"* ]]
}
reject_setting DB_NAME=devflow_board "Invalid database identity"
reject_setting DB_POOL_SIZE=5 "Invalid DB_POOL_SIZE"

# Faults are injected only in this script's disposable, randomly named cluster.
stack exec -T postgres psql -X -U postgres -d devflow_ai -v ON_ERROR_STOP=1 -c 'DROP EXTENSION pgcrypto'
status=$(stack exec -T ai curl --max-time 5 -sS -o /dev/null -w '%{http_code}' http://localhost:8081/actuator/health/readiness)
[[ $status == 503 ]]
stack exec -T postgres psql -X -U postgres -d devflow_board -v ON_ERROR_STOP=1 -c 'DROP EXTENSION pg_trgm CASCADE'
status=$(stack exec -T board curl --max-time 5 -sS -o /dev/null -w '%{http_code}' http://localhost:8081/actuator/health/readiness)
[[ $status == 503 ]]
stack exec -T postgres psql -X -U postgres -d devflow_board -v ON_ERROR_STOP=1 -c 'CREATE EXTENSION pg_trgm'
stack exec -T postgres psql -X -U postgres -d devflow_board -v ON_ERROR_STOP=1 \
    -c "UPDATE history.flyway_schema_history SET checksum=checksum+1 WHERE type='SQL'"
board=$(stack ps -q board)
stack restart board
exit_code=$(timeout 45 docker wait "$board")
[[ $exit_code == 1 ]]
stack logs board | grep -i 'checksum mismatch' > /dev/null
echo "Readiness refused missing pgcrypto/pg_trgm and startup refused a changed Board checksum"
