"""Exercise the running containers and the domain catalog, before and after restart."""
import json
import os
import subprocess
import time


def run(*cmd):
    return subprocess.check_output(cmd, text=True).strip()


def compose(*cmd):
    return run("docker", "compose", "-f", "compose.split.yml", *cmd)


owners = {"auth": (20, 24, 69, 1, 4, 3), "board": (29, 36, 107, 3, 6, 6),
          "gitci": (17, 18, 65, 0, 4, 8), "ai": (8, 1, 16, 0, 3, 9),
          "notification": (13, 5, 47, 0, 3, 7)}
expected_transport_tables = {
    "auth": ["split_erasure_jobs", "split_erasure_steps"],
    "board": sorted([
        "split_transport_consumer_retries", "split_erased_workspaces",
        "split_transport_outbox", "split_transport_deliveries", "split_transport_sequences",
        "split_transport_receipts", "split_transport_cursors", "split_transport_parked",
        "split_transport_quarantine", "split_transport_replay_audit", "split_fixture_idempotency",
    ]),
    "gitci": sorted([
        "split_transport_consumer_retries",
        "split_transport_deliveries", "split_transport_sequences",
        "split_transport_receipts", "split_transport_cursors", "split_transport_parked",
        "split_transport_quarantine", "split_transport_replay_audit", "split_fixture_idempotency",
        "split_ci_task_failed_intents", "split_removed_tasks", "split_erased_workspaces",
    ]),
    "ai": sorted([
        "split_ai_ci_summary_jobs", "split_removed_tasks", "split_erased_workspaces",
        "split_transport_consumer_retries",
        "split_transport_outbox", "split_transport_deliveries", "split_transport_sequences",
        "split_transport_receipts", "split_transport_cursors", "split_transport_parked",
        "split_transport_quarantine", "split_transport_replay_audit",
    ]),
    "notification": sorted([
        "split_ci_summary_projection", "split_erased_workspaces",
        "split_transport_consumer_retries",
        "split_transport_receipts", "split_transport_cursors", "split_transport_parked",
        "split_transport_quarantine", "split_transport_replay_audit", "split_fixture_idempotency",
    ]),
}
for service in ('rabbitmq', 'redis'):
    if run('docker', 'inspect', '-f', '{{.State.Health.Status}}', compose('ps', '-q', service)) != 'healthy':
        raise RuntimeError(service)
compose('exec', '-T', 'rabbitmq', 'sh', '-ec', """
    test "$(id -un)" = rabbitmq
    ! grep -aq RABBITMQ_DEFAULT_PASS /proc/1/environ || exit 1
    rabbitmqctl -q list_users | grep -q '^devflow'
    if rabbitmqctl -q authenticate_user guest guest >/dev/null 2>&1; then exit 1; fi
""")
compose('exec', '-T', 'redis', 'sh', '-ec', """
    redis-cli --raw ping | grep -q NOAUTH
    export REDISCLI_AUTH=$(cut -d ' ' -f2 /run/secrets/cache)
    test "$(redis-cli --raw config get maxmemory | tail -1)" = 150994944
    test "$(redis-cli --raw config get maxmemory-policy | tail -1)" = noeviction
    test "$(redis-cli --raw config get appendonly | tail -1)" = no
    test -z "$(redis-cli --raw config get save | tail -1)"
""")
pids = set()
images = set()
deadline = time.monotonic() + 100
for name in [*owners, "gateway"]:
    container = compose("ps", "-q", name)
    while run("docker", "inspect", "-f", "{{.State.Health.Status}}", container) != "healthy":
        if time.monotonic() > deadline:
            raise RuntimeError(f"{name} did not become healthy")
        time.sleep(2)
    pids.add(run("docker", "inspect", "-f", "{{.State.Pid}}", container))
    images.add(run("docker", "inspect", "-f", "{{.Image}}", container))
    response = compose("exec", "-T", name, "curl", "-fsS", "--max-time", "5",
                       "http://localhost:8081/actuator/health/readiness")
    if json.loads(response).get("status") != "UP":
        raise RuntimeError(name)
    code = compose("exec", "-T", name, "curl", "-sS", "--max-time", "5", "-o", "/dev/null",
                   "-w", "%{http_code}", "http://localhost:8080/actuator/health/readiness")
    if code != "404":
        raise RuntimeError(f"{name} management route visible on application port")
    peak = compose("exec", "-T", name, "sh", "-c", "cat /sys/fs/cgroup/memory.peak 2>/dev/null || echo unknown")
    print(name, "peak bytes", peak, flush=True)
    if name == 'gateway':
        continue
    sql = f"""
        SELECT (SELECT count(*) FROM pg_tables WHERE schemaname='public' AND tablename NOT LIKE 'split_%'),
               (SELECT count(*) FROM pg_constraint WHERE contype='f' AND conrelid::regclass::text NOT LIKE 'split_%'),
               (SELECT count(*) FROM pg_indexes WHERE schemaname='public' AND tablename NOT LIKE 'split_%'),
               (SELECT count(*) FROM pg_trigger WHERE NOT tgisinternal),
               (SELECT count(*) FROM pg_stat_activity WHERE datname=current_database()
                AND usename='{name}_runtime'),
               (SELECT count(*) FROM history.flyway_schema_history WHERE success AND type='SQL'),
               (SELECT count(*) FROM pg_extension WHERE extname='vector'),
               (SELECT count(*) FROM pg_tables WHERE schemaname='history' AND tablename <> 'flyway_schema_history'),
               (SELECT COALESCE(string_agg(tablename, ',' ORDER BY tablename), '')
                FROM pg_tables WHERE schemaname='public' AND tablename LIKE 'split_%');
        """
    values = compose("exec", "-T", "postgres", "psql", "-U", "postgres", "-d", "devflow_" + name,
                     "-XAt", "-v", "ON_ERROR_STOP=1", "-c", sql)
    parts = values.split("|")
    tables, keys, indexes, triggers, connections, history, vector, stray = map(int, parts[:8])
    actual_transport = [t for t in parts[8].split(",") if t]
    print(name, values, flush=True)
    expected = owners[name]
    if stray or f"Runtime pool limit {expected[4]}" not in run("docker", "logs", container):
        raise RuntimeError(f"{name} misplaced domain objects or incorrect pool limit")
    if vector != int(name == 'gitci' and 'pgvector' in os.getenv('SPLIT_POSTGRES', '')):
        raise RuntimeError(f"{name} unexpected vector installation")
    if actual_transport != expected_transport_tables[name]:
        raise RuntimeError(f"{name} transport tables mismatch: got {actual_transport}, expected {expected_transport_tables[name]}")
    if (tables, keys, indexes - vector, triggers) != expected[:4] or history != expected[5] or not (
            1 <= connections <= expected[4]):
        raise RuntimeError(f"{name} catalog, migration count, or connection mismatch")
if len(pids) != 6 or len(images) != 6:
    raise RuntimeError("Expected six independent processes and images")
