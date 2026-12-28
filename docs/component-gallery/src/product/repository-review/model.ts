/**
 * Batch 6 · GAP-038, GAP-039, GAP-040
 * Pure domain models & local fixture adapters matching origin/develop contracts.
 * No network calls, no secret persistence, no task assignee mutation.
 */

export type RepoRole = "OWNER" | "ADMIN" | "MEMBER";

export const REPOSITORY_PATTERN =
  /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?\/[A-Za-z0-9._-]{1,100}$/;

export const MAX_BATCH_TASK_IDS = 50;
export const CI_FAILURE_CLUSTER_MAX_PAGE = 10_000;

export function isManagerRole(role: RepoRole): boolean {
  return role === "OWNER" || role === "ADMIN";
}

export function isSafeHttpUrl(raw?: string | null): boolean {
  if (!raw || typeof raw !== "string") return false;
  const trimmed = raw.trim();
  if (!trimmed) return false;
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return false;
    if (parsed.username || parsed.password) return false;
    return true;
  } catch {
    return false;
  }
}

export interface BoardRef {
  id: string;
  workspaceId: string;
  name: string;
  archived?: boolean;
}

export interface RepositoryConnection {
  id: string;
  workspaceId: string;
  boardId: string;
  fullName: string; // owner/repo
  status: "ACTIVE" | "AWAITING_EVENTS" | "DISCONNECTED";
  webhookUrl: string;
  managed: boolean;
  secretVersion: number;
  previousSecretValidUntil: string | null;
  lastEventAt: string | null;
  /** Webhook deliveries with a bad signature in the recent window. */
  recentFailureCount: number;
  createdAt: string;
}

export interface SecretHandoff {
  repositoryId: string;
  fullName: string;
  webhookUrl: string;
  secret: string; // One-time display only; never persisted
  kind: "created" | "rotated";
  previousSecretValidUntil: string | null;
  issuedAt: string;
}

export interface RepoResult<T> {
  ok: true;
  data: T;
}

export interface RepoError {
  ok: false;
  code:
    | "WORKSPACE_ADMIN_REQUIRED"
    | "INVALID_REPOSITORY_NAME"
    | "REPOSITORY_ALREADY_CONNECTED"
    | "BOARD_NOT_FOUND"
    | "BOARD_ARCHIVED"
    | "REPOSITORY_NOT_FOUND"
    | "VALIDATION_FAILED"
    | "PROVIDER_UNAVAILABLE"
    | "CLUSTER_UNAVAILABLE"
    | "RATE_LIMITED";
  message: string;
}

export type Outcome<T> = RepoResult<T> | RepoError;

let fakeCounter = 1;
function makeFakeWebhookSecret(seed?: number): string {
  const n = seed ?? fakeCounter++;
  const tag = (n * 7919).toString(36).padStart(4, "0").slice(-4);
  // Clearly synthetic placeholder secret for local preview only.
  return `df_mock_whsec_v${n}_${tag}_demo_only`;
}

export function createInitialRepoState(): {
  boards: BoardRef[];
  connections: RepositoryConnection[];
} {
  return {
    boards: [
      { id: "platform", workspaceId: "devflow", name: "Platform" },
      { id: "growth", workspaceId: "devflow", name: "Growth" },
      { id: "legacy-ops", workspaceId: "devflow", name: "Legacy Ops", archived: true },
      { id: "acme-core", workspaceId: "acme", name: "Acme Core" },
    ],
    connections: [
      {
        id: "repo-web",
        workspaceId: "devflow",
        boardId: "platform",
        fullName: "devflow/web",
        status: "ACTIVE",
        webhookUrl: "https://hooks.devflow.example/webhooks/github/repo-web",
        managed: true,
        secretVersion: 1,
        previousSecretValidUntil: null,
        lastEventAt: "2026-12-22T09:42:00Z",
        recentFailureCount: 0,
        createdAt: "2026-11-10T08:00:00Z",
      },
      {
        id: "repo-api",
        workspaceId: "devflow",
        boardId: "platform",
        fullName: "devflow/api",
        status: "ACTIVE",
        webhookUrl: "https://hooks.devflow.example/webhooks/github/repo-api",
        managed: true,
        secretVersion: 2,
        previousSecretValidUntil: "2026-12-23T09:00:00Z",
        lastEventAt: "2026-12-22T09:15:00Z",
        recentFailureCount: 2,
        createdAt: "2026-11-12T08:00:00Z",
      },
      {
        id: "repo-acme-app",
        workspaceId: "acme",
        boardId: "acme-core",
        fullName: "acme/app",
        status: "AWAITING_EVENTS",
        webhookUrl: "https://hooks.devflow.example/webhooks/github/repo-acme-app",
        managed: true,
        secretVersion: 1,
        previousSecretValidUntil: null,
        lastEventAt: null,
        recentFailureCount: 0,
        createdAt: "2026-12-18T10:00:00Z",
      },
    ],
  };
}

