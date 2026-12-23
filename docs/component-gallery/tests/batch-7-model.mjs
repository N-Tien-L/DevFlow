import assert from "node:assert/strict";
import {
  applyWebhookEvidenceEvent,
  buildGroundedReply,
  buildMcpCommand,
  confirmCreateBoardFromDraft,
  formatRemediationMarkdown,
  generateTaskSummary,
  INITIAL_CI_EVIDENCE,
  parseSafeMarkdown,
  prIdentityKey,
  proposeBoardDraft,
  requestSuggestedFixSample,
  resetDraftBoardStore,
  sanitizeHref,
} from "../src/product/ai-review/model.ts";
import {
  getTaskCollabSnapshot,
  patchTaskCollabSnapshot,
  resetTaskCollabStore,
} from "../src/product/task-collaboration/sessionStore.ts";
import { addChecklistItem } from "../src/product/task-collaboration/model.ts";

let passed = 0;
function test(name, fn) {
  fn();
  passed += 1;
  console.log(`PASS ${name}`);
}

// 1. Batch-6 follow-up: sessionStore persists checklist across reopen & isolates scopes
test("B6-followup: checklist persists in sessionStore across workspace/board/task", () => {
  resetTaskCollabStore();
  const s1 = getTaskCollabSnapshot("devflow", "platform", "T-201");
  const added = addChecklistItem(s1.items, { taskId: "T-201", title: "ReviewB7Persist" });
  assert.equal(added.ok, true);
  patchTaskCollabSnapshot("devflow", "platform", "T-201", (s) => ({ ...s, items: added.data }));

  const reopened = getTaskCollabSnapshot("devflow", "platform", "T-201");
  assert.equal(reopened.items.some((i) => i.title === "ReviewB7Persist"), true);

  const otherTask = getTaskCollabSnapshot("devflow", "platform", "T-202");
  assert.equal(otherTask.items.some((i) => i.title === "ReviewB7Persist"), false);
  const otherWs = getTaskCollabSnapshot("acme", "platform", "T-201");
  assert.equal(otherWs.items.some((i) => i.title === "ReviewB7Persist"), false);
});

// 2. GAP-042: CI provenance, two repos same PR #, late webhook drop, client override blocked, new head
test("GAP-042: two repos same PR #142 have distinct identity keys", () => {
  const web = INITIAL_CI_EVIDENCE.find((r) => r.repositoryId === "repo-web");
  const api = INITIAL_CI_EVIDENCE.find((r) => r.repositoryId === "repo-api");
  assert.ok(web && api);
  assert.equal(web.prNumber, 142);
  assert.equal(api.prNumber, 142);
  assert.notEqual(prIdentityKey(web), prIdentityKey(api));
});

test("GAP-042: late webhook dropped and client override to PASSED blocked", () => {
  const cur = INITIAL_CI_EVIDENCE[1]; // attempt 2, PENDING
  const late = applyWebhookEvidenceEvent(cur, {
    repositoryId: cur.repositoryId,
    prNumber: cur.prNumber,
    headSha: cur.headSha,
    runId: "882",
    attempt: 1,
    status: "PASSED",
    source: "provider_sample",
    logAvailable: true,
    updatedAt: "2026-12-22T09:00:00Z",
  });
  assert.equal(late.accepted, false);
  assert.match(late.reason, /LATE_WEBHOOK_DROPPED/);

  const override = applyWebhookEvidenceEvent(cur, {
    repositoryId: cur.repositoryId,
    prNumber: cur.prNumber,
    headSha: cur.headSha,
    runId: cur.runId,
    attempt: cur.attempt,
    status: "PASSED",
    source: "provider_sample",
    logAvailable: true,
    updatedAt: "2026-12-22T10:00:00Z",
    clientOverride: true,
  });
  assert.equal(override.accepted, false);
  assert.match(override.reason, /CLIENT_OVERRIDE_BLOCKED/);
});

test("GAP-042: new head SHA accepted & wrong repo rejected", () => {
  const cur = INITIAL_CI_EVIDENCE[0];
  const wrongRepo = applyWebhookEvidenceEvent(cur, {
    repositoryId: "repo-api",
    prNumber: 142,
    headSha: "newsha1",
    runId: "999",
    attempt: 2,
    status: "PASSED",
    source: "provider_sample",
    logAvailable: true,
    updatedAt: "2026-12-22T11:00:00Z",
  });
  assert.equal(wrongRepo.accepted, false);
  assert.match(wrongRepo.reason, /SCOPE_MISMATCH/);

  const newHead = applyWebhookEvidenceEvent(cur, {
    repositoryId: cur.repositoryId,
    prNumber: cur.prNumber,
    headSha: "newhead9",
    runId: "885",
    attempt: 2,
    status: "PENDING",
    source: "provider_sample",
    logAvailable: false,
    updatedAt: "2026-12-22T11:00:00Z",
  });
  assert.equal(newHead.accepted, true);
  assert.equal(newHead.record.headSha, "newhead9");
});

