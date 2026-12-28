#!/usr/bin/env bash
# Run the split stack on one public host, or behind a Cloudflare Tunnel. Follow docs/DEPLOY_SPLIT.md.
set -euo pipefail
from=$PWD  # File arguments are relative to where the caller stands.
cd "$(dirname "$0")/../.."
source scripts/split/auth_secrets.sh

usage() {
    cat >&2 <<'TEXT'
Usage: scripts/split/hosted.sh COMMAND
  init                    Create the private directory with the settings file and the generated secrets
  certificate CHAIN KEY   Check and install a certificate for both host names, and restart web if it runs
  check                   Check settings, secrets, certificate and the Compose configuration. Starts nothing
  build SITE_KEY          Compile and build the images of the checked out commit. Needs no secret, so any computer will do
  save FILE               Write the images of this commit to FILE and print its checksum
  load FILE SHA256        Read them on the host
  up                      First deploy, or start again with the same commit. Also applies changed settings and secrets
  close                   Close the app to visitors and keep everything behind it running. "up" opens it again
  upgrade COMMIT          Back up, check out COMMIT, migrate and start it
  rollback COMMIT         Go back to an older commit and keep the data
  backup [NAME]           Encrypted set with the databases and the attachments. The stack stops meanwhile
  restore NAME            Into a project without containers and volumes, with the commit of the set checked out
  restore --resume [--accept-source-loss]
                          Go on after a restore that stopped before the services started
  replay SERVICE ...      Send a quarantined event again, see "Replaying a quarantined event" in scripts/split/README.md
  status                  Containers, memory, disk and the running commit
  watch MINUTES           Stop with an error when a stop condition of design section 8 holds
  probe                   Read-only checks through the public address. Needs SMOKE_ACCESS_TOKEN_FILE
  down                    Remove the containers and keep all data
The private directory is DEVFLOW_HOSTED_STATE, by default ~/.local/state/devflow-hosted.
TEXT
    exit 2
}

