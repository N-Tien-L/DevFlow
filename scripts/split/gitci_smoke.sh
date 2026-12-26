# Sourced by gate_a_smoke.sh with its isolated stack, temporary credentials and live task.
gitci_sql() { stack exec -T postgres psql -U postgres -d devflow_gitci -XAt -v ON_ERROR_STOP=1 "$@"; }
await_value() {
    local expected=$1 actual=''
    shift
    for _ in $(seq 1 45); do
        actual=$("$@")
        [[ "$actual" == "$expected" ]] && return 0
        sleep 1
    done
    echo "Expected $expected, got $actual" >&2
    return 1
}
stack exec -T -e FIXTURE_TARGET_ALLOWLIST=devflow-gate-a-smoke gitci \
    java -jar /opt/devflow/boot.jar fixture --env LOCAL_ISOLATED --target devflow-gate-a-smoke \
    --operator smoke --version v1 --workspace-id "$workspace_id" --board-id "$board_id" \
    --remote-repo-id 41001 --repo-name devflow/smoke --repo-url https://github.com/devflow/smoke \
    --webhook-secret-file /run/secrets/smoke-webhook --encryption-key-file /run/secrets/gitci_key
repo=$(gitci_sql -c "SELECT id FROM repositories WHERE remote_repo_id='41001'")
key=$(board_sql -c "SELECT 'T-'||lpad(task_number::text,greatest(3,length(task_number::text)),'0') FROM tasks WHERE id='$git_task'")
[[ "$key" =~ ^T-[0-9]{3,4}$ ]]
sha=$(openssl rand -hex 20)
delivery=$(openssl rand -hex 16)
body=$(printf '{"repository":{"id":41001},"ref":"refs/heads/main","after":"%s","commits":[{"id":"%s","message":"fix %s","timestamp":"%s"}]}' "$sha" "$sha" "$key" "$(date -u +%FT%TZ)")
push_event() {
    local signature
    signature=$(printf %s "$body" | python3 -c 'import hmac,sys; print(hmac.digest(open(sys.argv[1],"rb").read().strip(),sys.stdin.buffer.read(),"sha256").hex())' "$SPLIT_SECRETS/smoke-webhook")
    stack exec -T gitci curl -sS --max-time 8 -o /dev/null -w '%{http_code}'  \
        -H "X-GitHub-Event: ${1:-push}" -H "X-GitHub-Delivery: $delivery" -H "X-Hub-Signature-256: sha256=$signature"  \
        -H 'Content-Type: application/json' -d "$body" "http://127.0.0.1:8082/api/v1/gitci/webhook/github?repositoryId=$repo"
}
# Neither public routing nor an unsigned caller may access the private owner reads.
[[ "$(stack exec -T gateway curl -s -o /dev/null -w '%{http_code}' http://board:8083/reads/notification/1234567890/assignees/a/b)" == 403 ]]
[[ "$(stack exec -T gateway curl -s -o /dev/null -w '%{http_code}' --max-time 3 http://gitci:8082/api/v1/gitci/webhook/github || true)" == 000 ]]
stack stop ai rabbitmq
[[ "$(push_event)" == 204 ]]
[[ "$(gitci_sql -c "SELECT count(*) FROM git_domain_event_outbox WHERE status='PENDING'")" == 1 ]]
stack stop board
stack start rabbitmq
await_value PUBLISHED gitci_sql -c 'SELECT status FROM git_domain_event_outbox'
stack stop auth
stack start board
await_value "$inprog_col_id|2" board_sql -c "SELECT column_id,version FROM tasks WHERE id='$git_task'"
await_value 1 board_sql -c "SELECT count(*) FROM board_audit_events WHERE resource_id='$git_task' AND cause='GIT'"
inbox="SELECT count(*) FROM notifications WHERE reference_id='$git_task' AND type='task.status_changed'"
[[ "$(notif_sql -c "$inbox")" == 0 ]]
# Wait for an actual failed read before restoring Auth.
retry_seen() {
    stack logs notification | awk '/notification delivery deferred for retry/ {seen=1} END {print seen+0}'
}
await_value 1 retry_seen
stack start auth
await_value 1 notif_sql -c "$inbox AND recipient_id='$user_id'"
[[ "$(push_event)" == 204 ]]
[[ "$(gitci_sql -c 'SELECT count(*) FROM git_domain_event_outbox')" == 1 ]]
[[ "$(board_sql -c "SELECT version FROM tasks WHERE id='$git_task'")" == 2 ]]
[[ "$(notif_sql -c "$inbox")" == 1 ]]
echo "D5.1 signed push $key replay, recovery and inbox: PASS"
# A mounted, synthetic provider log keeps this test isolated from GitHub.
mkdir -m 755 "$SPLIT_SECRETS/logs/$repo"
log="$SPLIT_SECRETS/logs/$repo/5001-1-$sha"
printf 'AssertionFailedError DB_PASSWORD=sample_canary\n' > "$log"
chmod 444 "$log"
delivery=$(openssl rand -hex 16)
body=$(printf '{"repository":{"id":41001},"action":"completed","workflow_run":{"id":5001,"run_attempt":1,"head_sha":"%s","head_branch":"main","conclusion":"failure","updated_at":"%s"}}' "$sha" "$(date -u +%FT%TZ)")
[[ "$(push_event workflow_run)" == 204 ]]
await_value 1 gitci_sql -c "SELECT count(*) FROM ci_failures WHERE log_status='READY' AND raw_log_snippet LIKE '%AssertionFailedError%' AND raw_log_snippet NOT LIKE '%sample_canary%'"
await_value 1 notif_sql -c "SELECT count(*) FROM notifications WHERE reference_id='$git_task' AND recipient_id='$user_id' AND type='ci.task_failed'"
echo "D5.1 isolated log fetch, redaction and CI inbox: PASS"
