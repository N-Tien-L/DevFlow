import http from 'k6/http';
import { check, fail } from 'k6';
import { Trend, Rate } from 'k6/metrics';

/**
 * k6 load test for T-050 (virtual threads vs platform threads).
 *
 * Scenarios:
 * - board_reads : constant-arrival-rate baseline GET /api/v1/workspaces/{WORKSPACE_ID}/boards
 * - ai_load     : 300-VU POST /api/v1/ai/task-breakdown with parallel probes against
 *                 GET {MANAGEMENT_URL}/actuator/health and GET {BASE_URL}/api/v1/workspaces/{WORKSPACE_ID}/boards
 * - all         : board_reads baseline followed sequentially by ai_load
 *
 * Defaults target the Docker Compose internal network (`backend:8080` and `backend:8081`)
 * because management port 8081 is not published to the host (D10).
 */

const VALID_SCENARIOS = ['all', 'board_reads', 'ai_load'];

function trimTrailingSlash(value) {
  return String(value || '').replace(/\/+$/, '');
}

function parsePositiveInt(raw, fallback, name) {
  if (raw === undefined || raw === null || String(raw).trim() === '') {
    return fallback;
  }
  const parsed = Number.parseInt(String(raw).trim(), 10);
  if (!Number.isFinite(parsed) || parsed < 1) {
    throw new Error(`Invalid ${name}: "${raw}" (expected positive integer)`);
  }
  return parsed;
}

function parseDurationSeconds(raw, fallbackStr, name) {
  const value = (raw === undefined || raw === null || String(raw).trim() === '')
    ? fallbackStr
    : String(raw).trim();
  const match = /^(\d+(?:\.\d+)?)(ms|s|m|h)?$/.exec(value);
  if (!match) {
    throw new Error(`Invalid ${name}: "${value}" (expected k6 duration like 30s, 2m, 500ms)`);
  }
  const amount = Number.parseFloat(match[1]);
  const unit = match[2] || 's';
  const multipliers = { ms: 0.001, s: 1, m: 60, h: 3600 };
  const seconds = amount * multipliers[unit];
  if (!Number.isFinite(seconds) || seconds <= 0) {
    throw new Error(`Invalid ${name}: "${value}" (must be > 0)`);
  }
  return { raw: `${seconds}s`, seconds };
}

function collectTokens(env) {
  const collected = [];

  if (env.TOKENS && String(env.TOKENS).trim() !== '') {
    for (const part of String(env.TOKENS).split(',')) {
      const trimmed = part.trim();
      if (trimmed) {
        collected.push(trimmed);
      }
    }
  }

  const numberedKeys = Object.keys(env)
    .filter((key) => /^TOKEN_\d+$/.test(key))
    .sort((a, b) => Number.parseInt(a.slice(6), 10) - Number.parseInt(b.slice(6), 10));

  for (const key of numberedKeys) {
    const trimmed = String(env[key] || '').trim();
    if (trimmed) {
      collected.push(trimmed);
    }
  }

  if (collected.length === 0 && env.TOKEN && String(env.TOKEN).trim() !== '') {
    collected.push(String(env.TOKEN).trim());
  }

  return collected;
}

const BASE_URL = trimTrailingSlash(__ENV.BASE_URL || 'http://backend:8080');
const MANAGEMENT_URL = trimTrailingSlash(__ENV.MANAGEMENT_URL || 'http://backend:8081');
const WORKSPACE_ID = String(__ENV.WORKSPACE_ID || '').trim();
const SCENARIO = String(__ENV.SCENARIO || 'all').trim().toLowerCase();
const SUMMARY_OUT = String(__ENV.SUMMARY_OUT || '').trim();

if (!VALID_SCENARIOS.includes(SCENARIO)) {
  throw new Error(`Invalid SCENARIO "${SCENARIO}". Expected one of: ${VALID_SCENARIOS.join(', ')}`);
}

