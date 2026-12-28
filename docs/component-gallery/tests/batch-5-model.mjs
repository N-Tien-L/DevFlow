import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { initialTasks } from "../src/fixtures.ts";
import { sampleWorkspaces } from "../src/product/workspace/model.ts";
import { fixture, list } from "../src/product/board-review/model.ts";
import { seedCustomFields } from "../src/product/board-review/customFields.ts";
import { buildBoardCsv, buildBoardPdf, MAX_EXPORT_TASKS } from "../src/product/board-review/export.ts";
import {
  applyTaskUpdateWithVersion,
  applyUndo,
  archiveOrRestoreTasks,
  checkTaskDeepLink,
  codePointLength,
  deleteTaskPermanently,
  formatEtag,
  getTaskAssigneeIds,
  hasActiveFilter,
  isDragLocked,
  listArchivedTasks,
  MAX_TASK_ASSIGNEES,
  normalizeAssigneeIds,
  parseStoryPointsInput,
  reconcileRealtimeEvent,
  sanitizeMarkdownText,
  seedTaskOps,
  TASK_DESCRIPTION_MAX_LENGTH,
  TASK_TITLE_MAX_LENGTH,
  validateTaskDraft,
} from "../src/product/board-review/taskOps.ts";
import {
  addDependency,
  attachLabel,
  computeBlockedCounts,
  createLabel,
  deleteLabel,
  detachLabel,
  getTaskDependencies,
  getTaskLabels,
  removeDependency,
  seedLabelsDeps,
  taskMatchesLabelsOr,
  updateLabel,
} from "../src/product/board-review/labelsDeps.ts";
import {
  addComment,
  deleteComment,
  editComment,
  listCommentsPage,
  mentionCandidates,
  seedDiscussion,
  toggleCommentReaction,
  validateCommentBody,
} from "../src/product/board-review/discussion.ts";

function makeState() {
  return fixture(sampleWorkspaces(), initialTasks, "2026-12-22");
}

// 1. Carry-over GAP-028: Multi-page PDF reader verification (45, 46, 120, archived on/off, CSV parity)
{
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), "devflow-b5-pdf-"));
  try {
    for (const [count, archivedCount, includeArchived, expectedPages] of [
      [45, 0, false, 1],
      [46, 0, false, 2],
      [120, 5, false, 3],
      [120, 5, true, 3],
    ]) {
      const s = makeState();
      s.tasks = Array.from({ length: count }, (_, i) => ({
        ...s.tasks[0],
        id: `T-${100 + i}`,
        boardId: "platform",
        archived: i < archivedCount,
        title: `Kiểm thử tiếng Việt ${i}`,
      }));
      const cf = seedCustomFields(s);
      const pdf = buildBoardPdf(s, "platform", includeArchived);
      const csv = buildBoardCsv(s, cf, "platform", includeArchived);
      const expected = includeArchived ? count : count - archivedCount;
      assert.equal(pdf.count, expected);
      assert.equal(csv.count, expected);
      assert.equal(pdf.pageCount, expectedPages);

      const pdfPath = path.join(tmp, `b-${count}-${includeArchived}.pdf`);
      fs.writeFileSync(pdfPath, pdf.bytes);
      const info = execFileSync("pdfinfo", [pdfPath], { encoding: "utf8" });
      assert.match(info, new RegExp(`Pages:\\s+${expectedPages}\\b`));
      const text = execFileSync("pdftotext", [pdfPath, "-"], { encoding: "utf8" });
      const pdfIds = new Set(text.match(/T-\d+/g) ?? []);
      const csvIds = new Set(csv.content.match(/^T-\d+/gm) ?? []);
      assert.equal(pdfIds.size, expected);
      assert.deepEqual([...pdfIds].sort(), [...csvIds].sort());
      if (includeArchived && archivedCount > 0) assert.ok(text.includes("[Archived]"));
    }
    const over = makeState();
    over.tasks = Array.from({ length: MAX_EXPORT_TASKS + 1 }, (_, i) => ({
      ...over.tasks[0], id: `T-${1000 + i}`, boardId: "platform", archived: false,
    }));
    assert.throws(() => buildBoardPdf(over, "platform", false), /EXPORT_LIMIT_EXCEEDED/);
  } finally {
    fs.rmSync(tmp, { recursive: true, force: true });
  }
  console.log("PASS Carry-over GAP-028: PDF multi-page (45/46/120, archived on/off) matches CSV via pdfinfo+pdftotext");
}

