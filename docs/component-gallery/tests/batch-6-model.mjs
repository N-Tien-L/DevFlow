import assert from "node:assert/strict";
import {
  applyHeadChecks,
  createInitialClusters,
  createInitialRepoState,
  getTaskGitActivity,
  getTaskSummariesBatch,
  isSafeHttpUrl,
  listFailureClusters,
  listWorkspaceBoards,
  listWorkspaceConnections,
  registerRepository,
  rotateRepositorySecret,
  submitSampleFailure,
} from "../src/product/repository-review/model.ts";
import {
  addChecklistItem,
  checklistSummary,
  createInitialActivity,
  createInitialChecklist,
  createInitialPresenceState,
  deleteChecklistItem,
  MAX_CHECKLIST_ITEMS,
  paginateActivity,
  reduceBoardPresence,
  reorderChecklistItem,
  runSimulatedUploadFlow,
  toggleSelfWatcher,
  updateChecklistItem,
  WORKSPACE_STORAGE_QUOTA_BYTES,
} from "../src/product/task-collaboration/model.ts";

let passed = 0;
function test(name, fn) {
  fn();
  passed++;
  console.log(`PASS ${name}`);
}

// GAP-038 · Repository connections
test("GAP-038: boards & connections scoped strictly to workspace", () => {
  const s = createInitialRepoState();
  assert.ok(listWorkspaceBoards(s.boards, "devflow").every((b) => b.workspaceId === "devflow"));
  assert.ok(listWorkspaceConnections(s.connections, "acme").every((c) => c.workspaceId === "acme"));
});

test("GAP-038: register validates format, duplicate, archived board, role & returns one-time fake secret", () => {
  const s = createInitialRepoState();
  assert.equal(
    registerRepository(s, { workspaceId: "devflow", role: "MEMBER", boardId: "platform", fullName: "devflow/mobile" }).code,
    "WORKSPACE_ADMIN_REQUIRED",
  );
  assert.equal(
    registerRepository(s, { workspaceId: "devflow", role: "OWNER", boardId: "platform", fullName: "bad repo name" }).code,
    "INVALID_REPOSITORY_NAME",
  );
  assert.equal(
    registerRepository(s, { workspaceId: "devflow", role: "OWNER", boardId: "platform", fullName: "devflow/web" }).code,
    "REPOSITORY_ALREADY_CONNECTED",
  );
  assert.equal(
    registerRepository(s, { workspaceId: "devflow", role: "ADMIN", boardId: "acme-core", fullName: "devflow/mobile" }).code,
    "BOARD_NOT_FOUND",
  );
  assert.equal(
    registerRepository(s, { workspaceId: "devflow", role: "OWNER", boardId: "legacy-ops", fullName: "devflow/mobile" }).code,
    "BOARD_ARCHIVED",
  );
  const ok = registerRepository(s, {
    workspaceId: "devflow",
    role: "OWNER",
    boardId: "platform",
    fullName: "devflow/mobile",
    secretSeed: 42,
  });
  assert.equal(ok.ok, true);
  assert.match(ok.data.handoff.secret, /^df_mock_whsec_/);
  assert.equal(ok.data.handoff.kind, "created");
  assert.equal(ok.data.connections.length, s.connections.length + 1);
});

test("GAP-038: rotate secret checks role, workspace scope, archived board & increments version", () => {
  const s = createInitialRepoState();
  assert.equal(
    rotateRepositorySecret(s, { workspaceId: "devflow", role: "MEMBER", repositoryId: "repo-web" }).code,
    "WORKSPACE_ADMIN_REQUIRED",
  );
  assert.equal(
    rotateRepositorySecret(s, { workspaceId: "devflow", role: "OWNER", repositoryId: "repo-acme-app" }).code,
    "REPOSITORY_NOT_FOUND",
  );
  const ok = rotateRepositorySecret(s, { workspaceId: "devflow", role: "ADMIN", repositoryId: "repo-web", secretSeed: 99 });
  assert.equal(ok.ok, true);
  assert.equal(ok.data.connection.secretVersion, 2);
  assert.ok(ok.data.handoff.previousSecretValidUntil);
  assert.match(ok.data.handoff.secret, /^df_mock_whsec_/);
});