export function listWorkspaceConnections(
  connections: RepositoryConnection[],
  workspaceId: string,
): RepositoryConnection[] {
  return connections.filter((c) => c.workspaceId === workspaceId);
}

export function listWorkspaceBoards(boards: BoardRef[], workspaceId: string): BoardRef[] {
  return boards.filter((b) => b.workspaceId === workspaceId);
}

export function registerRepository(
  state: { boards: BoardRef[]; connections: RepositoryConnection[] },
  input: {
    workspaceId: string;
    role: RepoRole;
    boardId: string;
    fullName: string;
    now?: string;
    secretSeed?: number;
  },
): Outcome<{ connection: RepositoryConnection; handoff: SecretHandoff; connections: RepositoryConnection[] }> {
  if (!isManagerRole(input.role)) {
    return {
      ok: false,
      code: "WORKSPACE_ADMIN_REQUIRED",
      message: "Only workspace owners and admins can connect repositories.",
    };
  }
  const normalized = input.fullName.trim();
  if (!REPOSITORY_PATTERN.test(normalized)) {
    return {
      ok: false,
      code: "INVALID_REPOSITORY_NAME",
      message: "Repository must match owner/repo format.",
    };
  }
  const board = state.boards.find(
    (b) => b.id === input.boardId && b.workspaceId === input.workspaceId,
  );
  if (!board) {
    return {
      ok: false,
      code: "BOARD_NOT_FOUND",
      message: "Selected board does not belong to this workspace.",
    };
  }
  if (board.archived) {
    return {
      ok: false,
      code: "BOARD_ARCHIVED",
      message: "Cannot connect a repository to an archived board.",
    };
  }
  const duplicate = state.connections.some(
    (c) =>
      c.workspaceId === input.workspaceId &&
      c.fullName.toLowerCase() === normalized.toLowerCase(),
  );
  if (duplicate) {
    return {
      ok: false,
      code: "REPOSITORY_ALREADY_CONNECTED",
      message: `${normalized} is already connected in this workspace.`,
    };
  }
  const id = `repo-${normalized.toLowerCase().replace(/[^a-z0-9]+/g, "-")}-${state.connections.length + 1}`;
  const now = input.now ?? new Date().toISOString();
  const webhookUrl = `https://hooks.devflow.example/webhooks/github/${id}`;
  const connection: RepositoryConnection = {
    id,
    workspaceId: input.workspaceId,
    boardId: board.id,
    fullName: normalized,
    status: "AWAITING_EVENTS",
    webhookUrl,
    managed: true,
    secretVersion: 1,
    previousSecretValidUntil: null,
    lastEventAt: null,
    recentFailureCount: 0,
    createdAt: now,
  };
  const handoff: SecretHandoff = {
    repositoryId: id,
    fullName: normalized,
    webhookUrl,
    secret: makeFakeWebhookSecret(input.secretSeed),
    kind: "created",
    previousSecretValidUntil: null,
    issuedAt: now,
  };
  return {
    ok: true,
    data: {
      connection,
      handoff,
      connections: [connection, ...state.connections],
    },
  };
}

