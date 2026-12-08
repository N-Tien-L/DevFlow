# T-050 Virtual Threads Measurement Results

Measured on the same machine, Docker Compose stack, and backend image (PR 1 core changes present in both runs; `SPRING_THREADS_VIRTUAL_ENABLED` is the only variable changed).

## Test Configuration

- **Date:** 2026-12-08
- **Backend build:** Java 21 (`eclipse-temurin:21-jre`), Spring Boot 3.4.5, Tomcat 10.1.40, HikariCP (`DB_POOL_SIZE=20`, `DB_CONNECTION_TIMEOUT_MS=5000`)
- **AI Stub:** WireMock 3.13.0 (`--async-response-enabled=true --async-response-threads=400 --container-threads=400 --disable-http2-plain`), `fixedDelayMilliseconds=2000`, valid 3-subtask `TaskBreakdownProposal` JSON (`provider=openai`, `model=loadtest-stub-model`)
- **k6 Workload (`loadtest/k6/virtual-threads.js`, `grafana/k6:0.54.0`):**
  1. `board_reads`: `20 req/s` constant-arrival-rate `GET /api/v1/workspaces/{WORKSPACE_ID}/boards` for `60s` (baseline)
  2. `ai_breakdown`: `300 VUs` looping `POST /api/v1/ai/task-breakdown` for `60s`
  3. `board_probe`: `5 req/s` `GET /api/v1/workspaces/{WORKSPACE_ID}/boards` running in parallel during `ai_breakdown` (`56s`)
  4. `health_probe`: `2 req/s` `GET http://backend:8081/actuator/health` running in parallel during `ai_breakdown` (`56s`)
- **Pinning trace (flag-on run):** `JAVA_TOOL_OPTIONS="-Djdk.tracePinnedThreads=short"`

---

## Side-by-Side Comparison

| Metric | `SPRING_THREADS_VIRTUAL_ENABLED=false` | `SPRING_THREADS_VIRTUAL_ENABLED=true` | Difference |
|---|---:|---:|---|
| **Total requests (2 min)** | 7,694 (60.39 req/s) | 10,595 (83.94 req/s) | +37.7% throughput |
| **Checks passed / failed** | 7,694 / 0 | 10,595 / 0 | 100% pass in both |
| **Error rate (`http_req_failed`)** | 0.00% | 0.00% | 0% |
| **503 rate (`http_503_rate`)** | 0.00% | 0.00% | 0% |
| **`board_baseline_duration` (avg / p95 / p99)** | 3.74 ms / 6.67 ms / 8.58 ms | 4.33 ms / 7.36 ms / 9.88 ms | Equivalent baseline |
| **`board_probe_duration` under 300-VU AI load (avg / p95 / p99 / max)** | **1,082.67 ms / 1,812.91 ms / 1,849.81 ms / 1,883.33 ms** | **2.85 ms / 4.00 ms / 7.95 ms / 52.77 ms** | **-99.8% p95 (453x faster)** |
| **`ai_breakdown_duration` (avg / p50 / p95 / max)** | 2,992.78 ms / 2,327.18 ms / 3,806.67 ms / 4,160.61 ms | 2,022.81 ms / 2,004.24 ms / 2,062.03 ms / 2,608.46 ms | -45.8% p95 (no Tomcat queue) |
| **`health_probe_duration` on port 8081 (avg / p95 / max)** | 1.65 ms / 2.14 ms / 5.14 ms | 1.76 ms / 2.32 ms / 15.01 ms | Isolated on management port |
| **Peak live JVM threads (`jvm_threads_live_threads`)** | 280 | 134 | -52.1% platform threads |
| **Peak Hikari active (`hikaricp_connections_active`)** | 0 *(short queries between 15s scrapes)* | 0 *(short queries between 15s scrapes)* | Well below pool limit (20) |
| **Peak Hikari pending (`hikaricp_connections_pending`)** | 0 | 0 | Zero pool contention |
| **`devflow_http_database_busy_total`** | 0 | 0 | Zero 503 `DATABASE_BUSY` |
| **Virtual thread pinning events (`io.devflow` frames)** | N/A | **0** (0 total pinning events) | Verified clean |

---

## Analysis & Honest Conclusion

1. **Primary hypothesis confirmed:** With `SPRING_THREADS_VIRTUAL_ENABLED=false`, 300 concurrent slow AI requests (2 s WireMock delay) saturate Tomcat's default 200-thread pool. Unrelated board listing requests (`board_probe`) stall in Tomcat's accept/worker queue, jumping from **6.67 ms p95** (baseline) to **1,812.91 ms p95**, and AI calls themselves queue to **3,806.67 ms p95**. With `SPRING_THREADS_VIRTUAL_ENABLED=true`, all 300 AI VUs park on virtual threads while waiting for WireMock; `board_probe` stays at **4.00 ms p95** (indistinguishable from baseline), `ai_breakdown` completes right at the 2 s upstream latency (**2,062.03 ms p95**), and total throughput increases by **37.7%** while using **52% fewer live platform threads** (134 vs 280).
2. **Management port isolation (D10) works as designed:** `/actuator/health` stayed at ~2 ms p95 in both runs because port 8081 runs on its own embedded Tomcat server, unaffected by port 8080 saturation.
3. **Zero virtual-thread pinning:** Running the entire 10,595-request load test with `-Djdk.tracePinnedThreads=short` recorded **zero** pinning events (neither in `io.devflow` nor in third-party libraries), matching the JFR CI gate from PR 1.
4. **No pool-default changes needed:** Under 300 concurrent AI calls + parallel board reads, `hikaricp_connections_pending` stayed at `0` and `devflow_http_database_busy_total` stayed at `0` because outbound AI calls hold no database connection (D9). Keeping the current defaults (`DB_POOL_SIZE=20`, `DB_CONNECTION_TIMEOUT_MS=5000`) is supported by the data and fits within PostgreSQL's `max_connections=100` budget (2 staging instances × 20 = 40).

## Evidence Artifacts

- `evidence/flag-off/k6-stdout.txt`, `evidence/flag-off/prometheus-metrics.json`
- `evidence/flag-on/k6-stdout.txt`, `evidence/flag-on/k6-summary.json`, `evidence/flag-on/prometheus-metrics.json`, `evidence/flag-on/pinning-trace.txt`