// 2. GAP-029: Create & edit validation (code points, emoji, urgent, safe Markdown, reversed dates)
{
  const s = makeState();
  const base = {
    title: "a".repeat(TASK_TITLE_MAX_LENGTH),
    description: "x".repeat(TASK_DESCRIPTION_MAX_LENGTH),
    columnId: "backlog",
    owner: "",
    priority: "urgent",
    type: "BUG",
    points: 0,
    start: "2026-12-20",
    due: "2026-12-25",
  };
  assert.equal(validateTaskDraft(s, "platform", base).ok, true);
  assert.equal(validateTaskDraft(s, "platform", { ...base, title: "   " }).code, "TITLE_REQUIRED");
  const emoji255 = "😀".repeat(255);
  assert.equal(codePointLength(emoji255), 255);
  assert.equal(validateTaskDraft(s, "platform", { ...base, title: emoji255 }).ok, true);
  assert.equal(validateTaskDraft(s, "platform", { ...base, title: emoji255 + "!" }).code, "TITLE_TOO_LONG");
  assert.equal(validateTaskDraft(s, "platform", { ...base, description: "x".repeat(10_001) }).code, "DESCRIPTION_TOO_LONG");
  assert.equal(validateTaskDraft(s, "platform", { ...base, start: "2026-12-28", due: "2026-12-20" }).code, "INVALID_DATE_RANGE");
  assert.equal(validateTaskDraft(s, "platform", { ...base, owner: "OUTSIDER" }).code, "INVALID_ASSIGNEE");
  const sanitized = sanitizeMarkdownText('**ok** <script>alert(1)</script> <a href="javascript:evil()">x</a>');
  assert.ok(!sanitized.includes("<script"));
  assert.ok(!sanitized.includes("javascript:"));
  assert.ok(sanitized.includes("**ok**"));
  // Archived board rejects writes
  const archState = structuredClone(s);
  archState.boards.find(b => b.id === "platform").archived = true;
  assert.equal(validateTaskDraft(archState, "platform", base).code, "BOARD_ARCHIVED");
  console.log("PASS GAP-029: title 255/256 emoji code points, desc 10k/10001, urgent, unassigned, reversed dates, XSS sanitize, archived lock");
}

// 3. GAP-030: Drag lock, version conflict (If-Match), remote delete, realtime reconcile, undo safety
{
  assert.equal(isDragLocked({ hasFilter: true }).reason, "FILTERED");
  assert.equal(isDragLocked({ hasFilter: false, columnLoaded: false }).reason, "PARTIAL_LOAD");
  assert.equal(isDragLocked({ hasFilter: false, archived: true }).reason, "BOARD_ARCHIVED");
  assert.equal(isDragLocked({ hasFilter: false, columnLoaded: true, archived: false }).locked, false);
  assert.equal(hasActiveFilter({ text: "sync" }), true);
  assert.equal(hasActiveFilter({}), false);

  const s = makeState();
  const ops = seedTaskOps(s);
  const draft = {
    title: "Updated title", description: "desc", columnId: "progress",
    owner: "TL", priority: "high", type: "TASK", points: 3, start: "2026-12-20", due: "2026-12-25",
  };
  const ok = applyTaskUpdateWithVersion(s, ops, "platform", "T-201", formatEtag(1), draft);
  assert.equal(ok.version, 2);
  // Stale If-Match rejected
  assert.throws(() => applyTaskUpdateWithVersion(ok.state, ok.ops, "platform", "T-201", formatEtag(1), draft), /VERSION_CONFLICT/);

  // Realtime: wrong board, duplicate, stale version ignored
  const wrongBoard = reconcileRealtimeEvent(ok.state, ok.ops, "platform", {
    eventId: "e1", boardId: "mobile", taskId: "T-201", version: 5, kind: "UPDATED", patch: { title: "Bad" },
  });
  assert.equal(wrongBoard.applied, false);
  assert.equal(wrongBoard.reason, "WRONG_BOARD");

  const stale = reconcileRealtimeEvent(ok.state, ok.ops, "platform", {
    eventId: "e2", boardId: "platform", taskId: "T-201", version: 1, kind: "UPDATED", patch: { title: "Old" },
  });
  assert.equal(stale.applied, false);
  assert.equal(stale.reason, "STALE_VERSION");

  const fresh = reconcileRealtimeEvent(ok.state, ok.ops, "platform", {
    eventId: "e3", boardId: "platform", taskId: "T-201", version: 3, kind: "UPDATED", patch: { title: "Fresh" },
  });
  assert.equal(fresh.applied, true);
  const dup = reconcileRealtimeEvent(fresh.state, fresh.ops, "platform", {
    eventId: "e3", boardId: "platform", taskId: "T-201", version: 3, kind: "UPDATED", patch: { title: "Fresh" },
  });
  assert.equal(dup.applied, false);
  assert.equal(dup.reason, "DUPLICATE");

  // Remote delete locks edit
  const remDel = reconcileRealtimeEvent(fresh.state, fresh.ops, "platform", {
    eventId: "e4", boardId: "platform", taskId: "T-201", version: 4, kind: "DELETED",
  });
  assert.equal(remDel.applied, true);
  assert.throws(() => applyTaskUpdateWithVersion(remDel.state, remDel.ops, "platform", "T-201", formatEtag(4), draft), /REMOTE_DELETED/);
  console.log("PASS GAP-030: drag lock, If-Match conflict, wrong-board/duplicate/stale realtime drop, remote-delete lock");
}

