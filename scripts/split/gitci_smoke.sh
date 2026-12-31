# Sourced by gate_a_smoke.sh with its isolated stack, temporary credentials and live task.
gitci_sql() { stack exec -T postgres psql -U postgres -d devflow_gitci -XAt -v ON_ERROR_STOP=1 "$@"; }
await_value() {
    local expected=$1 actual=''
    shift
    for _ in $(seq 1 "${AWAIT_ATTEMPTS:-45}"); do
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
push_code=$(push_event)
[[ "$push_code" == 204 ]] || { echo "Signed push without a broker: expected 204, got $push_code" >&2; exit 1; }
# The relay holds the row as PROCESSING while it tries to publish, then puts it back.
await_value 1 gitci_sql -c "SELECT count(*) FROM git_domain_event_outbox WHERE status='PENDING'"
stack stop board
stack start rabbitmq
await_value PUBLISHED gitci_sql -c 'SELECT status FROM git_domain_event_outbox'
stack stop auth
stack start board
await_value "$inprog_col_id|$((git_version + 1))" board_sql -c "SELECT column_id,version FROM tasks WHERE id='$git_task'"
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
[[ "$(board_sql -c "SELECT version FROM tasks WHERE id='$git_task'")" == "$((git_version + 1))" ]]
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
# AI is stopped, so the alert waits for its result instead of reaching the inbox.
await_value 1 notif_sql -c "SELECT count(*) FROM ci_held_alerts WHERE task_id='$git_task'"
[[ "$(notif_sql -c "SELECT count(*) FROM notifications WHERE reference_id='$git_task' AND type='ci.task_failed'")" == 0 ]]
if ! stack logs gitci notification | awk '/sample_canary/ { leaked=1 } END { exit leaked }'; then
    echo "Synthetic CI secret appeared in runtime logs" >&2
    exit 1
fi
echo "D5.1 isolated log fetch, redaction and held CI alert: PASS"

# Resume AI to consume the durable failure event and relay a labeled fixture summary.
stack start ai
ai_sql() { stack exec -T postgres psql -U postgres -d devflow_ai -XAt -v ON_ERROR_STOP=1 "$@"; }
if ! await_value 1 ai_sql -c "SELECT count(*) FROM ai_ci_summaries WHERE workspace_id='$workspace_id' AND run_attempt=1 AND source='FALLBACK' AND summary_markdown LIKE '%AssertionFailedError%' AND summary_markdown NOT LIKE '%sample_canary%'"; then
    gitci_sql -c "SELECT status, count(*) FROM ci_failure_event_outbox GROUP BY status" >&2
    ai_sql -c "SELECT state, read_attempts, count(*) FROM split_ai_ci_summary_jobs GROUP BY state, read_attempts" >&2
    ai_sql -c "SELECT reason, count(*) FROM split_transport_quarantine GROUP BY reason" >&2
    ai_sql -c "SELECT source, count(*) FROM ai_ci_summaries GROUP BY source" >&2
    exit 1
fi
# Automatic analysis is off here. AI reports that after its first wait of 45 seconds, and the alert goes out because of
# this result, not because its own limit of five minutes has passed.
AWAIT_ATTEMPTS=100 await_value 'SKIPPED|OFF' ai_sql -c "SELECT state, reason FROM ai_ci_analyses WHERE workspace_id='$workspace_id'"
await_value OFF notif_sql -c "SELECT result FROM ci_analysis_results WHERE workspace_id='$workspace_id'"
await_value 0 notif_sql -c "SELECT count(*) FROM ci_held_alerts WHERE task_id='$git_task'"
await_value 1 notif_sql -c "SELECT count(*) FROM notifications WHERE reference_id='$git_task' AND recipient_id='$user_id' AND type='ci.task_failed' AND content LIKE 'Deterministic QA fixture%' AND content LIKE '%AssertionFailedError%'"
[[ "$(notif_sql -c "SELECT count(*) FROM notifications WHERE reference_id='$git_task' AND type='ci.task_failed'")" == 1 ]]
# Verify AI actually ACKed its broker delivery (no retry loop on devflow.split.q.ai).
ai_ready() {
    stack exec -T ai curl -s --max-time 3 -o /dev/null -w '%{http_code}' \
        http://localhost:8081/actuator/health/readiness || true
}
await_value 200 ai_ready
ai_acked=$(stack exec -T ai curl -fsS --max-time 3 \
    "http://localhost:8081/actuator/metrics/devflow.split.delivery?tag=outcome:committed_and_acked")
printf '%s' "$ai_acked" | python3 -c '
import json, sys
metric = json.load(sys.stdin)
assert any(m["statistic"] == "COUNT" and m["value"] >= 1 for m in metric["measurements"])
'
ai_retry_code=$(stack exec -T ai curl -sS --max-time 3 -o /dev/null -w '%{http_code}' \
    "http://localhost:8081/actuator/metrics/devflow.split.delivery?tag=outcome:retry_scheduled")
[[ "$ai_retry_code" == "404" ]]
echo "D6 signed failure, durable AI job and deterministic inbox summary: PASS"

# The failure is in a group, and an admin can send a failed event again. Board already has this one, so nothing moves.
clusters=$(edge_as "$edge_access" GET "/gitci/failures/clusters?workspaceId=$workspace_id&repositoryId=$repo")
python3 -c '
import json, sys
[group] = json.load(sys.stdin)["items"]
assert group["count"] == 1 and group["method"] == "SEED" and group["similarity"] is None
' <<<"$clusters"
gitci_sql -q <<'SQL'
BEGIN;
UPDATE split_transport_deliveries d SET status='QUARANTINED', confirmed_at=NULL, last_error='NACKED'
    FROM git_domain_event_outbox o WHERE o.id=d.event_id;
UPDATE git_domain_event_outbox SET status='FAILED', published_at=NULL;
COMMIT;
SQL
failed_events="/gitci/workspaces/$workspace_id/outbox/failed"
auth_sql -q -c "UPDATE public.workspace_members SET role='ADMIN' WHERE user_id='$creator_id' AND workspace_id='$workspace_id' AND role='MEMBER'"
failed_event=$(edge_as "$edge_access" GET "$failed_events" | python3 -c 'import json, sys; [item] = json.load(sys.stdin)["items"]; print(item["id"])')
[[ "$(edge_as "$edge_access" POST "$failed_events/$failed_event/requeue" | token requeuedCount)" == 1 ]]
[[ "$(status_as "$edge_access" POST "$failed_events/$failed_event/requeue")" == 404 ]]
await_value PUBLISHED gitci_sql -c 'SELECT status FROM git_domain_event_outbox'
[[ "$(board_sql -c "SELECT version FROM tasks WHERE id='$git_task'")" == "$((git_version + 1))" ]]
echo "W5.2 failure group and requeued event: PASS"


# An authenticated owner read with a malformed identifier fails before querying the owner.
read_path="/reads/notification/$(date +%s)/assignees/$workspace_id/invalid-task"
read_signature=$(python3 -c '
import base64, hmac, sys
with open(sys.argv[1], "rb") as key:
    mac = hmac.digest(key.read().strip(), sys.argv[2].encode(), "sha256")
print(base64.urlsafe_b64encode(mac).decode().rstrip("="))
' "$SPLIT_SECRETS/internal_hmac" "board$read_path")
read_status=$(stack exec -T notification curl -sS --max-time 3 -o /dev/null -w '%{http_code} %{content_type}' \
    -H "X-Read: $read_signature" "http://board:8083$read_path")
if [[ "$read_status" != '400 application/problem+json' ]]; then
    echo "Malformed owner read: expected 400 application/problem+json, got $read_status" >&2
    exit 1
fi

# Notification retries must be observable on the management port only.
metric_path=/actuator/metrics/devflow.split.delivery
metrics=$(stack exec -T notification curl -fsS --max-time 3 \
    "http://localhost:8081$metric_path?tag=outcome:retry_scheduled")
printf '%s' "$metrics" | python3 -c '
import json, sys
metric = json.load(sys.stdin)
assert any(m["statistic"] == "COUNT" and m["value"] >= 1 for m in metric["measurements"])
'
[[ "$(stack exec -T gateway curl -sS --max-time 3 -o /dev/null -w '%{http_code}' \
    "http://localhost:8080$metric_path")" == 404 ]]
echo "D5.1 private owner validation and worker retry metrics: PASS"

# Persistent recipient lookup failures exhaust the budget without an inbox write.
stack stop auth
log="$SPLIT_SECRETS/logs/$repo/5001-2-$sha"
printf 'AssertionFailedError on rerun\n' > "$log"
chmod 444 "$log"
delivery=$(openssl rand -hex 16)
body=$(printf '{"repository":{"id":41001},"action":"completed","workflow_run":{"id":5001,"run_attempt":2,"head_sha":"%s","head_branch":"main","conclusion":"failure","updated_at":"%s"}}' "$sha" "$(date -u +%FT%TZ)")
[[ "$(push_event workflow_run)" == 204 ]]
# An alert about a run is held and has retries of its own, so an opened pull request exhausts the ones of the consumer.
delivery=$(openssl rand -hex 16)
body=$(printf '{"repository":{"id":41001},"action":"opened","number":7,"pull_request":{"number":7,"title":"fix %s","state":"open","merged":false,"head":{"ref":"fix/smoke","sha":"%s"},"base":{"ref":"main","repo":{"id":41001}},"created_at":"%s","updated_at":"%s"}}' "$key" "$sha" "$(date -u +%FT%TZ)" "$(date -u +%FT%TZ)")
[[ "$(push_event pull_request)" == 204 ]]
await_value 5 notif_sql -c "SELECT attempts FROM split_transport_quarantine WHERE event_type='git.pr_opened' AND reason='CONSUMER_RETRY_EXHAUSTED' AND aggregate_id='$git_task'"
[[ "$(notif_sql -c "SELECT count(*) FROM notifications WHERE reference_id='$git_task' AND type='git.pr_opened'")" == 0 ]]
[[ "$(notif_sql -c "SELECT count(*) FROM notifications WHERE reference_id='$git_task' AND type='ci.task_failed'")" == 1 ]]
# Prove attempt #1 did not head-of-line block devflow.split.q.ai: AI must consume and summarize attempt #2.
await_value 1 ai_sql -c "SELECT count(*) FROM ai_ci_summaries WHERE workspace_id='$workspace_id' AND run_attempt=2 AND source='FALLBACK' AND summary_markdown LIKE '%AssertionFailedError on rerun%'"
echo "D5.1 exhausted consumer retries durably quarantined: PASS"
