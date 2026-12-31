# DevFlow Load Testing (T-050)

Repeatable k6 + WireMock load test comparing the DevFlow backend with virtual threads disabled (`SPRING_THREADS_VIRTUAL_ENABLED=false`) and enabled (`SPRING_THREADS_VIRTUAL_ENABLED=true`).

The [archived T-050 report](../openspec/changes/archive/2026-12-09-t-050-enable-virtual-threads/evidence/RESULTS.md) covers the local monolith with a stubbed AI provider. Run from the repository root in one Bash session. Keep new results separate from the archived evidence.

## 1. Prerequisites

- Docker and Docker Compose (`docker compose`)
- `curl`, `jq` and OpenSSL for seeding the test user and workspace
- Sufficient file descriptors on the host for 300+ concurrent sockets

Start the stack with the `loadtest` profile and WireMock stub (2 s fixed delay on `/v1/chat/completions`):

```bash
export REGISTRATION_MX_CHECK_ENABLED=false  # synthetic local accounts only
docker compose -f docker-compose.yml -f loadtest/docker-compose.loadtest.yml up -d --build
```

> [!NOTE]
> Per T-050 (D10), Spring Boot Actuator runs on internal management port `8081` (`MANAGEMENT_PORT=8081`), which is **not** published to the host. Running `grafana/k6` on the Compose network (`--network devflow_default`) lets k6 reach both `http://backend:8080` (`BASE_URL`) and `http://backend:8081` (`MANAGEMENT_URL`) directly.
>
> Check `docker network ls` if your Compose project name is not `devflow` (Compose names the default network `<project>_default`). If running the backend directly on the host via `./gradlew :app:bootRun` instead of Compose, pass `--network host` (Linux) or `-e BASE_URL=http://host.docker.internal:8080 -e MANAGEMENT_URL=http://host.docker.internal:8081` with `--add-host=host.docker.internal:host-gateway` (Docker Desktop / macOS / Windows).

## 2. Seed a Test User and Workspace

The local Compose stack starts with `TURNSTILE_ENABLED=false` and Mailpit capturing outbound emails on `http://localhost:8025`. The export above disables the default MX check for the synthetic address. Use an isolated local inbox.

1. **Register a test user** (rate-limited to 3/10m per IP):

   ```bash
   account=$(jq -nc --arg password "Aa1$(openssl rand -hex 16)" --arg email "load-$(openssl rand -hex 6)@example.com" '{email:$email,password:$password}')
   jq '. + {fullName:"Load Test"}' <<<"$account" | curl -sS -X POST http://localhost:8080/api/v1/auth/register \
     -H 'Content-Type: application/json' \
     --data-binary @-
   ```

2. **Verify the email** using the token delivered to Mailpit (`http://localhost:8025`):

   ```bash
   # Extract the verification token from the latest Mailpit message
   VERIFY_TOKEN=$(curl -sS http://localhost:8025/api/v1/messages \
     | jq -r '.messages[0].ID' \
     | xargs -I{} curl -sS http://localhost:8025/api/v1/message/{} \
     | grep -oE 'token=[A-Za-z0-9_-]+' | head -n1 | cut -d= -f2)

   curl -sS -X POST http://localhost:8080/api/v1/auth/verify-email \
     -H 'Content-Type: application/json' \
     -d "{\"token\":\"${VERIFY_TOKEN}\"}"
   ```

3. **Sign in to obtain a JWT** (`application-loadtest.yml` raises `devflow.ai.rate-limit.capacity` to `10000`):

   ```bash
   TOKEN_1=$(curl -sS -X POST http://localhost:8080/api/v1/auth/login \
     -H 'Content-Type: application/json' \
     --data-binary @- <<<"$account" \
     | jq -r '.accessToken')
   ```

4. **Create a workspace (and optional board)** and export `WORKSPACE_ID` and `TOKENS` (never commit tokens):

   ```bash
   export WORKSPACE_ID=$(curl -sS -X POST http://localhost:8080/api/v1/auth/workspaces \
     -H "Authorization: Bearer ${TOKEN_1}" \
     -H 'Content-Type: application/json' \
     -d '{"name":"Loadtest Workspace"}' | jq -r '.id')

   curl -sS -X POST http://localhost:8080/api/v1/boards \
     -H "Authorization: Bearer ${TOKEN_1}" \
     -H 'Content-Type: application/json' \
     -d "{\"workspaceId\":\"${WORKSPACE_ID}\",\"name\":\"Loadtest Board\"}" > /dev/null

   export TOKENS="${TOKEN_1}"
   ```

   To spread requests across multiple users, repeat steps 1–3 and ensure each account has joined the same workspace and pass comma-separated JWTs in `TOKENS` or `TOKEN_1`, `TOKEN_2`, ...