// 4. GAP-031: Archive, restore, drawer paging, delete permissions, deep link, undo cannot resurrect deleted
{
  const s = makeState();
  const ops = seedTaskOps(s);
  const arch = archiveOrRestoreTasks(s, ops, "platform", ["T-201", "T-198"], true);
  assert.equal(listArchivedTasks(arch.state, "platform", 0, 1).total, 2);
  assert.equal(listArchivedTasks(arch.state, "platform", 0, 1).rows.length, 1);
  assert.equal(list(arch.state, { boardId: "platform" }).rows.some(t => t.id === "T-201"), false);
  assert.equal(checkTaskDeepLink(arch.state, arch.ops, "platform", "T-201"), "ARCHIVED");

  // The API deletes only active tasks, so an archived one must be restored first
  assert.throws(() => deleteTaskPermanently(arch.state, arch.ops, "platform", "T-201"), /TASK_ARCHIVED/);

  // Any member may delete an active task
  const restored = archiveOrRestoreTasks(arch.state, arch.ops, "platform", ["T-201"], false);
  restored.state.workspaces.find(w => w.id === "devflow").role = "MEMBER";
  const deleted = deleteTaskPermanently(restored.state, restored.ops, "platform", "T-201");
  assert.equal(checkTaskDeepLink(deleted.state, deleted.ops, "platform", "T-201"), "DELETED");
  assert.equal(checkTaskDeepLink(deleted.state, deleted.ops, "mobile", "T-201"), "NOT_FOUND");

  // Undo MUST NOT resurrect deleted T-201, only restore T-198
  const undone = applyUndo(deleted.state, deleted.ops, arch.undo);
  assert.deepEqual(undone.restoredIds, ["T-198"]);
  assert.deepEqual(undone.skippedDeletedIds, ["T-201"]);
  assert.equal(undone.state.tasks.some(t => t.id === "T-201"), false);
  assert.equal(undone.state.tasks.find(t => t.id === "T-198").archived, false);
  console.log("PASS GAP-031: archive, restore, paging, delete only when active, deep-link states, undo never resurrects deleted");
}

// 5. GAP-032: Multi-labels CRUD, duplicate, 429, idempotent attach/detach, OR/AND filtering
{
  const s = makeState();
  let ld = seedLabelsDeps(s);
  const created = createLabel(s, ld, "platform", "Priority-X", "#dc2626");
  ld = created.ld;
  const lblId = created.label.id;
  assert.throws(() => createLabel(s, ld, "platform", "priority-x", "#059669"), /LABEL_NAME_TAKEN/);

  // 429 preserves state
  assert.throws(() => createLabel(s, { ...ld, simulate429: true }, "platform", "Other", "#059669"), /RATE_LIMITED/);

  // Idempotent attach/detach
  ld = attachLabel(s, ld, "platform", "T-201", lblId);
  ld = attachLabel(s, ld, "platform", "T-201", lblId);
  assert.equal(ld.taskLabels["T-201"].filter(id => id === lblId).length, 1);

  ld = updateLabel(s, ld, "platform", lblId, "Urgent-Tag", "#7c3aed");
  assert.ok(getTaskLabels(ld, s.tasks.find(t => t.id === "T-201")).some(l => l.name === "Urgent-Tag"));

  // OR matching
  const t201 = s.tasks.find(t => t.id === "T-201");
  const t198 = s.tasks.find(t => t.id === "T-198");
  assert.equal(taskMatchesLabelsOr(ld, t201, { labelIds: [lblId, "nonexistent"] }), true);
  assert.equal(taskMatchesLabelsOr(ld, t198, { labelIds: [lblId, "nonexistent"] }), false);

  ld = detachLabel(s, ld, "platform", "T-201", lblId);
  ld = deleteLabel(s, ld, "platform", lblId);
  assert.equal(ld.labels.some(l => l.id === lblId), false);
  console.log("PASS GAP-032: multi-labels CRUD, duplicate conflict, 429, idempotent attach/detach, OR filter");
}

