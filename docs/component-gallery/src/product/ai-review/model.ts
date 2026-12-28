export type AiRole = "OWNER" | "ADMIN" | "MEMBER";

export type Result<T> =
  | { ok: true; data: T }
  | { ok: false; code: string; message: string; retryable: boolean };

// Deterministic UUIDs for mock MCP handoff & contract fidelity (never real user/prod IDs).
export const WORKSPACE_UUIDS: Record<string, string> = {
  devflow: "11111111-1111-4111-8111-111111111111",
  acme: "22222222-2222-4222-8222-222222222222",
};

export const TASK_UUIDS: Record<string, string> = {
  "T-201": "a0000000-0000-4000-8000-000000000201",
  "T-202": "a0000000-0000-4000-8000-000000000202",
  "T-203": "a0000000-0000-4000-8000-000000000203",
  "T-204": "a0000000-0000-4000-8000-000000000204",
  "T-205": "a0000000-0000-4000-8000-000000000205",
};

export function resolveWorkspaceUuid(workspaceId: string): string {
  return WORKSPACE_UUIDS[workspaceId] ?? "00000000-0000-4000-8000-000000000001";
}

export function resolveTaskUuid(taskId: string): string {
  if (/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(taskId)) {
    return taskId;
  }
  const suffix = taskId.replace(/[^0-9]/g, "").padStart(12, "0").slice(-12);
  return TASK_UUIDS[taskId] ?? `a0000000-0000-4000-8000-${suffix}`;
}

// ---------------------------------------------------------------------------
// GAP-042 · CI Source Provenance (strictly separates provider evidence vs simulated run)
// ---------------------------------------------------------------------------

export type CiEvidenceSource = "provider_sample" | "simulated_run";
export type CiRunState = "PENDING" | "RUNNING" | "FAILED" | "PASSED" | "MISSING_LOG";

export interface CiEvidenceRecord {
  id: string;
  repositoryId: string;
  repository: string;
  prNumber: number;
  headSha: string;
  runId: string;
  attempt: number;
  status: CiRunState;
  source: CiEvidenceSource;
  logAvailable: boolean;
  updatedAt: string;
  attributionNote: string; // GAP-041: attribution only, never implies failure ownership
}

export const INITIAL_CI_EVIDENCE: CiEvidenceRecord[] = [
  {
    id: "ev-web-142-r882-a1",
    repositoryId: "repo-web",
    repository: "devflow/web",
    prNumber: 142,
    headSha: "7f4a21c",
    runId: "882",
    attempt: 1,
    status: "FAILED",
    source: "provider_sample",
    logAvailable: true,
    updatedAt: "2026-12-22T09:10:00Z",
    attributionNote: "Commit author: Xuan Le",
  },
  {
    id: "ev-web-142-r882-a2",
    repositoryId: "repo-web",
    repository: "devflow/web",
    prNumber: 142,
    headSha: "9c8b44e",
    runId: "883",
    attempt: 2,
    status: "PENDING",
    source: "provider_sample",
    logAvailable: false,
    updatedAt: "2026-12-22T09:42:00Z",
    attributionNote: "PR author: Xuan Le",
  },
  {
    id: "ev-api-142-r910-a1",
    repositoryId: "repo-api",
    repository: "devflow/api",
    prNumber: 142,
    headSha: "3a1d99f",
    runId: "910",
    attempt: 1,
    status: "MISSING_LOG",
    source: "provider_sample",
    logAvailable: false,
    updatedAt: "2026-12-22T09:15:00Z",
    attributionNote: "Commit author: Anh Ly",
  },
];

export function prIdentityKey(record: Pick<CiEvidenceRecord, "repositoryId" | "prNumber">): string {
  return `${record.repositoryId}#${record.prNumber}`;
}