export function rotateRepositorySecret(
  state: { boards: BoardRef[]; connections: RepositoryConnection[] },
  input: {
    workspaceId: string;
    role: RepoRole;
    repositoryId: string;
    now?: string;
    secretSeed?: number;
  },
): Outcome<{ connection: RepositoryConnection; handoff: SecretHandoff; connections: RepositoryConnection[] }> {
  if (!isManagerRole(input.role)) {
    return {
      ok: false,
      code: "WORKSPACE_ADMIN_REQUIRED",
      message: "Only workspace owners and admins can rotate webhook secrets.",
    };
  }
  const target = state.connections.find(
    (c) => c.id === input.repositoryId && c.workspaceId === input.workspaceId,
  );
  if (!target) {
    return {
      ok: false,
      code: "REPOSITORY_NOT_FOUND",
      message: "Repository not found in this workspace.",
    };
  }
  const board = state.boards.find(
    (b) => b.id === target.boardId && b.workspaceId === input.workspaceId,
  );
  if (board?.archived) {
    return {
      ok: false,
      code: "BOARD_ARCHIVED",
      message: "Cannot rotate webhook secret for an archived board.",
    };
  }
  const nowDate = input.now ? new Date(input.now) : new Date();
  const validUntil = new Date(nowDate.getTime() + 24 * 3600 * 1000).toISOString();
  const updated: RepositoryConnection = {
    ...target,
    secretVersion: target.secretVersion + 1,
    previousSecretValidUntil: validUntil,
  };
  const handoff: SecretHandoff = {
    repositoryId: updated.id,
    fullName: updated.fullName,
    webhookUrl: updated.webhookUrl,
    secret: makeFakeWebhookSecret(input.secretSeed ?? updated.secretVersion * 100 + 7),
    kind: "rotated",
    previousSecretValidUntil: validUntil,
    issuedAt: nowDate.toISOString(),
  };
  return {
    ok: true,
    data: {
      connection: updated,
      handoff,
      connections: state.connections.map((c) => (c.id === updated.id ? updated : c)),
    },
  };
}

// =============================================================================
// GAP-039 · Task Git/CI evidence
// =============================================================================

export type EvidenceProvenance = "provider_sample" | "simulated_run";
export type PullRequestStatus = "OPEN" | "DRAFT" | "MERGED" | "CLOSED";
export type CiStatus = "PASSED" | "FAILED" | "RUNNING" | "PENDING" | "NONE";
export type ReviewState = "APPROVED" | "CHANGES_REQUESTED" | "COMMENTED" | "PENDING";

export interface GitCommitItem {
  sha: string;
  repositoryId: string;
  repositoryName: string;
  message: string;
  author: string;
  committedAt: string;
  url: string;
  provenance: EvidenceProvenance;
}

export interface PrReviewItem {
  id: string;
  reviewer: string;
  state: ReviewState;
  submittedAt: string;
}

export interface PrCheckItem {
  id: string;
  name: string;
  status: CiStatus;
  headSha: string;
  attempt: number;
  url: string;
  completedAt: string | null;
  provenance: EvidenceProvenance;
}

export interface PullRequestItem {
  /** Composite identity so same PR number in different repos never collides. */
  prKey: string;
  prId: string;
  repositoryId: string;
  repositoryName: string;
  number: number;
  title: string;
  branch: string;
  baseBranch: string;
  author: string;
  status: PullRequestStatus;
  ciStatus: CiStatus;
  headSha: string;
  availableHeads: string[];
  url: string;
  updatedAt: string;
  stale: boolean;
  provenance: EvidenceProvenance;
  reviewsByHead: Record<string, PrReviewItem[]>;
  checksByHead: Record<string, PrCheckItem[]>;
}

export interface TaskGitSummary {
  taskId: string;
  workspaceId: string;
  openPrCount: number;
  totalPrCount: number;
  ciStatus: CiStatus;
  latestPrStatus: PullRequestStatus | null;
  stale: boolean;
  provenance: EvidenceProvenance;
}

export interface TaskGitActivity {
  taskId: string;
  workspaceId: string;
  commits: GitCommitItem[];
  commitsTotal: number;
  pullRequests: PullRequestItem[];
  pullRequestsTotal: number;
  ciRuns: PrCheckItem[];
  ciRunsTotal: number;
  stale: boolean;
  providerAvailability: "OK" | "DEGRADED" | "UNAVAILABLE";
}