// GAP-039 · Task Git/CI evidence
test("GAP-039: safe URL check blocks javascript:, data: and credentialed URLs", () => {
  assert.equal(isSafeHttpUrl("https://github.com/devflow/web/pull/142"), true);
  assert.equal(isSafeHttpUrl("http://localhost:8080/ok"), true);
  assert.equal(isSafeHttpUrl("javascript:alert(1)"), false);
  assert.equal(isSafeHttpUrl("data:text/html,<script>"), false);
  assert.equal(isSafeHttpUrl("https://user:pass@github.com/a/b"), false);
  assert.equal(isSafeHttpUrl(""), false);
});

test("GAP-039: batch summary enforces MAX=50 and distinguishes multi-PR same number across repos", () => {
  const tooMany = Array.from({ length: 51 }, (_, i) => `T-${i}`);
  assert.equal(getTaskSummariesBatch("devflow", tooMany).code, "VALIDATION_FAILED");

  const sum = getTaskSummariesBatch("devflow", ["T-201", "T-201", "T-999"]);
  assert.equal(sum.ok, true);
  assert.equal(sum.data.length, 2);
  assert.equal(sum.data[0].totalPrCount, 2);
  assert.equal(sum.data[0].ciStatus, "FAILED");
  assert.equal(sum.data[1].ciStatus, "NONE");

  const act = getTaskGitActivity("devflow", "T-201", { commitsLimit: 2, prsLimit: 10 });
  assert.equal(act.ok, true);
  assert.equal(act.data.commits.length, 2);
  assert.equal(act.data.commitsTotal, 4);
  const prKeys = act.data.pullRequests.map((p) => p.prKey);
  assert.deepEqual(prKeys, ["repo-web#142", "repo-api#142"]);
});

test("GAP-039: provider down & late stale head check rejection", () => {
  assert.equal(
    getTaskGitActivity("devflow", "T-201", { simulateProviderDown: true }).code,
    "PROVIDER_UNAVAILABLE",
  );
  const dropped = applyHeadChecks("8c4a1de", {
    headSha: "4b29f01",
    checks: [{ headSha: "4b29f01", name: "old" }],
  });
  assert.equal(dropped, null);
  const accepted = applyHeadChecks("8c4a1de", {
    headSha: "8c4a1de",
    checks: [{ headSha: "8c4a1de", name: "current" }],
  });
  assert.equal(accepted?.length, 1);
});

// GAP-040 · CI Failure Clusters
test("GAP-040: browse/paginate scoped by repository & reject cross-workspace access", () => {
  const repos = createInitialRepoState().connections;
  const clusters = createInitialClusters();
  assert.equal(
    listFailureClusters(clusters, repos, { workspaceId: "devflow", repositoryId: "repo-acme-app" }).code,
    "REPOSITORY_NOT_FOUND",
  );
  const p0 = listFailureClusters(clusters, repos, { workspaceId: "devflow", repositoryId: "repo-web", page: 0, size: 2 });
  assert.equal(p0.ok, true);
  assert.equal(p0.data.items.length, 2);
  assert.equal(p0.data.hasNext, true);
  const p1 = listFailureClusters(clusters, repos, { workspaceId: "devflow", repositoryId: "repo-web", page: 1, size: 2 });
  assert.equal(p1.ok, true);
  assert.equal(p1.data.items.length, 1);
  assert.equal(p1.data.hasNext, false);
});