// 6. GAP-033: Story points 0 vs null & dependency graph (self, cycle, cross-board, blocked counts)
{
  assert.deepEqual(parseStoryPointsInput(""), { value: null });
  assert.deepEqual(parseStoryPointsInput("0"), { value: 0 });
  assert.deepEqual(parseStoryPointsInput("5"), { value: 5 });
  assert.equal(parseStoryPointsInput("-1").error, "INVALID_STORY_POINTS");
  assert.equal(parseStoryPointsInput("4").error, "INVALID_STORY_POINTS");

  const s = makeState();
  let ld = seedLabelsDeps(s); // Seeds T-198 -> T-201
  assert.throws(() => addDependency(s, ld, "platform", "T-201", "T-201"), /TASK_SELF_LINK/);
  // Direct cycle T-201 -> T-198
  assert.throws(() => addDependency(s, ld, "platform", "T-201", "T-198"), /TASK_DEPENDENCY_CYCLE/);
  // Transitive cycle: T-201 -> T-189 -> T-198
  ld = addDependency(s, ld, "platform", "T-201", "T-189");
  assert.throws(() => addDependency(s, ld, "platform", "T-189", "T-198"), /TASK_DEPENDENCY_CYCLE/);
  // Cross-board rejected
  assert.throws(() => addDependency(s, ld, "platform", "T-201", "T-302"), /FORBIDDEN/);

  const counts = computeBlockedCounts(s, ld, "platform");
  assert.equal(counts["T-201"].blockedBy, 1);
  assert.equal(counts["T-201"].blocking, 1);
  assert.equal(counts["T-201"].isBlocked, true);
  assert.deepEqual(getTaskDependencies(ld, "platform", "T-201"), { blockedBy: ["T-198"], blocking: ["T-189"] });

  ld = removeDependency(s, ld, "platform", "T-201", "T-189");
  assert.equal(computeBlockedCounts(s, ld, "platform")["T-201"].blocking, 0);
  console.log("PASS GAP-033: story points 0 vs null, self/cycle/cross-board dependency guards, live blocked counts");
}

// 7. GAP-034: Comments lifecycle (5k/5001 emoji, duplicate send, mention scope, author-only edit, ADMIN delete, reactions)
{
  const s = makeState();
  let disc = seedDiscussion(s);
  assert.equal(validateCommentBody("🔥".repeat(5000)).ok, true);
  assert.equal(validateCommentBody("🔥".repeat(5001)).code, "COMMENT_TOO_LONG");

  // Workspace-scoped mentions (devflow vs studio)
  assert.ok(mentionCandidates(s, "platform").some(m => m.handle === "xuanle"));
  assert.ok(!mentionCandidates(s, "design").some(m => m.handle === "xuanle"));

  // Send error keeps caller draft intact
  assert.throws(() => addComment(s, { ...disc, simulateSendError: true }, {
    boardId: "platform", taskId: "T-201", authorId: "TL", authorName: "Tien Lam", body: "Important draft",
  }), /SEND_FAILED/);

  // Idempotent duplicate send
  const sent = addComment(s, disc, {
    boardId: "platform", taskId: "T-201", authorId: "TL", authorName: "Tien Lam",
    body: "Hello @xuanle", clientRequestId: "req-dup-1",
  });
  disc = sent.disc;
  assert.equal(sent.duplicate, false);
  assert.deepEqual(sent.comment.mentions, ["xuanle"]);
  const dupSent = addComment(s, disc, {
    boardId: "platform", taskId: "T-201", authorId: "TL", authorName: "Tien Lam",
    body: "Hello @xuanle", clientRequestId: "req-dup-1",
  });
  assert.equal(dupSent.duplicate, true);

  // Author edits ok; stale version conflict; ADMIN CANNOT edit another person's comment!
  disc = editComment(s, disc, { boardId: "platform", commentId: sent.comment.id, actorId: "TL", body: "Edited", expectedVersion: 1 });
  assert.throws(() => editComment(s, disc, { boardId: "platform", commentId: sent.comment.id, actorId: "TL", body: "Stale", expectedVersion: 1 }), /VERSION_CONFLICT/);
  assert.throws(() => editComment(s, disc, { boardId: "platform", commentId: "cmt-seed-1", actorId: "TL", body: "Admin edit", expectedVersion: 1 }), /FORBIDDEN/);

  // ADMIN/OWNER CAN delete another person's comment; MEMBER cannot
  const memberState = structuredClone(s);
  memberState.workspaces.find(w => w.id === "devflow").role = "MEMBER";
  assert.throws(() => deleteComment(memberState, disc, { boardId: "platform", commentId: "cmt-seed-1", actorId: "TL" }), /FORBIDDEN/);
  disc = deleteComment(s, disc, { boardId: "platform", commentId: "cmt-seed-1", actorId: "TL" });
  assert.equal(listCommentsPage(disc, "platform", "T-201", 0, 1).total, 2);

  // Reactions exact count
  disc = toggleCommentReaction(s, disc, { boardId: "platform", commentId: sent.comment.id, userId: "TL", emoji: "👍" });
  disc = toggleCommentReaction(s, disc, { boardId: "platform", commentId: sent.comment.id, userId: "XL", emoji: "👍" });
  assert.equal(disc.comments.find(c => c.id === sent.comment.id).reactions["👍"].length, 2);
  disc = toggleCommentReaction(s, disc, { boardId: "platform", commentId: sent.comment.id, userId: "TL", emoji: "👍" });
  assert.equal(disc.comments.find(c => c.id === sent.comment.id).reactions["👍"].length, 1);
  console.log("PASS GAP-034: 5k/5001 emoji, mention scope, send-error draft, dup guard, author-only edit, ADMIN delete, reactions");
}

