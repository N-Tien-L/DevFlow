#!/usr/bin/env bash
# Makes CI runs fail and pass on the demo stack without GitHub, to show the analysis, the saved fix and the next failure.
# Start the stack with DEVFLOW_CI_MEMORY=true. Use the same DEVFLOW_* variables here as for demo.sh.
set -euo pipefail

usage() {
    cat >&2 <<'TEXT'
Usage: scripts/split/ci_memory_demo.sh COMMAND
  first    Connect a made-up repository and let a run fail for a new task of the demo owner
  fixed    Let the next run of the task that failed last pass
  second   Let a run fail for another new task, with the same error at other lines. Can be repeated
TEXT
    exit 2
}
[[ $# == 1 && "$1" =~ ^(first|fixed|second)$ ]] || usage

secrets=${DEVFLOW_DEMO_STATE:-$HOME/.local/state/devflow-demo}/secrets
project=${DEVFLOW_DEMO_PROJECT:-devflow-demo}
host=devflow.localhost
port=${DEVFLOW_EDGE_PORT:-8443}
origin=https://$host:$port
repository=acme/checkout
remote_id=850001
workflow=7001
first_run=5001
state=$secrets/ci_memory
umask 077

fail() { echo "$1" >&2; exit 1; }
[[ -d "$secrets/logs" ]] || fail "$secrets/logs is missing. Run first: DEVFLOW_CI_MEMORY=true scripts/split/demo.sh up"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

edge() { curl -sS --max-time 15 --cacert "$secrets/tls_fullchain" --resolve "$host:$port:127.0.0.1" -H "Origin: $origin" "$@"; }
# method, path below /api/v1; a body comes on standard input. Prints the answer, or stops with its status and code.
api() {
    local status
    status=$(edge -X "$1" -H @"$work/session" -H 'Content-Type: application/json' -o "$work/answer" -w '%{http_code}' \
        --data-binary @- "$origin/api/v1$2")
    [[ "$status" == 2* ]] || fail "$1 $2 answered $status $(value code < "$work/answer" 2>/dev/null)"
    cat "$work/answer"
}
# Path into a JSON document on standard input, such as items.0.id. Prints nothing when there is no value.
value() {
    python3 -c '
import json, sys
found = json.load(sys.stdin)
for step in sys.argv[1].split("."):
    if isinstance(found, list):
        found = found[int(step)] if int(step) < len(found) else None
    else:
        found = (found or {}).get(step)
print("" if found is None else found)' "$1"
}
sql() { docker compose -p "$project" exec -T postgres psql -U postgres -d devflow_auth -XAt -v ON_ERROR_STOP=1 -c "$1" < /dev/null; }

sign_in_as_owner() {
    local email
    email=$(sql "SELECT email FROM public.users WHERE email LIKE 'owner+%@fixture.devflow.local'")
    [[ -n "$email" ]] || fail 'There are no demo users. Run first: scripts/split/demo.sh seed'
    # The bot check of the demo accepts Cloudflare's published test answer, but it needs the internet. Auth allows five
    # sign-ins per minute and counts the failed ones, and the browser of the demo needs some of them.
    local access='' reason='' try
    for try in 1 2 3; do
        python3 -c '
import json, sys
print(json.dumps({"email": sys.argv[1], "password": open(sys.argv[2]).read().strip(),
                  "turnstileToken": "XXXX.DUMMY.TOKEN.XXXX"}))' "$email" "$secrets/logins/owner" |
            edge -X POST -H 'Content-Type: application/json' --data-binary @- "$origin/api/v1/auth/login" > "$work/login"
        access=$(value accessToken < "$work/login")
        reason=$(value code < "$work/login")
        [[ -z "$access" && "$reason" == BOT_PROTECTION_UNAVAILABLE && $try != 3 ]] || break
        sleep 5
    done
    case "$reason" in
        RATE_LIMIT_EXCEEDED) fail 'Too many sign-ins in a short time. Wait a minute, then repeat this command.' ;;
        BOT_PROTECTION_UNAVAILABLE) fail 'The bot check of the sign-in did not answer. It needs the internet. Wait a minute, then repeat this command.' ;;
    esac
    [[ -n "$access" ]] || fail "The demo owner cannot sign in: ${reason:-no answer}"
    echo "Authorization: Bearer $access" > "$work/session"
    rm "$work/login"
}

connect() {
    local connected
    connected=$(api POST "/gitci/workspaces/$workspace/repositories" <<<"{\"repository\":\"$repository\",\"boardId\":\"$board\"}")
    mkdir -p -m 0700 "$state"
    value webhookSecret <<<"$connected" > "$state/webhook_secret"
    value repository.id <<<"$connected" > "$state/repository"
    echo "$first_run" > "$state/next_run"
    echo 0 > "$state/failures"
}