test("GAP-040: submit sample failure deduplicates retry & supports fallback method", () => {
  const repos = createInitialRepoState().connections;
  const clusters = createInitialClusters();
  const first = submitSampleFailure(clusters, repos, new Set(), {
    workspaceId: "devflow",
    repositoryId: "repo-web",
    signature: "timeout: new-case",
    sampleLog: "Timed out waiting for response",
    clientRequestId: "req-abc",
    simulateFallback: true,
  });
  assert.equal(first.ok, true);
  assert.equal(first.data.submission.method, "LEXICAL_FALLBACK");
  assert.equal(first.data.submission.deduplicated, false);

  const dup = submitSampleFailure(first.data.clusters, repos, first.data.seenRequestIds, {
    workspaceId: "devflow",
    repositoryId: "repo-web",
    signature: "timeout: new-case",
    sampleLog: "Timed out waiting for response",
    clientRequestId: "req-abc",
  });
  assert.equal(dup.ok, true);
  assert.equal(dup.data.submission.deduplicated, true);
  assert.equal(dup.data.clusters.length, first.data.clusters.length);
});

// GAP-035 · Checklist & Watchers
test("GAP-035: checklist add/edit/reorder/delete/rollback preserves AI items and enforces 50 limit", () => {
  let items = createInitialChecklist("T-201");
  assert.equal(items.filter((i) => i.source === "AI").length, 2);
  assert.deepEqual(checklistSummary(items), { completed: 1, total: 3 });

  const errAdd = addChecklistItem(items, { taskId: "T-201", title: "Should fail", simulateError: true });
  assert.equal(errAdd.code, "SAVE_FAILED");
  assert.equal(items.length, 3); // rolled back / unchanged

  const added = addChecklistItem(items, { taskId: "T-201", title: "Manual check" });
  assert.equal(added.ok, true);
  items = added.data;
  const reordered = reorderChecklistItem(items, items[3].id, "up");
  assert.equal(reordered.ok, true);
  items = reordered.data;
  const edited = updateChecklistItem(items, items[2].id, { title: "Manual edited", completed: true });
  assert.equal(edited.ok, true);
  items = edited.data;
  assert.equal(items.filter((i) => i.source === "AI").length, 2);

  // Fill to 50 and verify 51st rejected
  while (items.length < MAX_CHECKLIST_ITEMS) {
    const r = addChecklistItem(items, { taskId: "T-201", title: `Item ${items.length + 1}` });
    assert.equal(r.ok, true);
    items = r.data;
  }
  assert.equal(addChecklistItem(items, { taskId: "T-201", title: "Item 51" }).code, "CHECKLIST_LIMIT_REACHED");

  const deleted = deleteChecklistItem(items, items[items.length - 1].id);
  assert.equal(deleted.ok, true);
  assert.equal(deleted.data.length, MAX_CHECKLIST_ITEMS - 1);
});

test("GAP-035: self watcher toggle is independent and blocked when archived", () => {
  const self = { userId: "u-tl", name: "Tien Lam", initials: "TL" };
  assert.equal(toggleSelfWatcher([], self, { boardArchived: true }).code, "BOARD_ARCHIVED");
  const sub = toggleSelfWatcher([{ userId: "u-xl", name: "Xuan Le", initials: "XL" }], self);
  assert.equal(sub.ok, true);
  assert.equal(sub.data.watching, true);
  assert.equal(sub.data.watchers.length, 2);
  const unsub = toggleSelfWatcher(sub.data.watchers, self);
  assert.equal(unsub.ok, true);
  assert.equal(unsub.data.watching, false);
  assert.equal(unsub.data.watchers.length, 1);
});