// 3. GAP-043: Task summary no-input, Git error degraded, archived, denied
test("GAP-043: task summary handles no-input, Git error fallback, archived, denied", () => {
  const noInput = generateTaskSummary({ workspaceId: "devflow", taskId: "T-299", taskTitle: "Empty", commentCount: 0 });
  assert.equal(noInput.ok, false);
  assert.equal(noInput.code, "AI_SUMMARY_NO_INPUT");

  const degraded = generateTaskSummary({
    workspaceId: "devflow",
    taskId: "T-201",
    taskTitle: "Sync",
    commentCount: 2,
    simulateGitError: true,
  });
  assert.equal(degraded.ok, true);
  assert.equal(degraded.data.sourceLabel, "thread-only");
  assert.equal(degraded.data.gitContext.degraded, true);

  const archived = generateTaskSummary({
    workspaceId: "devflow",
    taskId: "T-201",
    taskTitle: "Sync",
    commentCount: 2,
    boardArchived: true,
  });
  assert.equal(archived.ok, false);
  assert.equal(archived.code, "TASK_ARCHIVED");

  const denied = generateTaskSummary({
    workspaceId: "devflow",
    taskId: "T-201",
    taskTitle: "Sync",
    commentCount: 2,
    accessDenied: true,
  });
  assert.equal(denied.ok, false);
  assert.equal(denied.code, "WORKSPACE_ACCESS_DENIED");
});

// 4. GAP-044: Board draft schema/timeout/permission/idempotency/workspace mismatch
test("GAP-044: board draft enforces role, schema, timeout, idempotency, workspace scope", () => {
  resetDraftBoardStore();
  const denied = proposeBoardDraft({ workspaceId: "devflow", role: "MEMBER", description: "Create QA board" });
  assert.equal(denied.ok, false);
  assert.equal(denied.code, "WORKSPACE_ACCESS_DENIED");

  const schemaErr = proposeBoardDraft({
    workspaceId: "devflow",
    role: "OWNER",
    description: "Create QA board",
    simulateSchemaError: true,
  });
  assert.equal(schemaErr.ok, false);
  assert.equal(schemaErr.code, "AI_SCHEMA_INVALID");

  const timeout = proposeBoardDraft({
    workspaceId: "devflow",
    role: "OWNER",
    description: "Create QA board",
    simulateTimeout: true,
  });
  assert.equal(timeout.ok, false);
  assert.equal(timeout.code, "TIMEOUT");
  assert.equal(timeout.retryable, true);

  const ok = proposeBoardDraft({ workspaceId: "devflow", role: "OWNER", description: "Create QA board" });
  assert.equal(ok.ok, true);

  const wrongWs = confirmCreateBoardFromDraft({
    activeWorkspaceId: "acme",
    draft: ok.data,
    role: "OWNER",
    idempotencyKey: "k-1",
  });
  assert.equal(wrongWs.ok, false);
  assert.equal(wrongWs.code, "WORKSPACE_MISMATCH");

  const first = confirmCreateBoardFromDraft({
    activeWorkspaceId: "devflow",
    draft: ok.data,
    role: "OWNER",
    idempotencyKey: "k-same",
  });
  const second = confirmCreateBoardFromDraft({
    activeWorkspaceId: "devflow",
    draft: ok.data,
    role: "OWNER",
    idempotencyKey: "k-same",
  });
  assert.equal(first.ok, true);
  assert.equal(second.ok, true);
  assert.equal(first.data.deduplicated, false);
  assert.equal(second.data.deduplicated, true);
  assert.equal(first.data.board.id, second.data.board.id);
});

// 5. GAP-045: Suggested fix codes, null diff, UUID MCP command, Markdown fence
test("GAP-045: suggested fix error codes, null diff, MCP UUIDs, markdown formatting", () => {
  for (const mode of ["no-link", "processing", "summarizing", "terminal", "denied", "expired"]) {
    const res = requestSuggestedFixSample({ taskId: "T-201", attempt: 1, mode });
    assert.equal(res.ok, false);
  }
  const nullDiff = requestSuggestedFixSample({ taskId: "T-201", attempt: 1, mode: "null-diff" });
  assert.equal(nullDiff.ok, true);
  assert.equal(nullDiff.data.diff, null);
  const mdNoDiff = formatRemediationMarkdown(nullDiff.data);
  assert.equal(mdNoDiff.includes("```diff"), false);

  const normal = requestSuggestedFixSample({ taskId: "T-201", attempt: 2, mode: "normal" });
  assert.equal(normal.ok, true);
  assert.match(formatRemediationMarkdown(normal.data), /```diff/);

  const cmd = buildMcpCommand("devflow", "T-201");
  assert.equal(
    cmd,
    'lookupTaskFailure(workspaceId="11111111-1111-4111-8111-111111111111", taskId="a0000000-0000-4000-8000-000000000201")',
  );
});

// 6. GAP-046: Safe markdown, URL sanitizer, grounded reply with proposals
test("GAP-046: safe markdown parser, href sanitizer, grounded reply", () => {
  assert.equal(sanitizeHref("javascript:alert(1)"), null);
  assert.equal(sanitizeHref("data:text/html,<script>"), null);
  assert.equal(sanitizeHref("https://example.com/pr/142"), "https://example.com/pr/142");

  const blocks = parseSafeMarkdown("## Title\n- item 1\n```\nconst x = 1;\n```\n<script>alert(1)</script>");
  assert.equal(blocks[0].type, "heading");
  assert.equal(blocks[1].type, "list-item");
  assert.equal(blocks[2].type, "code");
  assert.equal(blocks[3].type, "paragraph");

  const reply = buildGroundedReply("Chia task cho PR #142", "devflow", "platform");
  assert.ok(reply.grounding.includes("workspace:devflow"));
  assert.ok(reply.grounding.includes("board:platform"));
  assert.equal(reply.proposals.length, 2);
});

console.log(`BATCH_7_MODEL_TESTS=${passed}/${passed} PASS`);