export const sampleGitActivityByTask: Record<string, Omit<TaskGitActivity, "commitsTotal" | "pullRequestsTotal" | "ciRunsTotal">> = {
  "T-201": {
    taskId: "T-201",
    workspaceId: "devflow",
    stale: false,
    providerAvailability: "OK",
    commits: [
      {
        sha: "8c4a1de",
        repositoryId: "repo-web",
        repositoryName: "devflow/web",
        message: "fix(board): replay missed STOMP events after reconnect",
        author: "Xuan Le",
        committedAt: "2026-12-22T09:10:00Z",
        url: "https://github.com/devflow/web/commit/8c4a1de",
        provenance: "provider_sample",
      },
      {
        sha: "4b29f01",
        repositoryId: "repo-web",
        repositoryName: "devflow/web",
        message: "test(board): reproduce stale column state on reconnect",
        author: "Xuan Le",
        committedAt: "2026-12-22T08:40:00Z",
        url: "https://github.com/devflow/web/commit/4b29f01",
        provenance: "provider_sample",
      },
      {
        sha: "a91d20e",
        repositoryId: "repo-api",
        repositoryName: "devflow/api",
        message: "feat(presence): include sequence number in board snapshot",
        author: "Tien Lam",
        committedAt: "2026-12-21T17:20:00Z",
        url: "https://github.com/devflow/api/commit/a91d20e",
        provenance: "provider_sample",
      },
      {
        sha: "77e3c55",
        repositoryId: "repo-api",
        repositoryName: "devflow/api",
        message: "chore(sync): add correlation id to reconnect telemetry",
        author: "Tien Lam",
        committedAt: "2026-12-21T15:05:00Z",
        url: "javascript:alert(1)", // intentionally untrusted to verify UI blocking
        provenance: "provider_sample",
      },
    ],
    pullRequests: [
      {
        prKey: "repo-web#142",
        prId: "pr-web-142",
        repositoryId: "repo-web",
        repositoryName: "devflow/web",
        number: 142,
        title: "Resync board columns after STOMP reconnect",
        branch: "fix/board-sync-reconnect",
        baseBranch: "develop",
        author: "Xuan Le",
        status: "OPEN",
        ciStatus: "FAILED",
        headSha: "8c4a1de",
        availableHeads: ["8c4a1de", "4b29f01"],
        url: "https://github.com/devflow/web/pull/142",
        updatedAt: "2026-12-22T09:42:00Z",
        stale: false,
        provenance: "provider_sample",
        reviewsByHead: {
          "8c4a1de": [
            { id: "rev-1", reviewer: "Anh Ly", state: "CHANGES_REQUESTED", submittedAt: "2026-12-22T09:30:00Z" },
          ],
          "4b29f01": [
            { id: "rev-0", reviewer: "Tien Lam", state: "COMMENTED", submittedAt: "2026-12-22T08:55:00Z" },
          ],
        },
        checksByHead: {
          "8c4a1de": [
            {
              id: "chk-882",
              name: "ci/board-sync.test.ts",
              status: "FAILED",
              headSha: "8c4a1de",
              attempt: 2,
              url: "https://github.com/devflow/web/actions/runs/882",
              completedAt: "2026-12-22T09:42:00Z",
              provenance: "provider_sample",
            },
            {
              id: "chk-883",
              name: "ci/typecheck",
              status: "PASSED",
              headSha: "8c4a1de",
              attempt: 1,
              url: "https://github.com/devflow/web/actions/runs/883",
              completedAt: "2026-12-22T09:40:00Z",
              provenance: "provider_sample",
            },
          ],
          "4b29f01": [
            {
              id: "chk-874",
              name: "ci/board-sync.test.ts",
              status: "FAILED",
              headSha: "4b29f01",
              attempt: 1,
              url: "https://github.com/devflow/web/actions/runs/874",
              completedAt: "2026-12-22T08:48:00Z",
              provenance: "provider_sample",
            },
          ],
        },
      },
      {
        prKey: "repo-api#142",
        prId: "pr-api-142",
        repositoryId: "repo-api",
        repositoryName: "devflow/api",
        number: 142, // Same PR number, different repository!
        title: "Emit monotonic sequence in presence snapshot",
        branch: "feat/presence-seq",
        baseBranch: "develop",
        author: "Tien Lam",
        status: "OPEN",
        ciStatus: "PASSED",
        headSha: "a91d20e",
        availableHeads: ["a91d20e"],
        url: "https://github.com/devflow/api/pull/142",
        updatedAt: "2026-12-22T09:15:00Z",
        stale: true,
        provenance: "provider_sample",
        reviewsByHead: {
          "a91d20e": [
            { id: "rev-2", reviewer: "Xuan Le", state: "APPROVED", submittedAt: "2026-12-22T09:00:00Z" },
          ],
        },
        checksByHead: {
          "a91d20e": [
            {
              id: "chk-881",
              name: "ci/backend-test",
              status: "PASSED",
              headSha: "a91d20e",
              attempt: 1,
              url: "https://github.com/devflow/api/actions/runs/881",
              completedAt: "2026-12-22T09:12:00Z",
              provenance: "simulated_run",
            },
          ],
        },
      },
    ],
    ciRuns: [
      {
        id: "run-882",
        name: "CI #882 · devflow/web",
        status: "FAILED",
        headSha: "8c4a1de",
        attempt: 2,
        url: "https://github.com/devflow/web/actions/runs/882",
        completedAt: "2026-12-22T09:42:00Z",
        provenance: "provider_sample",
      },
      {
        id: "run-881",
        name: "CI #881 · devflow/api",
        status: "PASSED",
        headSha: "a91d20e",
        attempt: 1,
        url: "https://github.com/devflow/api/actions/runs/881",
        completedAt: "2026-12-22T09:12:00Z",
        provenance: "simulated_run",
      },
    ],
  },
};