const TOKENS = collectTokens(__ENV);

const BOARD_RATE = parsePositiveInt(__ENV.BOARD_RATE, 20, 'BOARD_RATE');
const BOARD_DURATION_INFO = parseDurationSeconds(__ENV.BOARD_DURATION, '60s', 'BOARD_DURATION');
const BOARD_PRE_ALLOCATED_VUS = parsePositiveInt(__ENV.BOARD_PRE_ALLOCATED_VUS, 20, 'BOARD_PRE_ALLOCATED_VUS');
const BOARD_MAX_VUS = parsePositiveInt(__ENV.BOARD_MAX_VUS, 100, 'BOARD_MAX_VUS');

const AI_VUS = parsePositiveInt(__ENV.AI_VUS, 300, 'AI_VUS');
const AI_DURATION_INFO = parseDurationSeconds(__ENV.AI_DURATION, '60s', 'AI_DURATION');
const HEALTH_PROBE_RATE = parsePositiveInt(__ENV.HEALTH_PROBE_RATE, 2, 'HEALTH_PROBE_RATE');
const BOARD_PROBE_RATE = parsePositiveInt(__ENV.BOARD_PROBE_RATE, 5, 'BOARD_PROBE_RATE');

const AI_REQUEST_DESCRIPTION =
  'Break down a production sprint ticket for DevFlow Kanban board sync, CI failure triage, and observability metrics.';

const healthProbeDuration = new Trend('health_probe_duration', true);
const boardReadDuration = new Trend('board_read_duration', true);
const boardBaselineDuration = new Trend('board_baseline_duration', true);
const boardProbeDuration = new Trend('board_probe_duration', true);
const aiBreakdownDuration = new Trend('ai_breakdown_duration', true);
const http503Rate = new Rate('http_503_rate');

function buildScenarios() {
  const scenarios = {};

  if (SCENARIO === 'all' || SCENARIO === 'board_reads') {
    scenarios.board_reads = {
      executor: 'constant-arrival-rate',
      exec: 'boardReads',
      rate: BOARD_RATE,
      timeUnit: '1s',
      duration: BOARD_DURATION_INFO.raw,
      startTime: '0s',
      preAllocatedVUs: BOARD_PRE_ALLOCATED_VUS,
      maxVUs: BOARD_MAX_VUS,
      gracefulStop: '5s',
    };
  }

  if (SCENARIO === 'all' || SCENARIO === 'ai_load') {
    const aiStartSeconds = SCENARIO === 'all' ? BOARD_DURATION_INFO.seconds + 5 : 0;
    const probeLeadSeconds = AI_DURATION_INFO.seconds >= 10 ? 2 : 0;
    const probeDurationSeconds = AI_DURATION_INFO.seconds >= 10
      ? Math.max(1, AI_DURATION_INFO.seconds - 4)
      : AI_DURATION_INFO.seconds;

    scenarios.ai_breakdown = {
      executor: 'constant-vus',
      exec: 'aiBreakdown',
      vus: AI_VUS,
      duration: AI_DURATION_INFO.raw,
      startTime: `${aiStartSeconds}s`,
      gracefulStop: '30s',
    };

    scenarios.health_probe = {
      executor: 'constant-arrival-rate',
      exec: 'healthProbe',
      rate: HEALTH_PROBE_RATE,
      timeUnit: '1s',
      duration: `${probeDurationSeconds}s`,
      startTime: `${aiStartSeconds + probeLeadSeconds}s`,
      preAllocatedVUs: Math.max(5, HEALTH_PROBE_RATE * 2),
      maxVUs: Math.max(20, HEALTH_PROBE_RATE * 10),
      gracefulStop: '5s',
    };

    scenarios.board_probe = {
      executor: 'constant-arrival-rate',
      exec: 'boardProbe',
      rate: BOARD_PROBE_RATE,
      timeUnit: '1s',
      duration: `${probeDurationSeconds}s`,
      startTime: `${aiStartSeconds + probeLeadSeconds}s`,
      preAllocatedVUs: Math.max(10, BOARD_PROBE_RATE * 2),
      maxVUs: Math.max(50, BOARD_PROBE_RATE * 10),
      gracefulStop: '5s',
    };
  }

  return scenarios;
}