export function applyWebhookEvidenceEvent(
  current: CiEvidenceRecord,
  incoming: {
    repositoryId: string;
    prNumber: number;
    headSha: string;
    runId: string;
    attempt: number;
    status: CiRunState;
    source: CiEvidenceSource;
    logAvailable: boolean;
    updatedAt: string;
    clientOverride?: boolean;
  },
): { record: CiEvidenceRecord; accepted: boolean; reason: string } {
  // Never allow client-side override to mark provider evidence as PASSED.
  if (incoming.clientOverride && current.source === "provider_sample") {
    return {
      record: current,
      accepted: false,
      reason: "CLIENT_OVERRIDE_BLOCKED: Provider status cannot be promoted to PASSED by client.",
    };
  }
  if (prIdentityKey(current) !== prIdentityKey(incoming)) {
    return {
      record: current,
      accepted: false,
      reason: `SCOPE_MISMATCH: Ignored event for ${prIdentityKey(incoming)} (expected ${prIdentityKey(current)}).`,
    };
  }
  // Drop late webhook from an older attempt or older timestamp on the same head.
  if (incoming.attempt < current.attempt && incoming.headSha === current.headSha) {
    return {
      record: current,
      accepted: false,
      reason: `LATE_WEBHOOK_DROPPED: Ignored attempt #${incoming.attempt} older than #${current.attempt}.`,
    };
  }
  if (
    incoming.headSha === current.headSha &&
    incoming.attempt === current.attempt &&
    incoming.updatedAt < current.updatedAt
  ) {
    return {
      record: current,
      accepted: false,
      reason: `LATE_WEBHOOK_DROPPED: Ignored stale timestamp ${incoming.updatedAt}.`,
    };
  }
  return {
    record: {
      ...current,
      headSha: incoming.headSha,
      runId: incoming.runId,
      attempt: incoming.attempt,
      status: incoming.status,
      source: incoming.source,
      logAvailable: incoming.logAvailable,
      updatedAt: incoming.updatedAt,
    },
    accepted: true,
    reason:
      incoming.headSha !== current.headSha
        ? `NEW_HEAD_ACCEPTED: Updated to head ${incoming.headSha} (attempt #${incoming.attempt}).`
        : `WEBHOOK_ACCEPTED: Updated run #${incoming.runId} attempt #${incoming.attempt}.`,
  };
}

// ---------------------------------------------------------------------------
// GAP-043 · Task Summary (mirrors TaskSummaryController / TaskSummarySection)
// ---------------------------------------------------------------------------

export const TASK_SUMMARY_MAX_OVERVIEW_LENGTH = 600;
export const TASK_SUMMARY_MAX_ITEMS_PER_SECTION = 6;
export const TASK_SUMMARY_MAX_ITEM_LENGTH = 240;

export interface TaskSummaryGitContext {
  branch?: string;
  prNumber?: number;
  ciStatus?: CiRunState;
  degraded?: boolean;
  warning?: string;
}

export interface TaskSummaryProposal {
  taskId: string;
  overview: string;
  decisions: string[];
  openQuestions: string[];
  nextActions: string[];
  gitContext: TaskSummaryGitContext;
  generatedAt: string;
  sourceLabel: "thread+git" | "thread-only";
}