export function getTaskSummariesBatch(
  workspaceId: string,
  rawTaskIds: string[],
): Outcome<TaskGitSummary[]> {
  const unique = Array.from(new Set(rawTaskIds.map((id) => id.trim()).filter(Boolean)));
  if (unique.length === 0 || unique.length > MAX_BATCH_TASK_IDS) {
    return {
      ok: false,
      code: "VALIDATION_FAILED",
      message: `taskIds must contain between 1 and ${MAX_BATCH_TASK_IDS} distinct IDs.`,
    };
  }
  const summaries: TaskGitSummary[] = unique.map((taskId) => {
    const entry = sampleGitActivityByTask[taskId];
    if (!entry || entry.workspaceId !== workspaceId) {
      return {
        taskId,
        workspaceId,
        openPrCount: 0,
        totalPrCount: 0,
        ciStatus: "NONE",
        latestPrStatus: null,
        stale: false,
        provenance: "provider_sample",
      };
    }
    const openPrCount = entry.pullRequests.filter((p) => p.status === "OPEN" || p.status === "DRAFT").length;
    const hasFailed = entry.pullRequests.some((p) => p.ciStatus === "FAILED");
    const hasRunning = entry.pullRequests.some((p) => p.ciStatus === "RUNNING");
    const hasPassed = entry.pullRequests.some((p) => p.ciStatus === "PASSED");
    const ciStatus: CiStatus = hasFailed ? "FAILED" : hasRunning ? "RUNNING" : hasPassed ? "PASSED" : "NONE";
    return {
      taskId,
      workspaceId,
      openPrCount,
      totalPrCount: entry.pullRequests.length,
      ciStatus,
      latestPrStatus: entry.pullRequests[0]?.status ?? null,
      stale: entry.stale || entry.pullRequests.some((p) => p.stale),
      provenance: entry.pullRequests.some((p) => p.provenance === "simulated_run") ? "simulated_run" : "provider_sample",
    };
  });
  return { ok: true, data: summaries };
}