// 8. Multiple Assignees (shared contract with production)
{
  assert.deepEqual(normalizeAssigneeIds(["TL", "TL", "XL"], "AL"), ["TL", "XL"], "assigneeIds wins over legacy owner and dedupes");
  assert.deepEqual(normalizeAssigneeIds(undefined, "XL"), ["XL"], "legacy owner fallback when assigneeIds omitted");
  assert.deepEqual(normalizeAssigneeIds([], "XL"), [], "explicit empty array unassigns");

  const s = makeState();
  const ops = seedTaskOps(s);
  const multiDraft = {
    title: "Multi assignee task",
    description: "",
    columnId: "backlog",
    owner: "TL",
    assigneeIds: ["TL", "XL", "TL"],
    priority: "high",
    type: "TASK",
    points: 2,
    start: "2026-12-20",
    due: "2026-12-25",
  };
  const updated = applyTaskUpdateWithVersion(s, ops, "platform", "T-201", formatEtag(1), multiDraft);
  const task = updated.state.tasks.find(t => t.id === "T-201");
  assert.deepEqual(getTaskAssigneeIds(task), ["TL", "XL"]);
  assert.equal(task.owner, "TL", "primary owner derived from assigneeIds[0]");

  // Limit > 10 rejected
  const tooMany = Array.from({ length: MAX_TASK_ASSIGNEES + 1 }, (_, i) => `U${i}`);
  assert.equal(validateTaskDraft(s, "platform", { ...multiDraft, assigneeIds: tooMany }).code, "ASSIGNEE_LIMIT_EXCEEDED");
  // Outsider rejected
  assert.equal(validateTaskDraft(s, "platform", { ...multiDraft, assigneeIds: ["TL", "OUTSIDER"] }).code, "INVALID_ASSIGNEE");

  // Filter matches ANY assignee; unassigned excludes multi-assigned
  assert.equal(list(updated.state, { boardId: "platform", criteria: { owner: "XL" } }).rows.some(t => t.id === "T-201"), true);
  assert.equal(list(updated.state, { boardId: "platform", criteria: { owner: "unassigned" } }).rows.some(t => t.id === "T-201"), false);
  assert.equal(list(updated.state, { boardId: "platform", mine: true }).rows.some(t => t.id === "T-201"), true);

  // CSV export joins assignees with ", "
  const csv = buildBoardCsv(updated.state, seedCustomFields(updated.state), "platform", false);
  assert.ok(csv.content.includes('"TL, XL"'), "CSV must join multi-assignees with comma-space");
  console.log("PASS Multi-Assignee contract: dedupe, precedence, limit 10, outsider guard, filter/My Tasks, CSV export");
}

console.log("\nALL 8/8 BATCH-5 MODEL TEST GROUPS PASSED");