export function generateTaskSummary(input: {
  workspaceId: string;
  taskId: string;
  taskTitle: string;
  commentCount: number;
  boardArchived?: boolean;
  accessDenied?: boolean;
  simulateGitError?: boolean;
  simulateTimeout?: boolean;
}): Result<TaskSummaryProposal> {
  if (input.accessDenied) {
    return {
      ok: false,
      code: "WORKSPACE_ACCESS_DENIED",
      message: "Bạn không còn quyền truy cập công việc hoặc workspace này.",
      retryable: false,
    };
  }
  if (input.boardArchived) {
    return {
      ok: false,
      code: "TASK_ARCHIVED",
      message: "Công việc hoặc board đã lưu trữ nên không thể tóm tắt.",
      retryable: false,
    };
  }
  if (input.simulateTimeout) {
    return {
      ok: false,
      code: "TIMEOUT",
      message: "Yêu cầu quá thời gian chờ. Chưa có dữ liệu nào bị ghi, bạn có thể thử lại.",
      retryable: true,
    };
  }
  const hasGit = !input.simulateGitError && (input.taskId === "T-201" || input.taskId === "T-202");
  if (input.commentCount <= 0 && !hasGit) {
    return {
      ok: false,
      code: "AI_SUMMARY_NO_INPUT",
      message: "Công việc chưa có bình luận và chưa có ngữ cảnh Git/CI để tóm tắt.",
      retryable: false,
    };
  }

  return {
    ok: true,
    data: {
      taskId: input.taskId,
      overview: hasGit
        ? `Tóm tắt ${input.taskId} (${input.taskTitle}) từ ${input.commentCount} bình luận và ngữ cảnh PR #142.`
        : `Tóm tắt ${input.taskId} (${input.taskTitle}) từ ${input.commentCount} bình luận (không có ngữ cảnh Git/CI).`,
      decisions: [
        "Giữ Task Detail chỉ đọc, gom toàn bộ chỉnh sửa vào modal Cấu hình.",
        "Không tự ghi thay đổi vào task khi chưa xác nhận.",
      ],
      openQuestions: hasGit
        ? ["Xác nhận log CI lần chạy mới trước khi merge PR #142."]
        : ["Chờ đồng bộ lại ngữ cảnh Git/CI cho task này."],
      nextActions: [
        "Rà soát lại mục kiểm tra đã lưu sau khi đóng/mở task.",
        "Phân biệt rõ tóm tắt thảo luận với phân tích lỗi CI.",
      ],
      gitContext: input.simulateGitError
        ? {
            degraded: true,
            warning: "Không tải được ngữ cảnh Git/CI; bản tóm tắt chỉ dùng bình luận.",
          }
        : hasGit
          ? { branch: "feat/webhook-retry", prNumber: 142, ciStatus: "FAILED" }
          : { degraded: true, warning: "Không có liên kết Git/CI." },
      generatedAt: new Date().toISOString(),
      sourceLabel: hasGit ? "thread+git" : "thread-only",
    },
  };
}

// ---------------------------------------------------------------------------
// GAP-044 · AI Board Draft (mirrors BoardDraftController / AiBoardDraftModal)
// ---------------------------------------------------------------------------

export const BOARD_DRAFT_COLUMN_CATEGORIES = ["TODO", "IN_PROGRESS", "IN_REVIEW", "DONE"] as const;
export type BoardDraftColumnCategory = (typeof BOARD_DRAFT_COLUMN_CATEGORIES)[number];

export const BOARD_DRAFT_MIN_COLUMNS = 2;
export const BOARD_DRAFT_MAX_COLUMNS = 6;
export const BOARD_DRAFT_MIN_TASKS = 1;
export const BOARD_DRAFT_MAX_TASKS = 12;
export const BOARD_DRAFT_MAX_DESCRIPTION_LENGTH = 4_000;
export const BOARD_DRAFT_MAX_BOARD_NAME_LENGTH = 100;
export const BOARD_DRAFT_MAX_COLUMN_NAME_LENGTH = 100;
export const BOARD_DRAFT_MAX_TASK_TITLE_LENGTH = 200;
export const BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH = 1_000;

export interface BoardDraftColumn {
  name: string;
  statusCategory: BoardDraftColumnCategory;
}

export interface BoardDraftTask {
  columnIndex: number;
  title: string;
  description: string;
}

export interface BoardDraftProposal {
  workspaceId: string;
  sourceDescriptionSummary: string;
  boardName: string;
  columns: BoardDraftColumn[];
  tasks: BoardDraftTask[];
}

export interface CreatedDraftBoard {
  id: string;
  workspaceId: string;
  name: string;
  columns: BoardDraftColumn[];
  tasks: BoardDraftTask[];
  idempotencyKey: string;
  createdAt: string;
}