export function getTaskGitActivity(
  workspaceId: string,
  taskId: string,
  options?: {
    commitsOffset?: number;
    commitsLimit?: number;
    prsOffset?: number;
    prsLimit?: number;
    ciRunsLimit?: number;
    simulateProviderDown?: boolean;
  },
): Outcome<TaskGitActivity> {
  if (options?.simulateProviderDown) {
    return {
      ok: false,
      code: "PROVIDER_UNAVAILABLE",
      message: "Git provider is temporarily unavailable. Please retry.",
    };
  }
  const commitsOffset = Math.max(0, options?.commitsOffset ?? 0);
  const commitsLimit = Math.min(50, Math.max(1, options?.commitsLimit ?? 2));
  const prsOffset = Math.max(0, options?.prsOffset ?? 0);
  const prsLimit = Math.min(50, Math.max(1, options?.prsLimit ?? 5));
  const ciRunsLimit = Math.min(20, Math.max(1, options?.ciRunsLimit ?? 10));

  const entry = sampleGitActivityByTask[taskId];
  if (!entry || entry.workspaceId !== workspaceId) {
    return {
      ok: true,
      data: {
        taskId,
        workspaceId,
        commits: [],
        commitsTotal: 0,
        pullRequests: [],
        pullRequestsTotal: 0,
        ciRuns: [],
        ciRunsTotal: 0,
        stale: false,
        providerAvailability: "OK",
      },
    };
  }
  return {
    ok: true,
    data: {
      ...entry,
      commits: entry.commits.slice(commitsOffset, commitsOffset + commitsLimit),
      commitsTotal: entry.commits.length,
      pullRequests: entry.pullRequests.slice(prsOffset, prsOffset + prsLimit),
      pullRequestsTotal: entry.pullRequests.length,
      ciRuns: entry.ciRuns.slice(0, ciRunsLimit),
      ciRunsTotal: entry.ciRuns.length,
    },
  };
}

/**
 * Guard against late-arriving check payloads from an older head SHA.
 * Returns null if the incoming response does not match the currently viewed headSha.
 */
export function applyHeadChecks<T extends { headSha: string }>(
  activeHeadSha: string,
  incoming: { headSha: string; checks: T[] },
): T[] | null {
  if (incoming.headSha !== activeHeadSha) return null;
  return incoming.checks.filter((c) => c.headSha === activeHeadSha);
}

// =============================================================================
// GAP-040 · CI Failure Clusters
// =============================================================================

export type CiFailureMatchMethod = "EXACT_SIGNATURE" | "EMBEDDING_SIMILARITY" | "LEXICAL_FALLBACK";

export interface CiFailureCluster {
  id: string;
  workspaceId: string;
  repositoryId: string;
  repositoryName: string;
  signature: string;
  title: string;
  count: number;
  method: CiFailureMatchMethod;
  similarity: number | null;
  fallbackReason: string | null;
  lastSeenAt: string;
  sampleLog: string;
  runIds: string[];
}

export interface CiFailureClusterPage {
  items: CiFailureCluster[];
  page: number;
  size: number;
  total: number;
  hasNext: boolean;
}

export interface CiFailureSubmission {
  failureId: string;
  clusterId: string;
  clientRequestId: string;
  status: "QUEUED" | "CLUSTERED";
  deduplicated: boolean;
  method: CiFailureMatchMethod;
  similarity: number | null;
}