absolute() { if [[ "$1" == /* ]]; then echo "$1"; else echo "$from/$1"; fi; }
state=$(absolute "${DEVFLOW_HOSTED_STATE:-$HOME/.local/state/devflow-hosted}")
export DEVFLOW_HOSTED_STATE=$state
self=scripts/split/hosted.sh
settings=$state/hosted.env
export SPLIT_SECRETS=$state/secrets
built=(gateway auth board gitci ai notification web minio)
# Consumers of a new event come before its producer: Notification before AI, GitCI and AI before Board.
start_order=(auth notification gitci ai board gateway web)

say() { printf '%s %s\n' "$(date +%T)" "$*"; }
refuse() { echo "REFUSED: $*" >&2; exit 1; }
stack() { docker compose --progress quiet "$@"; }
sql() { stack exec -T postgres psql -U postgres -d "devflow_$1" -XAt -v ON_ERROR_STOP=1 -c "$2"; }

init() {
    [[ ! -e "$state/secrets" ]] || refuse "$state already has secrets. Losing them locks the services out"
    install -d -m 0700 "$state"
    local new
    new=$(mktemp -d "$state/new.XXXXXX")
    new_stack_secrets "$new"
    add_chat_secret "$new"
    add_grafana_secret "$new"
    openssl rand -hex 32 > "$new/replay_token"
    # The owner fills these. An empty file is refused where a value is needed.
    local name
    for name in auth_turnstile auth_github_client; do : > "$new/$name"; done
    : > "$new/smtp_password"
    add_ai_secret "$new"
    # Containers read these as other users. The parent directory keeps everybody else out.
    chmod 0444 "$new"/*
    chmod 0755 "$new"
    [[ -e "$settings" ]] || install -m 0600 deploy/split/hosted.env.example "$settings"
    [[ -e "$state/backup_key" ]] || (umask 077; openssl rand -hex 32 > "$state/backup_key")
    mkdir -p "$state/releases" "$state/backups"
    mv "$new" "$SPLIT_SECRETS"
    echo "Created $state. Next: fill $settings and the empty files in $SPLIT_SECRETS."
    echo "Copy $SPLIT_SECRETS and $state/backup_key to a safe place outside this host. A backup is useless without them."
}

# Everything that Compose reads is set here, so neither the calling shell nor an .env file decides.
load_settings() {
    local pair name exported=$state/.settings
    export COMPOSE_ENV_FILES=/dev/null
    (umask 077; python3 scripts/split/hosted_env.py "$settings" "$SPLIT_SECRETS" --emit > "$exported") ||
        { rm -f "$exported"; refuse "fix the settings above. Their meaning is in deploy/split/hosted.env.example"; }
    while IFS= read -r -d '' pair; do export "${pair?}"; done < "$exported"
    rm -f "$exported"
    for name in DEVFLOW_MAIL_DOMAIN_CHECK DEVFLOW_ALERT_MAIL_HOST DEVFLOW_STORAGE_HOST DEVFLOW_STORAGE_PORT SPLIT_POSTGRES \
        DEVFLOW_CHAT_WEBHOOK_KEY_FILE DEVFLOW_MAIL_STARTTLS AI_RISK_SCAN_CRON AI_STRUCTURED_OUTPUT_ENABLED \
        DEVFLOW_SPLIT_JWT_KEY_ID DEVFLOW_AUTH_MFA_ACTIVE_KEY AI_CHAT_MODEL AI_QA_MODEL AI_BREAKDOWN_MODEL \
        AI_CI_SUMMARY_MODEL DEVFLOW_AI_{SUGGESTEDFIX,AICHECKLIST,TASKSUMMARY,BOARDDRAFT}_MODEL; do unset "$name"; done
    export COMPOSE_PROJECT_NAME=${COMPOSE_PROJECT_NAME:-devflow-hosted}
    export DEVFLOW_APPS_PREFIX=${DEVFLOW_APPS_PREFIX:-10.213.85}
    export DEVFLOW_SPLIT_TRUSTED_PROXIES="${DEVFLOW_APPS_PREFIX//./\\.}\\.10"
    local port='' overlays=(compose.split.yml compose.split.web.yml compose.split.smtp.yml)
    export DEVFLOW_EDGE_BIND=0.0.0.0
    if [[ "$DEVFLOW_TUNNEL" == true ]]; then
        DEVFLOW_EDGE_BIND=127.0.0.1
        DEVFLOW_EDGE_PORT=${DEVFLOW_EDGE_PORT:-8443}
    else
        DEVFLOW_EDGE_PORT=${DEVFLOW_EDGE_PORT:-443}
        [[ "$DEVFLOW_EDGE_PORT" == 443 ]] || port=:$DEVFLOW_EDGE_PORT
        # Names that never leave this machine, for rehearsals.
        [[ "$DEVFLOW_EDGE_HOST" != *.localhost && "$DEVFLOW_EDGE_HOST" != *.test ]] || DEVFLOW_EDGE_BIND=127.0.0.1
    fi
    export DEVFLOW_PUBLIC_ORIGIN=https://$DEVFLOW_EDGE_HOST$port DEVFLOW_FILES_ORIGIN=https://$DEVFLOW_FILES_HOST$port
    export GITCI_PUBLIC_BASE_URL=$DEVFLOW_PUBLIC_ORIGIN
    # A key without a way out and a way out without a key are both useless.
    export DEVFLOW_AI_OFFLINE=true SPLIT_AI_DETERMINISTIC_FIXTURE=false
    [[ ! -s "$SPLIT_SECRETS/ai_provider_key" || "$DEVFLOW_AI_PROVIDER" == deterministic ]] || DEVFLOW_AI_OFFLINE=false
    export DEVFLOW_CHAT_WEBHOOKS_OFFLINE=true
    if [[ "$DEVFLOW_CHAT_WEBHOOKS" == true ]]; then
        export DEVFLOW_CHAT_WEBHOOKS_OFFLINE=false DEVFLOW_CHAT_WEBHOOK_KEY_FILE=/run/secrets/chat_webhook_key
    fi
    [[ "$DEVFLOW_GITHUB_LOGS" != true ]] || overlays+=(compose.split.github-logs.yml)
    [[ "$DEVFLOW_GITHUB_APP" != true ]] || overlays+=(compose.split.github-app.yml)
    overlays+=(compose.split.hosted.yml)
    [[ "$DEVFLOW_TUNNEL" != true ]] || overlays+=(compose.split.tunnel.yml)
    review=(--hosted)
    COMPOSE_FILE=$(IFS=:; echo "${overlays[*]}")
    recovery_files=$COMPOSE_FILE  # recovery.py knows nothing about the metrics.
    if [[ "${DEVFLOW_METRICS:-true}" == true ]]; then
        COMPOSE_FILE+=:compose.split.metrics.yml:compose.split.hosted-metrics.yml
        review+=(--metrics)
    fi
    export COMPOSE_FILE
    DEVFLOW_RELEASE=$(git rev-parse --short=12 HEAD)
    export DEVFLOW_RELEASE
}

# Between cloudflared and web, and for a .localhost rehearsal, nobody else sees the certificate.
local_certificate() {
    [[ ! -s "$SPLIT_SECRETS/tls_fullchain" ]] || return 0
    [[ "$DEVFLOW_TUNNEL" == true || "$DEVFLOW_EDGE_HOST" == *.localhost ]] || return 0
    openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -noenc -days 90 -subj "/CN=$DEVFLOW_EDGE_HOST" \
        -addext "subjectAltName=DNS:$DEVFLOW_EDGE_HOST,DNS:$DEVFLOW_FILES_HOST" -addext 'extendedKeyUsage=serverAuth' \
        -keyout "$SPLIT_SECRETS/tls_privkey" -out "$SPLIT_SECRETS/tls_fullchain" 2>/dev/null
    chmod 0444 "$SPLIT_SECRETS"/tls_*
}

check() {
    load_settings
    local_certificate
    stack --profile provision config --format json | python3 scripts/split/verify_stack.py "${review[@]}" ||
        refuse 'the configuration is not safe for this host, see the last line above'
}

certificate() {
    local name chain key
    chain=$(absolute "$1") key=$(absolute "$2")
    [[ -s "$chain" && -s "$key" ]] || refuse 'both files must exist'
    for name in tls_fullchain tls_privkey; do
        rm -f "$SPLIT_SECRETS/$name.old"
        [[ ! -e "$SPLIT_SECRETS/$name" ]] || mv "$SPLIT_SECRETS/$name" "$SPLIT_SECRETS/$name.old"
    done
    install -m 0444 "$chain" "$SPLIT_SECRETS/tls_fullchain"
    install -m 0444 "$key" "$SPLIT_SECRETS/tls_privkey"
    if ! (check); then
        for name in tls_fullchain tls_privkey; do
            rm -f "$SPLIT_SECRETS/$name"
            [[ ! -e "$SPLIT_SECRETS/$name.old" ]] || mv "$SPLIT_SECRETS/$name.old" "$SPLIT_SECRETS/$name"
        done
        refuse 'the certificate was not installed'
    fi
    rm -f "$SPLIT_SECRETS"/tls_*.old
    check
    if [[ -n "$(stack ps -q web)" ]]; then stack restart web; fi
    say 'Certificate installed'
}

clean_checkout() {
    ! checkout_cut_short || refuse "the last checkout was cut short. Next: $(finish_checkout)"
    [[ -z "$(git status --porcelain)" ]] || refuse 'the checkout has changes. A release is exactly one commit'
    rm -f "$state/checkout"
}

# state/checkout names the commit while git replaces the files, so that a kill in the middle can be repaired.
switch_to() {
    note checkout "$1"
    git checkout --quiet --detach "$1"
    rm -f "$state/checkout"
}

checkout_cut_short() {
    [[ -e "$state/checkout" ]] && [[ -e "$(git rev-parse --git-path index.lock)" || -n "$(git status --porcelain)" ]]
}

finish_checkout() { echo "rm -f $(git rev-parse --git-path index.lock); git checkout --force --detach $(noted checkout)"; }

record_images() {
    local name
    mkdir -p -m 0700 "$state"
    mkdir -p "$state/releases"
    for name in "${built[@]}"; do
        docker image inspect --format "$name {{.Id}}" "devflow-split-$name:$1"
    done > "$state/releases/$1.new"
    mv "$state/releases/$1.new" "$state/releases/$1"
}

build() {
    clean_checkout
    local name release
    release=$(git rev-parse --short=12 HEAD)
    # The JDK 21 container of the repository, as for the demo.
    [[ "${DEVFLOW_ARCHIVES_READY:-false}" == true ]] || docker compose -f docker-compose.test.yml run -T --rm backend-check \
        bash -ec './gradlew :splitBootJars --console=plain'
    python3 scripts/split/artifacts.py
    for name in gateway auth board gitci ai notification; do
        docker build --quiet -f backend/Dockerfile.split --build-arg "MODULE=$([[ $name == gateway ]] || echo service-)$name" \
            -t "devflow-split-$name:$release" backend > /dev/null
    done
    docker build --quiet -t "devflow-split-minio:$release" deploy/split/minio > /dev/null
    # Vite writes the public key into the bundle.
    docker build --quiet -f frontend/Dockerfile.split --build-arg "VITE_TURNSTILE_SITE_KEY=$1" -t "devflow-split-web:$release" frontend > /dev/null
    record_images "$release"
    say "Built release $release"
}

save() {
    local release file
    file=$(absolute "$1")
    release=$(git rev-parse --short=12 HEAD)
    [[ -s "$state/releases/$release" ]] || refuse 'build this commit first'
    docker save $(printf "devflow-split-%s:$release " "${built[@]}") | gzip > "$file"
    sha256sum "$file"
}

load() {
    local release file
    file=$(absolute "$1")
    [[ "$(sha256sum "$file" | cut -d ' ' -f 1)" == "$2" ]] || refuse 'the file differs from the one that was saved'
    release=$(gzip -dc "$file" | docker load | sed -n 's/^Loaded image: devflow-split-web://p')
    [[ "$release" =~ ^[0-9a-f]{12}$ ]] || refuse 'the file holds no release'
    record_images "$release"
    say "Loaded release $release"
}

# The tag alone could have been moved to another image.
check_images() {
    local name id
    [[ -s "$state/releases/$DEVFLOW_RELEASE" ]] || refuse "release $DEVFLOW_RELEASE is not on this machine. Build or load it"
    while read -r name id; do
        [[ "$(docker image inspect --format '{{.Id}}' "devflow-split-$name:$DEVFLOW_RELEASE" 2>/dev/null)" == "$id" ]] ||
            refuse "image $name of release $DEVFLOW_RELEASE is missing or was replaced"
    done < "$state/releases/$DEVFLOW_RELEASE"
    docker run --rm --network none --entrypoint grep "devflow-split-web:$DEVFLOW_RELEASE" -rqF -- "$DEVFLOW_TURNSTILE_SITE_KEY" \
        /usr/share/nginx/html/assets || refuse 'the web image was built with another Turnstile site key. Build it again'
}

# What a failed step leaves behind is always told in this form: what stopped, whether visitors can reach the app, one command.
stopped() { echo "STOPPED: $1. $(app_state). Next: $2" >&2; }

app_state() {
    local web
    if ! web=$(stack ps -q --status running web 2>/dev/null); then echo 'Docker does not say whether the app is open'
    elif [[ -n "$web" ]]; then echo 'The app is open'
    else echo 'The app is closed'; fi
}

# What a command has reached is noted in the private directory, so that a kill or a power cut at any step leaves a known way on:
#   current     the release that visitors reached last
#   upgrade     "OLD NEW SET" of the last upgrade
#   drained     "NEW OLD" while a rollback starts OLD, after all events of NEW were delivered
#   checkout    see switch_to
#   restoring   "PROJECT RELEASE SET" until a restore is complete; restoring-stage is what recovery.py has reached in it
noted() { cat "$state/$1" 2>/dev/null || true; }

note() {
    printf '%s\n' "$2" > "$state/$1.new"
    sync "$state/$1.new"
    mv "$state/$1.new" "$state/$1"  # Never half a note.
}

resources() {
    docker ps -aq --filter "label=com.docker.compose.project=$1" && docker volume ls -q --filter "name=^$1_"
}

# The first project name after this one that has no containers and no volumes.
free_project() {
    local base=$COMPOSE_PROJECT_NAME n found
    [[ ! "$base" =~ ^(.+)-[0-9]+$ ]] || base=${BASH_REMATCH[1]}
    for n in {2..99}; do
        found=$(resources "$base-$n") || return 1
        [[ -n "$found" ]] || { echo "$base-$n"; return; }
    done
    return 1
}

other_project() {
    local free
    free=$(free_project) || return 1
    echo "set COMPOSE_PROJECT_NAME=$free in $settings, then $self restore $1"
}

# How to get the data of this project in place, or nothing when they are. Without them "up" would open an empty app.
restore_step() {
    local project release name found data
    read -r project release name <<< "$(noted restoring)" || true
    found=$(resources "$COMPOSE_PROJECT_NAME") || return 1
    data=$(docker volume ls -q --filter "name=^${COMPOSE_PROJECT_NAME}_pgdata\$") || return 1
    if [[ "$project" != "$COMPOSE_PROJECT_NAME" ]]; then
        [[ -z "$data" && -n "$(noted current)$project" ]] || return 0  # The data are here, or this is a first deploy.
    fi
    if [[ -z "$name" ]]; then
        echo "$self restore <name of a set>, or correct COMPOSE_PROJECT_NAME in $settings if the data are in another project"
    elif [[ "$release" != "$(git rev-parse --short=12 HEAD)" ]]; then
        echo "git checkout --detach $release"
    elif [[ "$project" == "$COMPOSE_PROJECT_NAME" && "$(noted restoring-stage)" =~ ^(verified|reconciled|started)$ ]]; then
        echo "$self restore --resume"
    elif [[ -z "$found" ]]; then
        echo "$self restore $name"
    else
        other_project "$name"
    fi
}

next_step() {
    local now head old new step
    if checkout_cut_short; then finish_checkout; return; fi
    step=$(restore_step) || { echo "start Docker, then $self status"; return; }
    if [[ -n "$step" ]]; then echo "$step"; return; fi
    now=$(noted current) head=$(git rev-parse --short=12 HEAD)
    read -r old new _ <<< "$(noted upgrade)" || true
    if [[ -z "$now" || "$now" == "$head" ]]; then echo "$self up"
    elif [[ "$now $head" == "$old $new" ]]; then echo "$self rollback $now"
    elif [[ "$(noted drained)" == "$now $head" ]]; then echo "$self rollback $head"
    else echo "git checkout --detach $now"; fi
}

need_data() {
    local step
    step=$(restore_step) || refuse 'Docker does not answer'
    [[ -z "$step" ]] || refuse "project $COMPOSE_PROJECT_NAME does not hold the restored data. $(app_state). Next: $step"
}

# The backup to use when a release cannot be started any more.
fallback_set() {
    local old new name
    read -r old new name <<< "$(noted upgrade)" || true
    [[ "$old" != "$1" ]] || echo ". If it stops at the same place again, restore $name (section 8 of DEPLOY_SPLIT.md)"
}

# Starts one service after another. Compose runs the migration of a service before it.
start_release() {
    local service stale again
    stack up -d --wait postgres
    recovery reopen  # A backup that was killed leaves the services locked out.
    stack run -T --rm --no-deps provision 2>&1 | python3 scripts/split/scan_leaks.py --redact |
        { grep -v 'already exists, skipping' || true; }
    # Compose does not notice new content of a secret or a mounted file.
    stale=$(stack ps -q | python3 scripts/split/stale_mounts.py)
    for service in postgres redis rabbitmq minio "$@" prometheus grafana; do
        again=()
        if [[ " $stale " == *" $service "* ]]; then
            say "A file of $service changed, so it starts again"
            again=(--force-recreate)
        elif [[ " $* " != *" $service "* ]]; then
            continue
        fi
        # Nobody reaches the stack before web runs, so until here the release has served no request.
        [[ "$service" != web ]] || note current "$DEVFLOW_RELEASE"
        say "Starting $service"
        stack up -d --wait --wait-timeout 240 "${again[@]}" "$service"
    done
    stack up -d --wait --wait-timeout 240
    say "Release $DEVFLOW_RELEASE runs at $DEVFLOW_PUBLIC_ORIGIN"
}

recovery() { COMPOSE_FILE=$recovery_files python3 scripts/split/recovery.py "$@"; }

running_release() {
    local now
    now=$(noted current)
    [[ -n "$now" ]] || refuse "nothing was deployed yet. Next: $self up"
    [[ "$now" == "$DEVFLOW_RELEASE" ]] ||
        refuse "release $now is deployed but $DEVFLOW_RELEASE is checked out. $(app_state). Next: $(next_step)"
}

up() {
    clean_checkout
    check
    check_images
    need_data
    [[ -z "$(noted current)" ]] || running_release
    stack pull --quiet --ignore-buildable
    rm -f "$state/drained"
    trap '[[ $? == 0 ]] || stopped "Not every service started" "fix the cause above, then $(next_step)"' EXIT
    start_release "${start_order[@]}"
}

target_release() {
    target=$(git rev-parse --short=12 "$1^{commit}") || refuse 'unknown commit. Run git fetch first'
    [[ "$target" != "$DEVFLOW_RELEASE" ]] || refuse 'this commit is already deployed'
    git cat-file -e "$target:scripts/split/hosted.sh" 2>/dev/null || refuse 'that commit has no hosted profile'
    DEVFLOW_RELEASE=$target check_images
}

# The other release may know other settings. Better to hear that while the app is still open.
preview_check() {
    local preview result=0
    rm -rf "$state"/preview.*  # Of a run that was killed.
    git worktree prune
    preview=$(mktemp -d "$state/preview.XXXXXX")
    git worktree add --quiet --detach "$preview/checkout" "$1"
    bash "$preview/checkout/$self" check > /dev/null || result=1
    git worktree remove --force "$preview/checkout"
    rmdir "$preview"
    [[ $result == 0 ]] || refuse "release $1 does not accept the settings, see above. Nothing was changed. $(app_state). Next: correct $settings, then repeat"
}

migrations_between() {
    git diff --name-only "$1" "$2" -- ':(glob)backend/service-*/src/main/resources/db/migration/*'
}

upgrade() {
    clean_checkout
    check
    need_data
    running_release
    target_release "$1"
    if git merge-base --is-ancestor "$target" HEAD; then refuse "$target is older than the deployed release. Use: $self rollback $target"; fi
    preview_check "$target"
    local set
    set="$DEVFLOW_RELEASE-before-$target-$(date +%Y%m%d-%H%M%S)"
    say "Backing up release $DEVFLOW_RELEASE as $set. The app is closed from now on"
    trap '[[ $? == 0 ]] || stopped "The upgrade did not start and no data was changed" "$(next_step)"' EXIT
    if ! recovery backup "$state/backups/$set" --key-file "$state/backup_key" --leave-stopped; then
        say "The backup failed. Release $DEVFLOW_RELEASE starts again"
        # Its own process: inside a condition this shell would not stop at an error.
        trap - EXIT
        bash "$self" up || exit 1  # It says itself what to do next.
        refuse "the backup failed, see above. Release $DEVFLOW_RELEASE runs again and no data was changed. Next: fix the cause, then repeat the upgrade"
    fi
    say "New migrations: $(migrations_between "$DEVFLOW_RELEASE" "$target" | wc -l)"
    note upgrade "$DEVFLOW_RELEASE $target $set"
    switch_to "$target"
    exec bash "$self" continue-upgrade
}

continue_upgrade() {
    local old new set
    read -r old new set < "$state/upgrade"
    # shellcheck disable=SC2064  # The values of now.
    trap "[[ \$? == 0 ]] || stopped 'The upgrade from $old to $new is not complete. Backup: $set' '$self rollback $old'" EXIT
    rm -f "$state/drained"
    check
    check_images
    start_release "${start_order[@]}"
}

number() { [[ "$1" =~ ^[0-9]+$ ]]; }

# Sets pending, queued and held. No answer is an error and never a zero.
count_events() {
    local owner answer
    pending=0 held=0
    for owner in board gitci ai; do
        answer=$(sql "$owner" "SELECT count(*) FROM split_transport_deliveries WHERE status = 'PENDING'") || return 1
        number "$answer" || return 1
        pending=$((pending + answer))
    done
    # A deployed release has queues, so an empty list or a queue without a number is no answer either.
    queued=$(stack exec -T rabbitmq rabbitmqctl -q list_queues name messages | awk '
        $1 ~ /^devflow\.split\.q\./ {found = 1; sum += $2; if ($2 !~ /^[0-9]+$/) broken = 1}
        END {if (!found || broken) exit 1; print sum}') || return 1
    for owner in board gitci ai notification; do
        answer=$(sql "$owner" "SELECT count(*) FROM pg_class WHERE oid = to_regclass('split_transport_parked')") || return 1
        number "$answer" || return 1
        (( answer == 1 )) || continue  # This release has no such table for this service.
        answer=$(sql "$owner" "SELECT (SELECT count(*) FROM split_transport_parked)
            + (SELECT count(*) FROM split_transport_quarantine WHERE replayed_at IS NULL)") || return 1
        number "$answer" || return 1
        held=$((held + answer))
    done
}

# An older version does not know a new event, so none may be on its way. See scripts/split/README.md.
wait_until_drained() {
    local i empty=0 silent=0 pending queued held
    for i in {1..60}; do
        if ! count_events; then
            empty=0 silent=$((silent + 1))
            if (( silent == 5 )); then
                reason='PostgreSQL or RabbitMQ does not answer, so nobody knows whether events are left'
                return 1
            fi
        elif (( pending == 0 && queued == 0 && held == 0 )); then
            # Twice, because a service can send an event of its own between two of the questions above.
            empty=$((empty + 1)) silent=0
            if (( empty == 2 )); then return 0; fi
        else
            empty=0 silent=0
        fi
        sleep 2
    done
    reason="$pending event(s) unsent, $queued queued, $held parked or quarantined, and the older version may not know them"
    (( ${held:-0} == 0 )) || reason+=". Replay the quarantined ones first (section 7 of DEPLOY_SPLIT.md)"
    return 1
}

# An older release without erasure keeps the open jobs but does not run them. That is no reason to stay on a broken release.
warn_open_erasures() {
    local found open
    if git grep -q split_erasure_jobs "$1" -- backend/service-auth; then return 0; fi
    if found=$(sql auth "SELECT count(*) FROM pg_class WHERE oid = to_regclass('split_erasure_jobs')") && number "$found"; then
        (( found == 1 )) || return 0
        if open=$(sql auth 'SELECT count(*) FROM split_erasure_jobs') && number "$open"; then
            (( open == 0 )) || say "WARNING: $open deletion(s) of a workspace or an account are not finished. $1 does not finish them. Their data stay until you upgrade again"
            return 0
        fi
    fi
    say 'WARNING: it is unknown whether deletions of workspaces or accounts are unfinished'
}

rollback() {
    clean_checkout
    load_settings  # Not check: a new release that fails it is a reason to go back.
    local now newer=$DEVFLOW_RELEASE
    reason='see the last line above'  # Not local: the trap reads it after this function has ended.
    need_data
    now=$(noted current)
    [[ -n "$now" ]] || refuse "nothing was deployed yet. Next: $self up"
    if [[ "$(git rev-parse --short=12 "$1^{commit}" 2>/dev/null)" == "$newer" && "$now" != "$newer" ]]; then
        # An earlier rollback was cut short. Only it may skip the wait for the events.
        [[ "$(noted drained)" == "$now $newer" ]] ||
            refuse "release $now is deployed, and its events were not checked. $(app_state). Next: git checkout --detach $now, then $self rollback $newer"
        exec bash "$self" continue-rollback
    fi
    target_release "$1"
    [[ "$newer" == "$now" || "$target" == "$now" ]] ||
        refuse "release $now is deployed but $newer is checked out. $(app_state). Next: $(next_step)"
    preview_check "$target"
    # shellcheck disable=SC2064  # The commit of now; the reason of later.
    trap "[[ \$? == 0 ]] || stopped \"Release $newer was not rolled back: \$reason\" \"$self rollback $target\$(fallback_set $target)\"" EXIT
    if [[ "$now" == "$target" ]]; then
        say "$newer has served no request, so there is nothing to wait for"
    else
        say "Closing the app. $newer runs behind it until its events are delivered"
        stack stop web
        # After "down" or a crash they may be missing. A service that cannot start leaves its events, and those are counted.
        stack up -d --wait --wait-timeout 160 postgres rabbitmq
        recovery reopen
        stack up -d --no-deps redis minio auth board gitci ai notification gateway || say "Not every service of $newer started"
        wait_until_drained || exit 1
        warn_open_erasures "$target"
        note drained "$now $target"
    fi
    switch_to "$target"
    exec bash "$self" continue-rollback
}

continue_rollback() {
    # shellcheck disable=SC2064
    trap "[[ \$? == 0 ]] || stopped 'Release $(git rev-parse --short=12 HEAD) did not start completely' \"\$(next_step)\$(fallback_set $(git rev-parse --short=12 HEAD))\"" EXIT
    check
    check_images
    # The producer first: from then on nothing sends the newer events.
    start_release board gitci ai notification auth gateway web
    rm -f "$state/drained"
}

backup() {
    clean_checkout
    check
    need_data
    running_release
    trap '[[ $? == 0 ]] || stopped "The backup is not complete, see above" "fix the cause, then $(next_step)"' EXIT
    recovery backup "$state/backups/${1:-$DEVFLOW_RELEASE-$(date +%Y%m%d-%H%M%S)}" --key-file "$state/backup_key"
    df -h "$state/backups" | tail -1
}

restore() {
    clean_checkout
    load_settings
    local commit used found record project release name
    if [[ "$1" == --resume ]]; then
        read -r project release name <<< "$(noted restoring)" || true
        [[ "$project $release" == "$COMPOSE_PROJECT_NAME $DEVFLOW_RELEASE" ]] ||
            refuse "there is no restore to go on with in project $COMPOSE_PROJECT_NAME at $DEVFLOW_RELEASE. Next: $(next_step)"
        check
        check_images
        trap '[[ $? == 0 ]] || restore_stopped' EXIT
        stack up -d --no-deps --wait postgres
        record=$(stack exec -T postgres psql -U postgres -XAtc "SELECT shobj_description(oid, 'pg_database') FROM pg_database
            WHERE datname = 'postgres'")
        # From "started" on the data are complete and services may have written, so only the start is left.
        [[ "$record" == devflow-split-restore:started:* ]] || recovery restore "$@"
    else
        [[ -f "$state/backups/$1/data.hmac" ]] || refuse "there is no complete set $state/backups/$1"
        # Only for an early answer. recovery.py checks the authenticated copy inside the set.
        commit=$(cat "$state/backups/$1/commit" 2>/dev/null) || refuse 'the set does not name its commit'
        [[ "$commit" == "$(git rev-parse HEAD)" ]] ||
            refuse "the set belongs to commit $commit. Next: git checkout --detach $commit, and build or load its images"
        check
        check_images
        found=$(resources "$COMPOSE_PROJECT_NAME") || refuse 'Docker does not answer'
        [[ -z "$found" ]] || refuse "project $COMPOSE_PROJECT_NAME is not empty and stays as it is. $(app_state). Next: $(other_project "$1" || echo "start Docker, then $self status")"
        used=$(docker ps -q --filter "publish=$DEVFLOW_EDGE_PORT")
        [[ -z "$used" ]] || refuse "another stack uses port $DEVFLOW_EDGE_PORT. Next: $self down with the COMPOSE_PROJECT_NAME of that stack"
        stack pull --quiet --ignore-buildable
        trap '[[ $? == 0 ]] || restore_stopped' EXIT
        rm -f "$state/restoring-stage"
        note restoring "$COMPOSE_PROJECT_NAME $DEVFLOW_RELEASE $1"
        recovery restore "$state/backups/$1" --key-file "$state/backup_key"
    fi
    rm -f "$state/drained"
    note current "$DEVFLOW_RELEASE"
    rm -f "$state/restoring" "$state/restoring-stage"
    start_release "${start_order[@]}"
}

restore_stopped() {
    local next hint=
    next=$(next_step)
    [[ "$next" != *--resume ]] || hint=' (add --accept-source-loss if the lines above ask for it)'
    stopped 'The restore is not complete' "fix the cause above, then $next$hint"
}

status() {
    load_settings
    local now next running service missing=
    if [[ -e "$state/lock" ]] && ! (flock -n 9) 9>> "$state/lock"; then echo 'Another hosted.sh command is running now. What follows can change at once.'; fi
    now=$(noted current) next=$(next_step)
    echo "Deployed: ${now:-nothing}. Checked out: $DEVFLOW_RELEASE. $(app_state)"
    running=$(stack ps --services --status running) || running=
    for service in postgres redis rabbitmq minio "${start_order[@]}"; do
        grep -qx "$service" <<< "$running" || missing+=" $service"
    done
    if [[ "$next" != "$self up" ]]; then echo "The last command is not complete. Next: $next"
    elif [[ -n "$missing" ]]; then echo "Not running:$missing. Next: $next"; fi
    stack ps --format 'table {{.Service}}\t{{.Status}}\t{{.Ports}}'
    stack stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}'
    docker system df
    df -h "$state" | tail -1
    openssl x509 -in "$SPLIT_SECRETS/tls_fullchain" -noout -enddate 2>/dev/null || true
}

close() {
    load_settings
    stack stop web
    say "The app is closed. Open it with: $self up"
}

probe() {
    load_settings
    [[ -z "${SMOKE_ACCESS_TOKEN_FILE:-}" ]] || export SMOKE_ACCESS_TOKEN_FILE="$(absolute "$SMOKE_ACCESS_TOKEN_FILE")"
    scripts/smoke/postdeploy-check.sh --split --api-url "$DEVFLOW_PUBLIC_ORIGIN" --frontend-url "$DEVFLOW_PUBLIC_ORIGIN"
}

# One command at a time, or the backup of the night could stop an upgrade half-way. "close" stays possible at any time.
# The lock lives as long as this process or a child of it, and goes on through the exec of upgrade and rollback.
take_lock() {
    [[ -z "${DEVFLOW_HOSTED_LOCKED:-}" && -d "$state" ]] || return 0
    exec 9>> "$state/lock"
    flock "$@" 9 || refuse 'another hosted.sh command is running. Nothing was changed. Next: wait until it has ended, then repeat'
    export DEVFLOW_HOSTED_LOCKED=true
}

main() {
    local command=${1:-}
    [[ $# == 0 ]] || shift
    case "$command" in
        up|upgrade|rollback|backup|restore|down) take_lock -n ;;
        certificate) take_lock -w 1800 ;;  # A renewal can wait, but nobody would repeat it.
    esac
    case "$command/$#" in
        init/0|check/0|build/1|up/0|close/0|status/0|probe/0|certificate/2|save/1|load/2|upgrade/1|rollback/1|restore/1|backup/[01])
            "$command" "$@"
            [[ "$command" != check ]] || echo 'Ready to start' ;;
        restore/2) [[ "$1 $2" == '--resume --accept-source-loss' ]] || usage; restore "$@" ;;
        replay/*) load_settings; recovery replay "$@" ;;
        continue-upgrade/0) continue_upgrade ;;
        continue-rollback/0) continue_rollback ;;
        watch/1) load_settings; exec python3 scripts/split/hosted_watch.py "$1" ;;
        down/0) load_settings; stack --profile provision down ;;
        *) usage ;;
    esac
}
# On one line, because upgrade and rollback replace this file while it runs.
main "$@"; exit