// GAP-036 · Attachments
test("GAP-036: rejects executable/html, checks quota, simulates presign/upload/confirm/expired & idempotent retry", () => {
  assert.equal(
    runSimulatedUploadFlow([], 0, {
      taskId: "T-201",
      clientUploadId: "u1",
      fileName: "evil.html",
      mimeType: "text/html",
      sizeBytes: 100,
      uploadedBy: "TL",
    }).code,
    "UNSUPPORTED_FILE_TYPE",
  );
  assert.equal(
    runSimulatedUploadFlow([], WORKSPACE_STORAGE_QUOTA_BYTES - 10, {
      taskId: "T-201",
      clientUploadId: "u2",
      fileName: "note.txt",
      mimeType: "text/plain",
      sizeBytes: 100,
      uploadedBy: "TL",
    }).code,
    "WORKSPACE_STORAGE_QUOTA_EXCEEDED",
  );
  for (const [stage, code] of [
    ["presign", "PRESIGN_FAILED"],
    ["upload", "UPLOAD_FAILED"],
    ["confirm", "CONFIRM_FAILED"],
    ["expired_url", "PRESIGNED_URL_EXPIRED"],
  ]) {
    assert.equal(
      runSimulatedUploadFlow([], 0, {
        taskId: "T-201",
        clientUploadId: `u-${stage}`,
        fileName: "ok.txt",
        mimeType: "text/plain",
        sizeBytes: 100,
        uploadedBy: "TL",
        failStage: stage,
      }).code,
      code,
    );
  }
  const ok = runSimulatedUploadFlow([], 0, {
    taskId: "T-201",
    clientUploadId: "u-retry",
    fileName: "ok.txt",
    mimeType: "text/plain",
    sizeBytes: 100,
    uploadedBy: "TL",
  });
  assert.equal(ok.ok, true);
  assert.equal(ok.data.deduplicated, false);
  const retry = runSimulatedUploadFlow(ok.data.attachments, 100, {
    taskId: "T-201",
    clientUploadId: "u-retry",
    fileName: "ok.txt",
    mimeType: "text/plain",
    sizeBytes: 100,
    uploadedBy: "TL",
  });
  assert.equal(retry.ok, true);
  assert.equal(retry.data.deduplicated, true);
  assert.equal(retry.data.attachments.length, 1);
});

// GAP-037 · Activity & Presence
test("GAP-037: activity pagination scoped to taskId", () => {
  const entries = createInitialActivity("T-201");
  const p0 = paginateActivity(entries, "T-201", 0, 10);
  assert.equal(p0.items.length, 10);
  assert.equal(p0.hasNext, true);
  const p1 = paginateActivity(entries, "T-201", 1, 10);
  assert.equal(p1.items.length, 4);
  assert.equal(p1.hasNext, false);
  assert.equal(paginateActivity(entries, "T-999", 0, 10).total, 0);
});

test("GAP-037: presence handles join/leave dedupe, disconnect stale, board clear & drops late snapshot", () => {
  let s = createInitialPresenceState("platform");
  const initialCount = s.users.length;
  const user = { userId: "u-new", name: "New User", initials: "NU", color: "bg-rose-600", boardId: "platform" };
  s = reduceBoardPresence(s, { type: "JOIN", boardId: "platform", eventId: "ev-1", user });
  s = reduceBoardPresence(s, { type: "JOIN", boardId: "platform", eventId: "ev-1", user }); // duplicate
  assert.equal(s.users.length, initialCount + 1);

  s = reduceBoardPresence(s, { type: "DISCONNECT", boardId: "platform" });
  assert.equal(s.stale, true);

  // Switch board clears old users and increments requestSeq
  s = reduceBoardPresence(s, { type: "CLEAR", boardId: "growth" });
  assert.equal(s.users.length, 0);
  assert.equal(s.boardId, "growth");

  // Late snapshot from wrong board or old requestSeq is ignored
  s = reduceBoardPresence(s, { type: "SNAPSHOT", boardId: "platform", requestSeq: 99, users: [user] });
  assert.equal(s.users.length, 0);
  s = reduceBoardPresence(s, { type: "SNAPSHOT", boardId: "growth", requestSeq: 0, users: [user] });
  assert.equal(s.users.length, 0);

  // Fresh snapshot accepted
  s = reduceBoardPresence(s, { type: "SNAPSHOT", boardId: "growth", requestSeq: s.requestSeq, users: [{ ...user, boardId: "growth" }] });
  assert.equal(s.stale, false);
  assert.equal(s.users.length, 1);
});

console.log(`\nALL ${passed} BATCH-6 MODEL TESTS PASSED`);