export function createInitialClusters(): CiFailureCluster[] {
  return [
    {
      id: "clu-web-sync",
      workspaceId: "devflow",
      repositoryId: "repo-web",
      repositoryName: "devflow/web",
      signature: "board-sync.test.ts: expected progress received backlog",
      title: "Board reconnect leaves card in stale column",
      count: 4,
      method: "EXACT_SIGNATURE",
      similarity: 1,
      fallbackReason: null,
      lastSeenAt: "2026-12-22T09:42:00Z",
      sampleLog: "AssertionError: Expected 'progress', received 'backlog'",
      runIds: ["CI #882", "CI #874", "CI #861", "CI #850"],
    },
    {
      id: "clu-web-hydration",
      workspaceId: "devflow",
      repositoryId: "repo-web",
      repositoryName: "devflow/web",
      signature: "hydration-mismatch: theme-attr",
      title: "Theme attribute mismatch during initial render",
      count: 2,
      method: "EMBEDDING_SIMILARITY",
      similarity: 0.87,
      fallbackReason: null,
      lastSeenAt: "2026-12-21T18:10:00Z",
      sampleLog: "Warning: Prop `data-theme` did not match",
      runIds: ["CI #845", "CI #839"],
    },
    {
      id: "clu-web-timeout",
      workspaceId: "devflow",
      repositoryId: "repo-web",
      repositoryName: "devflow/web",
      signature: "playwright-timeout: locator '#board' visible",
      title: "Board container timeout under CI load",
      count: 3,
      method: "LEXICAL_FALLBACK",
      similarity: 0.62,
      fallbackReason: "Embedding provider unavailable; fell back to lexical token overlap.",
      lastSeenAt: "2026-12-20T14:22:00Z",
      sampleLog: "TimeoutError: waiting for locator('#board') to be visible",
      runIds: ["CI #822", "CI #819", "CI #803"],
    },
    {
      id: "clu-api-flyway",
      workspaceId: "devflow",
      repositoryId: "repo-api",
      repositoryName: "devflow/api",
      signature: "flyway-checksum-mismatch: V41",
      title: "Flyway migration checksum mismatch in CI DB",
      count: 2,
      method: "EXACT_SIGNATURE",
      similarity: 1,
      fallbackReason: null,
      lastSeenAt: "2026-12-22T07:50:00Z",
      sampleLog: "FlywayValidateException: Validate failed: Migration checksum mismatch",
      runIds: ["CI #879", "CI #864"],
    },
    {
      id: "clu-acme-build",
      workspaceId: "acme",
      repositoryId: "repo-acme-app",
      repositoryName: "acme/app",
      signature: "vite-oom: heap out of memory",
      title: "Frontend bundle OOM in runner",
      count: 1,
      method: "LEXICAL_FALLBACK",
      similarity: null,
      fallbackReason: "Insufficient historical failures for embedding clustering.",
      lastSeenAt: "2026-12-21T11:00:00Z",
      sampleLog: "FATAL ERROR: JavaScript heap out of memory",
      runIds: ["CI #102"],
    },
  ];
}

export function listFailureClusters(
  clusters: CiFailureCluster[],
  connections: RepositoryConnection[],
  input: {
    workspaceId: string;
    repositoryId: string;
    page?: number;
    size?: number;
  },
): Outcome<CiFailureClusterPage> {
  const repo = connections.find(
    (c) => c.id === input.repositoryId && c.workspaceId === input.workspaceId,
  );
  if (!repo) {
    return {
      ok: false,
      code: "REPOSITORY_NOT_FOUND",
      message: "Repository does not belong to the active workspace.",
    };
  }
  const page = Math.min(CI_FAILURE_CLUSTER_MAX_PAGE, Math.max(0, input.page ?? 0));
  const size = Math.min(20, Math.max(1, input.size ?? 2));
  const matching = clusters.filter(
    (c) => c.workspaceId === input.workspaceId && c.repositoryId === input.repositoryId,
  );
  const start = page * size;
  const items = matching.slice(start, start + size);
  return {
    ok: true,
    data: {
      items,
      page,
      size,
      total: matching.length,
      hasNext: start + size < matching.length && page + 1 < CI_FAILURE_CLUSTER_MAX_PAGE,
    },
  };
}

/** Failed runs a user can send for clustering; the server reads their logs. */
export const failedRuns = [
  { failureId: "fail-882", repositoryId: "repo-web", run: 882, attempt: 2, signature: "board-sync.test.ts: expected progress received backlog", log: "AssertionError: Expected 'progress', received 'backlog'" },
  { failureId: "fail-880", repositoryId: "repo-web", run: 880, attempt: 1, signature: "auth-session.spec.ts: refresh timeout", log: "TimeoutError: refresh request exceeded 5000 ms" },
  { failureId: "fail-879", repositoryId: "repo-api", run: 879, attempt: 1, signature: "flyway-checksum-mismatch: V41", log: "FlywayValidateException: Validate failed: Migration checksum mismatch" },
];