export const options = {
  scenarios: buildScenarios(),
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  discardResponseBodies: true,
};

export function setup() {
  if (!WORKSPACE_ID) {
    fail('WORKSPACE_ID environment variable is required.');
  }
  if (TOKENS.length === 0) {
    fail('At least one JWT is required via TOKENS (comma-separated) or TOKEN_1, TOKEN_2, ...');
  }
  return {
    workspaceId: WORKSPACE_ID,
    tokenCount: TOKENS.length,
  };
}

function selectToken() {
  const index = Math.max(0, __VU - 1) % TOKENS.length;
  return TOKENS[index];
}

function executeBoardRead(phase) {
  const token = selectToken();
  const url = `${BASE_URL}/api/v1/workspaces/${WORKSPACE_ID}/boards`;
  const res = http.get(url, {
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
    tags: { endpoint: 'board_list', phase },
    timeout: '15s',
  });

  boardReadDuration.add(res.timings.duration, { phase });
  if (phase === 'baseline') {
    boardBaselineDuration.add(res.timings.duration);
  } else {
    boardProbeDuration.add(res.timings.duration);
  }
  http503Rate.add(res.status === 503);

  check(res, {
    'board list status is 200': (r) => r.status === 200,
  });
}

export function boardReads() {
  executeBoardRead('baseline');
}

export function boardProbe() {
  executeBoardRead('under_ai_load');
}

export function aiBreakdown() {
  const token = selectToken();
  const url = `${BASE_URL}/api/v1/ai/task-breakdown`;
  const payload = JSON.stringify({
    workspaceId: WORKSPACE_ID,
    description: AI_REQUEST_DESCRIPTION,
  });

  const res = http.post(url, payload, {
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
      Accept: 'application/json',
    },
    tags: { endpoint: 'ai_task_breakdown' },
    timeout: '30s',
  });

  aiBreakdownDuration.add(res.timings.duration);
  http503Rate.add(res.status === 503);

  check(res, {
    'ai breakdown status is 200': (r) => r.status === 200,
  });
}

export function healthProbe() {
  const url = `${MANAGEMENT_URL}/actuator/health`;
  const res = http.get(url, {
    headers: {
      Accept: 'application/json',
    },
    tags: { endpoint: 'actuator_health' },
    timeout: '10s',
  });

  healthProbeDuration.add(res.timings.duration);
  http503Rate.add(res.status === 503);

  check(res, {
    'health probe status is 200': (r) => r.status === 200,
  });
}

function roundMs(value) {
  return typeof value === 'number' && Number.isFinite(value)
    ? Number(value.toFixed(2))
    : null;
}

function extractTrendStats(metric) {
  if (!metric || !metric.values) {
    return null;
  }
  const v = metric.values;
  return {
    avgMs: roundMs(v.avg),
    minMs: roundMs(v.min),
    p50Ms: roundMs(v.med),
    p90Ms: roundMs(v['p(90)']),
    p95Ms: roundMs(v['p(95)']),
    p99Ms: roundMs(v['p(99)']),
    maxMs: roundMs(v.max),
  };
}

function formatPct(rate) {
  if (typeof rate !== 'number' || !Number.isFinite(rate)) {
    return '0.00%';
  }
  return `${(rate * 100).toFixed(2)}%`;
}