# event, body: signs as GitHub does, with the secret that DevFlow showed once.
deliver() {
    local signature status
    printf %s "$2" > "$work/body"
    signature=$(python3 -c '
import hmac, sys
secret, body = (open(name, "rb").read() for name in sys.argv[1:])
print(hmac.digest(secret.strip(), body, "sha256").hex())' "$state/webhook_secret" "$work/body")
    status=$(edge -X POST -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' -H "X-GitHub-Event: $1" \
        -H "X-GitHub-Delivery: $(openssl rand -hex 16)" -H "X-Hub-Signature-256: sha256=$signature" \
        --data-binary @"$work/body" "$origin/api/v1/gitci/webhook/github?repositoryId=$repo")
    [[ "$status" == 2* ]] || fail "The signed $1 answered $status"
}

# Description, then a command that succeeds when it is there.
await() {
    local what=$1
    shift
    for _ in $(seq 1 60); do
        ! "$@" || return 0
        sleep 1
    done
    fail "Still missing after a minute: $what"
}

failure_of() {
    failure=$(api GET "/gitci/workspaces/$workspace/tasks/$1/activity" < /dev/null | value ciRuns.0.failureId)
    [[ -n "$failure" ]]
}

grouped() {
    count=$(api GET "/gitci/failures/clusters?workspaceId=$workspace&repositoryId=$repo" < /dev/null | value items.0.count)
    [[ "$count" == "$1" ]]
}

ci_state() { [[ "$(api GET "/gitci/workspaces/$workspace/tasks/$1/ci-status" < /dev/null | value state)" == "$2" ]]; }

# key of the task, branch, run, conclusion. The push links the commit to the task.
run_ci() {
    local now
    now=$(date -u +%FT%TZ)
    deliver push "{\"repository\":{\"id\":$remote_id},\"ref\":\"refs/heads/$2\",\"after\":\"$sha\",\"commits\":[{\"id\":\"$sha\",\"message\":\"Update checkout for $1\",\"timestamp\":\"$now\"}]}"
    deliver workflow_run "{\"repository\":{\"id\":$remote_id},\"action\":\"completed\",\"workflow_run\":{\"id\":$3,\"workflow_id\":$workflow,\"run_attempt\":1,\"head_sha\":\"$sha\",\"head_branch\":\"$2\",\"conclusion\":\"$4\",\"run_started_at\":\"$now\",\"updated_at\":\"$now\"}}"
}

pass_a_run() {
    local id key branch sha run
    read -r id key branch < "$state/last_task"
    sha=$(openssl rand -hex 20)
    run=$(<"$state/next_run")
    run_ci "$key" "$branch" "$run" success
    echo $((run + 1)) > "$state/next_run"
    await "the passed run of $key" ci_state "$id" FIXED
    echo "Task $key: CI run $run passed."
    echo "Next: open the task. Its AI tab asks once whether to save the fix. Then run: $0 second"
}

# title, two line numbers of the stack, and what to do next
fail_a_run() {
    local column task id key sha run now folder branch
    column=$(api GET "/boards/$board" < /dev/null | value columns.0.id)
    [[ -n "$column" ]] || fail 'The demo board has no column'
    task=$(api POST "/columns/$column/tasks" <<<"{\"title\":\"$1\",\"assigneeId\":\"$owner\"}")
    id=$(value id <<<"$task")
    key=$(value taskKey <<<"$task")
    sha=$(openssl rand -hex 20)
    run=$(<"$state/next_run")
    now=$(date -u +%FT%TZ)
    branch=fix/$key
    # GitCI looks for the log as soon as the run has failed, so it is written first.
    folder=$secrets/logs/$repo
    mkdir -p -m 0755 "$folder"
    {
        echo "$now ##[error]java.lang.UnsupportedClassVersionError: com/acme/Checkout needs class file version 65.0"
        printf '\tat com.acme.Checkout.pay(Checkout.java:%s)\n\tat com.acme.Cart.close(Cart.java:%s)\n' "$2" "$3"
        echo 'DB_PASSWORD=demo_canary_value'
    } > "$folder/$run-1-$sha"
    chmod 0444 "$folder/$run-1-$sha"
    run_ci "$key" "$branch" "$run" failure
    echo "$id $key $branch" > "$state/last_task"
    count_failures=$(($(<"$state/failures") + 1))
    echo "$count_failures" > "$state/failures"
    echo $((run + 1)) > "$state/next_run"
    await "the failed run of $key" failure_of "$id"
    await "the group of the failure" grouped "$count_failures"
    echo "Task $key \"$1\": CI run $run failed. Its group has $count failure(s)."
    echo "  task $id"
    echo "  failure $failure"
    if [[ "$(api GET "/gitci/workspaces/$workspace/failures/$failure/resolution" < /dev/null | value enabled)" == True ]]; then
        echo "Next: $4"
    else
        echo "The memory of solved failures is off, so nobody can save a fix." >&2
    fi
}

sign_in_as_owner
read -r workspace owner < <(sql "SELECT w.id || ' ' || w.owner_id FROM public.workspaces w JOIN public.users u ON u.id = w.owner_id
    WHERE w.slug LIKE 'fixture-ws-a-%' AND u.email LIKE 'owner+%@fixture.devflow.local'") || true
[[ -n "$workspace" ]] || fail 'There is no demo workspace. Run first: scripts/split/demo.sh seed'
board=$(api GET "/workspaces/$workspace/boards" < /dev/null | value items.0.id)
[[ -n "$board" ]] || fail 'There is no demo board. Run first: scripts/split/demo.sh seed'

if [[ "$1" == first ]]; then
    [[ -s "$state/next_run" ]] || connect
    [[ "$(<"$state/next_run")" == "$first_run" ]] || fail "$repository has failed before. Use: $0 second"
    repo=$(<"$state/repository")
    deliver ping "{\"zen\":\"Keep it simple.\",\"hook_id\":1,\"repository\":{\"id\":$remote_id,\"full_name\":\"$repository\"}}"
    fail_a_run 'Checkout fails on the build server' 41 12 \
        "open the task. The analysis is in its AI tab after about a minute. Then run: $0 fixed"
elif [[ "$1" == fixed ]]; then
    [[ -s "$state/last_task" ]] || fail "Run first: $0 first"
    repo=$(<"$state/repository")
    pass_a_run
else
    [[ -s "$state/next_run" && "$(<"$state/next_run")" != "$first_run" ]] || fail "Run first: $0 first"
    repo=$(<"$state/repository")
    run=$(<"$state/next_run")
    fail_a_run "Invoice export fails on the build server" $((run - first_run + 56)) $((run - first_run + 17)) \
        'open the task. It shows the saved fix of the team and does not ask the AI.'
fi