export function proposeBoardDraft(input: {
  workspaceId: string;
  role: AiRole;
  description: string;
  simulateSchemaError?: boolean;
  simulateTimeout?: boolean;
}): Result<BoardDraftProposal> {
  const desc = input.description.trim();
  if (!desc) {
    return {
      ok: false,
      code: "VALIDATION_FAILED",
      message: "Nhập mô tả để tạo bản nháp board.",
      retryable: false,
    };
  }
  if (desc.length > BOARD_DRAFT_MAX_DESCRIPTION_LENGTH) {
    return {
      ok: false,
      code: "VALIDATION_FAILED",
      message: `Mô tả vượt quá ${BOARD_DRAFT_MAX_DESCRIPTION_LENGTH} ký tự.`,
      retryable: false,
    };
  }
  if (input.simulateTimeout) {
    return {
      ok: false,
      code: "TIMEOUT",
      message: "Hết thời gian chờ khi sinh bản nháp. Chưa có board nào được tạo.",
      retryable: true,
    };
  }
  if (input.simulateSchemaError) {
    return {
      ok: false,
      code: "AI_SCHEMA_INVALID",
      message: "Dữ liệu bản nháp AI trả về không hợp lệ (sai schema). Đã chặn lưu.",
      retryable: true,
    };
  }
  return {
    ok: true,
    data: {
      workspaceId: input.workspaceId,
      sourceDescriptionSummary: desc.slice(0, 120),
      boardName: desc.length > 36 ? desc.slice(0, 36).trim() : desc,
      columns: [
        { name: "Backlog", statusCategory: "TODO" },
        { name: "In progress", statusCategory: "IN_PROGRESS" },
        { name: "In review", statusCategory: "IN_REVIEW" },
        { name: "Done", statusCategory: "DONE" },
      ],
      tasks: [
        {
          columnIndex: 0,
          title: "Xác nhận phạm vi và contract dữ liệu",
          description: "Đối chiếu với origin/develop trước khi triển khai.",
        },
        {
          columnIndex: 1,
          title: "Dựng giao diện và kiểm tra quyền",
          description: "Áp đúng phân quyền OWNER/ADMIN/MEMBER.",
        },
        {
          columnIndex: 2,
          title: "Kiểm thử tích hợp và responsive",
          description: "Chạy kiểm tra desktop 1440×900 và mobile 390×844.",
        },
      ],
    },
  };
}

export function validateBoardDraft(draft: BoardDraftProposal): Result<BoardDraftProposal> {
  if (!draft.boardName.trim() || draft.boardName.trim().length > BOARD_DRAFT_MAX_BOARD_NAME_LENGTH) {
    return {
      ok: false,
      code: "VALIDATION_FAILED",
      message: "Tên board phải từ 1 đến 100 ký tự.",
      retryable: false,
    };
  }
  if (draft.columns.length < BOARD_DRAFT_MIN_COLUMNS || draft.columns.length > BOARD_DRAFT_MAX_COLUMNS) {
    return {
      ok: false,
      code: "AI_SCHEMA_INVALID",
      message: `Số cột phải từ ${BOARD_DRAFT_MIN_COLUMNS} đến ${BOARD_DRAFT_MAX_COLUMNS}.`,
      retryable: false,
    };
  }
  if (draft.tasks.length < BOARD_DRAFT_MIN_TASKS || draft.tasks.length > BOARD_DRAFT_MAX_TASKS) {
    return {
      ok: false,
      code: "AI_SCHEMA_INVALID",
      message: `Số công việc phải từ ${BOARD_DRAFT_MIN_TASKS} đến ${BOARD_DRAFT_MAX_TASKS}.`,
      retryable: false,
    };
  }
  for (const t of draft.tasks) {
    if (!t.title.trim()) {
      return {
        ok: false,
        code: "VALIDATION_FAILED",
        message: "Tiêu đề công việc trong bản nháp không được để trống.",
        retryable: false,
      };
    }
    if (t.title.trim().length > BOARD_DRAFT_MAX_TASK_TITLE_LENGTH || t.description.length > BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH) {
      return {
        ok: false,
        code: "VALIDATION_FAILED",
        message: `Tiêu đề tối đa ${BOARD_DRAFT_MAX_TASK_TITLE_LENGTH} ký tự, mô tả tối đa ${BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH} ký tự.`,
        retryable: false,
      };
    }
    if (t.columnIndex < 0 || t.columnIndex >= draft.columns.length) {
      return {
        ok: false,
        code: "AI_SCHEMA_INVALID",
        message: "Công việc trỏ đến cột không tồn tại.",
        retryable: false,
      };
    }
  }
  return { ok: true, data: draft };
}