function formatTrendLine(label, stats) {
  if (!stats) {
    return `  ${label.padEnd(25)} n/a`;
  }
  const fmt = (n) => (n === null ? 'n/a' : `${n.toFixed(2)}ms`).padStart(10);
  return `  ${label.padEnd(25)} avg=${fmt(stats.avgMs)}  p50=${fmt(stats.p50Ms)}  p95=${fmt(stats.p95Ms)}  p99=${fmt(stats.p99Ms)}  max=${fmt(stats.maxMs)}`;
}

export function handleSummary(data) {
  const metrics = data.metrics || {};

  const totalRequests = metrics.http_reqs && metrics.http_reqs.values
    ? metrics.http_reqs.values.count
    : 0;
  const requestsPerSec = metrics.http_reqs && metrics.http_reqs.values
    ? roundMs(metrics.http_reqs.values.rate)
    : 0;
  const errorRate = metrics.http_req_failed && metrics.http_req_failed.values
    ? metrics.http_req_failed.values.rate
    : 0;
  const rate503 = metrics.http_503_rate && metrics.http_503_rate.values
    ? metrics.http_503_rate.values.rate
    : 0;
  const checkPasses = metrics.checks && metrics.checks.values ? metrics.checks.values.passes : 0;
  const checkFails = metrics.checks && metrics.checks.values ? metrics.checks.values.fails : 0;

  const healthStats = extractTrendStats(metrics.health_probe_duration);
  const boardAllStats = extractTrendStats(metrics.board_read_duration);
  const boardBaseStats = extractTrendStats(metrics.board_baseline_duration);
  const boardProbeStats = extractTrendStats(metrics.board_probe_duration);
  const aiStats = extractTrendStats(metrics.ai_breakdown_duration);

  const jsonReport = {
    meta: {
      timestamp: new Date().toISOString(),
      scenario: SCENARIO,
      baseUrl: BASE_URL,
      managementUrl: MANAGEMENT_URL,
      boardRate: BOARD_RATE,
      boardDuration: BOARD_DURATION_INFO.raw,
      aiVus: AI_VUS,
      aiDuration: AI_DURATION_INFO.raw,
      healthProbeRate: HEALTH_PROBE_RATE,
      boardProbeRate: BOARD_PROBE_RATE,
      tokenCount: TOKENS.length,
    },
    summary: {
      totalRequests,
      requestsPerSec,
      errorRate,
      http503Rate: rate503,
      checks: {
        passes: checkPasses,
        fails: checkFails,
      },
      healthProbeDuration: healthStats,
      boardReadDuration: boardAllStats,
      boardBaselineDuration: boardBaseStats,
      boardProbeDuration: boardProbeStats,
      aiBreakdownDuration: aiStats,
    },
    metrics,
  };

  const lines = [
    '',
    '=== DevFlow T-050 Virtual Threads Load Test Summary ===',
    `Scenario       : ${SCENARIO}`,
    `Targets        : BASE_URL=${BASE_URL}  MANAGEMENT_URL=${MANAGEMENT_URL}`,
    `Workload       : board_reads=${BOARD_RATE} req/s (${BOARD_DURATION_INFO.raw}), ai_breakdown=${AI_VUS} VUs (${AI_DURATION_INFO.raw})`,
    `Requests       : total=${totalRequests} (${requestsPerSec}/s)  checks=${checkPasses} passed / ${checkFails} failed`,
    `Error rates    : http_req_failed=${formatPct(errorRate)}  http_503_rate=${formatPct(rate503)}`,
    'Latencies:',
    formatTrendLine('health_probe_duration', healthStats),
    formatTrendLine('board_read_duration', boardAllStats),
    formatTrendLine('board_baseline_duration', boardBaseStats),
    formatTrendLine('board_probe_duration', boardProbeStats),
    formatTrendLine('ai_breakdown_duration', aiStats),
    '=======================================================',
    '',
  ];

  const outputs = {
    stdout: lines.join('\n'),
  };

  if (SUMMARY_OUT) {
    outputs[SUMMARY_OUT] = JSON.stringify(jsonReport, null, 2);
  }

  return outputs;
}