## 3. Run the Comparison (Flag Off vs. Flag On)

Create the evidence output directories once before running k6:

```bash
EVIDENCE=$(mktemp -d)
mkdir -p "$EVIDENCE/flag-off" "$EVIDENCE/flag-on"
echo "$EVIDENCE"
```

### Run A: Virtual threads disabled (`SPRING_THREADS_VIRTUAL_ENABLED=false`)

Restart the backend with the flag off, wait until healthy, then run k6:

```bash
SPRING_THREADS_VIRTUAL_ENABLED=false docker compose -f docker-compose.yml -f loadtest/docker-compose.loadtest.yml up -d backend
```

One-line k6 command (flag off):

```bash
docker run --rm --network devflow_default --user "$(id -u):$(id -g)" -v "$PWD/loadtest/k6:/scripts:ro" -v "$EVIDENCE:/evidence" -e WORKSPACE_ID -e TOKENS -e SUMMARY_OUT=/evidence/flag-off/summary.json grafana/k6:0.54.0 run /scripts/virtual-threads.js
```

### Run B: Virtual threads enabled (`SPRING_THREADS_VIRTUAL_ENABLED=true`)

Restart the backend with the flag on and `-Djdk.tracePinnedThreads=short` enabled (D7), wait until healthy, then run k6:

```bash
SPRING_THREADS_VIRTUAL_ENABLED=true JAVA_TOOL_OPTIONS=-Djdk.tracePinnedThreads=short docker compose -f docker-compose.yml -f loadtest/docker-compose.loadtest.yml up -d backend
```

One-line k6 command (flag on):

```bash
docker run --rm --network devflow_default --user "$(id -u):$(id -g)" -v "$PWD/loadtest/k6:/scripts:ro" -v "$EVIDENCE:/evidence" -e WORKSPACE_ID -e TOKENS -e SUMMARY_OUT=/evidence/flag-on/summary.json grafana/k6:0.54.0 run /scripts/virtual-threads.js
```

After Run B finishes, check `docker compose logs backend | grep -i pinned` to confirm zero `io.devflow` pinning frames, and capture Grafana dashboard screenshots into `evidence/flag-off/` and `evidence/flag-on/`.

## 4. Script Configuration

| Variable | Default | Description |
|---|---|---|
| `BASE_URL` | `http://backend:8080` | Backend public API base URL |
| `MANAGEMENT_URL` | `http://backend:8081` | Backend internal actuator URL |
| `WORKSPACE_ID` | *(required)* | Target workspace UUID |
| `TOKENS` | *(required)* | Comma-separated bearer JWTs rotated across VUs |
| `TOKEN_1`, `TOKEN_2`, ... | — | Alternative per-user JWT variables (*at least one token required) |
| `SCENARIO` | `all` | `all`, `board_reads`, or `ai_load` |
| `BOARD_RATE` | `20` | Requests/sec for `board_reads` baseline |
| `BOARD_DURATION` | `60s` | Duration for `board_reads` baseline |
| `AI_VUS` | `300` | Concurrent VUs calling `POST /api/v1/ai/task-breakdown` |
| `AI_DURATION` | `60s` | Duration for the 300-VU AI load phase |
| `HEALTH_PROBE_RATE` | `2` | Requests/sec to `/actuator/health` during `ai_load` |
| `BOARD_PROBE_RATE` | `5` | Requests/sec to workspace boards during `ai_load` |
| `SUMMARY_OUT` | — | Optional file path inside the container to write JSON summary |

### Output Metrics

- `health_probe_duration`: `/actuator/health` latency while 300 AI requests are in flight
- `board_baseline_duration`: board listing latency during the `board_reads` baseline
- `board_probe_duration`: board listing latency during the 300-VU AI load
- `board_read_duration`: combined board listing latency across active scenarios
- `ai_breakdown_duration`: `POST /api/v1/ai/task-breakdown` latency (expect ~2 s + DB overhead)
- `http_req_failed` / `http_503_rate`: overall HTTP failure rate and 503 overload rejection rate