const createdDraftsByKey = new Map<string, CreatedDraftBoard>();

export function confirmCreateBoardFromDraft(input: {
  activeWorkspaceId: string;
  draft: BoardDraftProposal;
  role: AiRole;
  idempotencyKey: string;
}): Result<{ board: CreatedDraftBoard; deduplicated: boolean }> {
  if (input.activeWorkspaceId !== input.draft.workspaceId) {
    return {
      ok: false,
      code: "WORKSPACE_MISMATCH",
      message: "Workspace đã thay đổi. Đã hủy tạo board để tránh lưu nhầm phạm vi.",
      retryable: false,
    };
  }
  const existing = createdDraftsByKey.get(input.idempotencyKey);
  if (existing) {
    return { ok: true, data: { board: existing, deduplicated: true } };
  }
  const valid = validateBoardDraft(input.draft);
  if (!valid.ok) return valid;

  const board: CreatedDraftBoard = {
    id: `draft-${input.idempotencyKey.slice(0, 8)}`,
    workspaceId: input.draft.workspaceId,
    name: input.draft.boardName.trim(),
    columns: input.draft.columns.map((c) => ({ ...c })),
    tasks: input.draft.tasks.map((t) => ({ ...t })),
    idempotencyKey: input.idempotencyKey,
    createdAt: new Date().toISOString(),
  };
  createdDraftsByKey.set(input.idempotencyKey, board);
  return { ok: true, data: { board, deduplicated: false } };
}

export function resetDraftBoardStore() {
  createdDraftsByKey.clear();
}

// ---------------------------------------------------------------------------
// GAP-045 · Suggested Fix & Partial Checklist Proposal (mirrors TaskAiFixSection / aiFixCommand.ts)
// ---------------------------------------------------------------------------

export type SuggestedFixConfidence = "LOW" | "MEDIUM" | "HIGH";
export type EmptyFixReason = "no-link" | "processing" | "summarizing" | "terminal" | "denied" | "expired";

export interface SuggestedFix {
  taskId: string;
  attempt: number;
  runId: string;
  summary: string;
  steps: string[];
  diff: string | null;
  caveats: string[];
  confidence: SuggestedFixConfidence;
}

export interface AiChecklistSuggestionItem {
  id: string;
  title: string;
}

export function buildMcpCommand(workspaceId: string, taskId: string): string {
  return `lookupTaskFailure(workspaceId="${resolveWorkspaceUuid(workspaceId)}", taskId="${resolveTaskUuid(taskId)}")`;
}