export function submitSampleFailure(
  clusters: CiFailureCluster[],
  connections: RepositoryConnection[],
  seenRequestIds: Set<string>,
  input: {
    workspaceId: string;
    repositoryId: string;
    signature: string;
    sampleLog: string;
    clientRequestId: string;
    simulateFallback?: boolean;
    now?: string;
  },
): Outcome<{ submission: CiFailureSubmission; clusters: CiFailureCluster[]; seenRequestIds: Set<string> }> {
  const repo = connections.find(
    (c) => c.id === input.repositoryId && c.workspaceId === input.workspaceId,
  );
  if (!repo) {
    return {
      ok: false,
      code: "REPOSITORY_NOT_FOUND",
      message: "Cannot submit failure for a repository outside the active workspace.",
    };
  }
  const sig = input.signature.trim();
  const log = input.sampleLog.trim();
  if (!sig || !log) {
    return {
      ok: false,
      code: "VALIDATION_FAILED",
      message: "Failure signature and sample log are required.",
    };
  }
  const reqId = input.clientRequestId.trim();
  if (reqId && seenRequestIds.has(reqId)) {
    const existing = clusters.find(
      (c) => c.workspaceId === input.workspaceId && c.repositoryId === input.repositoryId && c.signature === sig,
    );
    return {
      ok: true,
      data: {
        submission: {
          failureId: `fail-dup-${reqId}`,
          clusterId: existing?.id ?? "clu-existing",
          clientRequestId: reqId,
          status: "CLUSTERED",
          deduplicated: true,
          method: existing?.method ?? "EXACT_SIGNATURE",
          similarity: existing?.similarity ?? 1,
        },
        clusters,
        seenRequestIds,
      },
    };
  }
  const nextSeen = new Set(seenRequestIds);
  if (reqId) nextSeen.add(reqId);
  const now = input.now ?? new Date().toISOString();
  const exact = clusters.find(
    (c) =>
      c.workspaceId === input.workspaceId &&
      c.repositoryId === input.repositoryId &&
      c.signature.toLowerCase() === sig.toLowerCase(),
  );
  if (exact) {
    const updated: CiFailureCluster = {
      ...exact,
      count: exact.count + 1,
      lastSeenAt: now,
      runIds: [`SIM #${exact.count + 1}`, ...exact.runIds].slice(0, 6),
    };
    return {
      ok: true,
      data: {
        submission: {
          failureId: `fail-${Date.now()}`,
          clusterId: updated.id,
          clientRequestId: reqId,
          status: "CLUSTERED",
          deduplicated: false,
          method: input.simulateFallback ? "LEXICAL_FALLBACK" : "EXACT_SIGNATURE",
          similarity: input.simulateFallback ? 0.65 : 1,
        },
        clusters: clusters.map((c) => (c.id === updated.id ? updated : c)),
        seenRequestIds: nextSeen,
      },
    };
  }
  const method: CiFailureMatchMethod = input.simulateFallback ? "LEXICAL_FALLBACK" : "EMBEDDING_SIMILARITY";
  const created: CiFailureCluster = {
    id: `clu-${Date.now()}-${clusters.length + 1}`,
    workspaceId: input.workspaceId,
    repositoryId: input.repositoryId,
    repositoryName: repo.fullName,
    signature: sig,
    title: sig.slice(0, 80),
    count: 1,
    method,
    similarity: input.simulateFallback ? 0.58 : 0.91,
    fallbackReason: input.simulateFallback
      ? "Simulated embedding fallback: grouped by lexical tokens."
      : null,
    lastSeenAt: now,
    sampleLog: log.slice(0, 300),
    runIds: ["SIM #1"],
  };
  return {
    ok: true,
    data: {
      submission: {
        failureId: `fail-${created.id}`,
        clusterId: created.id,
        clientRequestId: reqId,
        status: "QUEUED",
        deduplicated: false,
        method,
        similarity: created.similarity,
      },
      clusters: [created, ...clusters],
      seenRequestIds: nextSeen,
    },
  };
}