function longestBacktickRun(text: string): number {
  let longest = 0;
  for (const match of text.matchAll(/`+/g)) longest = Math.max(longest, match[0].length);
  return longest;
}

export function formatRemediationMarkdown(fix: SuggestedFix): string {
  const sections: string[] = ["## Gợi ý sửa lỗi CI", "", fix.summary, "", "### Các bước", ""];
  fix.steps.forEach((step, index) => sections.push(`${index + 1}. ${step}`));

  if (fix.diff !== null && fix.diff.trim().length > 0) {
    const diff = fix.diff.replace(/\n$/, "");
    const fence = "`".repeat(Math.max(3, longestBacktickRun(diff) + 1));
    sections.push("", "### Bản vá đề xuất", "", `${fence}diff`, diff, fence);
  }

  if (fix.caveats.length > 0) {
    sections.push("", "### Lưu ý", "");
    fix.caveats.forEach((caveat) => sections.push(`- ${caveat}`));
  }

  return sections.join("\n");
}

export function requestSuggestedFixSample(input: {
  taskId: string;
  attempt: number;
  mode: "normal" | "null-diff" | "no-link" | "processing" | "summarizing" | "terminal" | "denied" | "expired";
}): Result<SuggestedFix> {
  if (input.mode === "denied") {
    return {
      ok: false,
      code: "WORKSPACE_ACCESS_DENIED",
      message: "Bạn không có quyền đọc log hoặc đề xuất sửa cho lần chạy này.",
      retryable: false,
    };
  }
  if (input.mode === "expired") {
    return {
      ok: false,
      code: "CI_SUMMARY_EXPIRED",
      message: "Bản tóm tắt log lỗi CI đã hết hạn lưu trữ (terminal).",
      retryable: false,
    };
  }
  if (input.mode === "no-link") {
    return {
      ok: false,
      code: "CI_SUMMARY_NOT_FOUND",
      message: "Công việc này chưa có lần chạy CI thất bại nào được liên kết.",
      retryable: false,
    };
  }
  if (input.mode === "processing") {
    return {
      ok: false,
      code: "CI_SUMMARY_NOT_FOUND",
      message: "Log lỗi CI đang được xử lý. Vui lòng thử lại sau ít giây.",
      retryable: true,
    };
  }
  if (input.mode === "summarizing") {
    return {
      ok: false,
      code: "CI_SUMMARY_NOT_FOUND",
      message: "Đang tóm tắt log lỗi CI. Vui lòng thử lại sau ít giây.",
      retryable: true,
    };
  }
  if (input.mode === "terminal") {
    return {
      ok: false,
      code: "CI_SUMMARY_NOT_FOUND",
      message: "Log lỗi CI đã kết thúc ở trạng thái không thể xử lý (terminal).",
      retryable: false,
    };
  }

  const diff =
    input.mode === "null-diff"
      ? null
      : `--- a/src/webhook/verify.ts\n+++ b/src/webhook/verify.ts\n@@ -12,2 +12,2 @@\n-return sig === expected;\n+return timingSafeEqual(Buffer.from(sig), Buffer.from(expected));`;

  return {
    ok: true,
    data: {
      taskId: input.taskId,
      attempt: input.attempt,
      runId: input.attempt === 2 ? "883" : "882",
      summary: `Phát hiện lỗi xác thực webhook ở lần chạy attempt #${input.attempt} của ${input.taskId}.`,
      steps: [
        "Kiểm tra độ dài buffer trước khi gọi timingSafeEqual.",
        "Bổ sung test cho chữ ký sai và header thiếu.",
      ],
      diff,
      caveats: ["Kiểm tra lại attempt và head SHA trước khi áp dụng bản vá."],
      confidence: input.mode === "null-diff" ? "MEDIUM" : "HIGH",
    },
  };
}

export function sampleAiChecklistForAttempt(taskId: string, attempt: number): AiChecklistSuggestionItem[] {
  return [
    { id: `ai-${taskId}-a${attempt}-1`, title: `Xác minh chữ ký webhook theo attempt #${attempt}` },
    { id: `ai-${taskId}-a${attempt}-2`, title: `Thêm test regression cho attempt #${attempt}` },
    { id: `ai-${taskId}-a${attempt}-3`, title: `Kiểm tra log CI mới sau khi push` },
  ];
}

// ---------------------------------------------------------------------------
// GAP-046 · AI Chat & Task Proposal (mirrors ChatPanel / TaskProposalCard / ChatGatewayController)
// ---------------------------------------------------------------------------

export interface ProposedTaskItem {
  id: string;
  title: string;
  description: string;
  checklist: string[];
  status: "idle" | "created" | "rejected";
}

export interface ChatMessageItem {
  id: string;
  role: "user" | "assistant";
  content: string;
  workspaceId: string;
  boardId: string;
  status: "streaming" | "done" | "cancelled" | "error";
  grounding?: string[];
  proposals?: ProposedTaskItem[];
  /** The question an answer belongs to, so a retry asks the same thing. */
  question?: string;
  errorCode?: string;
  createdAt: string;
}

export interface SafeMarkdownBlock {
  type: "heading" | "paragraph" | "list-item" | "code";
  text: string;
}

export function parseSafeMarkdown(markdown: string): SafeMarkdownBlock[] {
  const lines = markdown.replace(/\r\n/g, "\n").split("\n");
  const blocks: SafeMarkdownBlock[] = [];
  let inCode = false;
  let codeBuf: string[] = [];

  for (const rawLine of lines) {
    const line = rawLine.trimEnd();
    if (line.startsWith("```")) {
      if (inCode) {
        blocks.push({ type: "code", text: codeBuf.join("\n") });
        codeBuf = [];
        inCode = false;
      } else {
        inCode = true;
      }
      continue;
    }
    if (inCode) {
      codeBuf.push(line);
      continue;
    }
    const trimmed = line.trim();
    if (!trimmed) continue;
    if (trimmed.startsWith("#")) {
      blocks.push({ type: "heading", text: trimmed.replace(/^#+\s*/, "") });
    } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
      blocks.push({ type: "list-item", text: trimmed.slice(2) });
    } else {
      blocks.push({ type: "paragraph", text: trimmed });
    }
  }
  if (inCode && codeBuf.length > 0) {
    blocks.push({ type: "code", text: codeBuf.join("\n") });
  }
  return blocks;
}

export function sanitizeHref(href: string): string | null {
  try {
    const trimmed = href.trim();
    if (trimmed.startsWith("#") || trimmed.startsWith("/")) return trimmed;
    const parsed = new URL(trimmed);
    if (parsed.protocol === "https:" || parsed.protocol === "http:") return parsed.toString();
    return null;
  } catch {
    return null;
  }
}

export function buildGroundedReply(prompt: string, workspaceId: string, boardId: string): {
  chunks: string[];
  grounding: string[];
  proposals: ProposedTaskItem[];
} {
  const lower = prompt.toLowerCase();
  const isBreakdown =
    lower.includes("chia") || lower.includes("breakdown") || lower.includes("task") || lower.includes("tạo");
  return {
    chunks: [
      "## Kết quả rà soát\n",
      `Đã đọc dữ liệu của board **${boardId}**.\n`,
      isBreakdown
        ? "- Đề xuất 2 công việc con bên dưới; chỉ lưu khi bạn bấm Xác nhận.\n- Nội dung AI không tự động thực thi hành động."
        : "- PR #142 đang lỗi ở lần chạy 1.\n- Không phát hiện URL nguy hiểm nào được kích hoạt.",
    ],
    grounding: [`workspace:${workspaceId}`, `board:${boardId}`, "source:local-fixture"],
    proposals: isBreakdown
      ? [
          {
            id: `prop-${Date.now()}-1`,
            title: "Kiểm tra lại logic retry webhook",
            description: `Phân tách từ yêu cầu trong board ${boardId}.`,
            checklist: ["Tái hiện lỗi timeout", "Thêm assertion chống trùng"],
            status: "idle",
          },
          {
            id: `prop-${Date.now()}-2`,
            title: "Bổ sung tài liệu vận hành CI",
            description: "Ghi rõ cách đọc kết quả CI.",
            checklist: ["Ghi chú nguồn dữ liệu", "Cập nhật hướng dẫn retry"],
            status: "idle",
          },
        ]
      : [],
  };
}
