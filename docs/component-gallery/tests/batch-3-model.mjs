import assert from "node:assert/strict";
import test from "node:test";
import { initialTasks } from "../src/fixtures.ts";
import { sampleWorkspaces } from "../src/product/workspace/model.ts";
import { fixture, mutate, list, preview, insights } from "../src/product/board-review/model.ts";

const date = "2026-12-22";
const seed = () => fixture(sampleWorkspaces(), initialTasks, date);
const change = (state, action, board = "platform") => mutate(state, board, action);
const ids = result => result.rows.map(task => task.id);

test("019 · column mutations are atomic and WIP is advisory", () => {
  const state = seed();
  assert.throws(() => change(state, { kind: "removeColumn", id: "backlog" }), /COLUMN_NOT_EMPTY/);
  assert.equal(state.tasks.find(task => task.id === "T-201").columnId, "backlog");
  let next = change(state, { kind: "column", id: "qa", name: "QA", status: "IN_REVIEW", wip: 1 });
  next = change(next, { kind: "reorder", id: "qa", position: 0 });
  assert.equal(next.boards[0].columns[0].id, "qa");
  next = change(next, { kind: "bulk", token: "wip", ids: ["T-201", "T-198"], command: { kind: "move", columnId: "qa" } });
  assert.equal(next.receipts.wip.results.filter(r => r.warning === "WIP_EXCEEDED").length, 1);
  assert.equal(list(next, { boardId: "platform" }).rows.filter(task => task.columnId === "qa").length, 2);
});

test("020 · archive is read-only, restore is flag-only, delete repairs routing", () => {
  let state = seed();
  state = change(state, { kind: "archive", archived: true });
  assert.throws(() => change(state, { kind: "edit", name: "Changed", description: "" }), /BOARD_ARCHIVED/);
  assert.equal(list(state, { mine: true, workspaceId: "devflow" }).rows.some(task => task.boardId === "platform"), false);
  state = change(state, { kind: "archive", archived: false });
  assert.equal(state.boards[0].name, "Platform");
  assert.throws(() => change(state, { kind: "delete", name: "platform" }), /NAME_MISMATCH/);
  state = change(state, { kind: "delete", name: "Platform" });
  assert.equal(state.workspaces[0].defaultBoardId, "mobile");
  assert.throws(() => list(state, { boardId: "platform" }), /NOT_FOUND/);
  state = change(state, { kind: "delete", name: "Mobile" }, "mobile");
  assert.equal(state.workspaces[0].defaultBoardId, null);
});

test("021 · presets scope permissions and updates preserve filter and order", () => {
  let state = seed();
  const criteria = { owner: "TL", priority: "high", due: "OVERDUE", text: "T-", label: "board", type: "TASK", blocked: false };
  const query = { boardId: "platform", criteria, sort: "key", descending: true };
  assert.deepEqual(ids(list(state, query)), ["T-201"]);
  state = change(state, { kind: "bulk", token: "priority", ids: ["T-196"], command: { kind: "priority", value: "high" } });
  state = change(state, { kind: "realtime", id: "T-196", due: date.slice(0, 8) + "20" });
  assert.deepEqual(ids(list(state, query)), ["T-201", "T-196"]);
  assert.throws(() => change(state, { kind: "preset", id: "shared", name: "Shared", scope: "BOARD", criteria }, "design"), /FORBIDDEN/);
  state = change(state, { kind: "preset", id: "mine", name: "Mine", scope: "PERSONAL", criteria }, "design");
  assert.equal(state.boards.find(b => b.id === "design").presets[0].id, "mine");
});

test("022 · partial batch, replay, permission change, retry, and server limits", () => {
  const command = { kind: "priority", value: "low" };
  let state = seed();
  assert.throws(() => preview(state, "platform", Array(51).fill("T-201"), command), /BULK_LIMIT_EXCEEDED/);
  const action = { kind: "bulk", token: "one", ids: ["T-201", "T-181"], command };
  assert.equal(preview(state, "platform", action.ids, command).ids.length, 2);
  state.workspaces[0].role = undefined;
  assert.throws(() => change(state, action), /NOT_FOUND/);
  state.workspaces[0].role = "ADMIN";
  state = change(state, { ...action, unavailableId: "T-181" });
  assert.deepEqual(state.receipts.one.results.map(result => result.ok), [true, false]);
  assert.equal(change(state, action), state);
  state = change(state, { ...action, token: "retry", ids: ["T-181"] });
  assert.equal(state.receipts.retry.results[0].ok, true);
});

test("017 · assigned active tasks span two boards and support date bounds and paging", () => {
  const query = { mine: true, workspaceId: "devflow", sort: "due", size: 2 };
  const state = seed();
  assert.ok(list(state, query).total > 2);
  assert.notDeepEqual(ids(list(state, query)), ids(list(state, { ...query, page: 1 })));
  const all = list(state, { ...query, size: 50 }).rows;
  assert.deepEqual(new Set(all.map(task => task.boardId)), new Set(["platform", "mobile"]));
  assert.ok(all.every(task => task.owner === "TL"));
  assert.deepEqual(ids(list(state, { ...query, status: "DONE", dueFrom: "2026-12-16", dueTo: "2026-12-16" })), ["T-165"]);
  assert.throws(() => list(state, { ...query, dueFrom: date, dueTo: "2026-12-01" }), /INVALID_DATE_RANGE/);
});

test("018 · activity and drill-down use one board and distinguish absent source", () => {
  let state = seed();
  const command = { kind: "archive", archived: true };
  state = change(state, { kind: "bulk", token: "archive", ids: ["T-201"], command });
  const result = insights(state, "platform", 7, 0, 1);
  assert.equal(result.total, list(state, { boardId: "platform", size: 50 }).total);
  assert.equal(result.ids.includes("T-201"), false);
  assert.equal(result.activity[0].taskId, "T-201");
  assert.deepEqual(insights(state, "design", 7, 0, 1), { available: false });
});

test("021 · a saved multi-label preset uses OR within labels and AND across criteria", () => {
  let state = seed();
  const criteria = { labelIds: ["board", "ai", "board"], priority: "high" };
  state = change(state, { kind: "preset", id: "label-mix", name: "Board or AI", scope: "BOARD", criteria });
  const [preset] = state.boards[0].presets;
  assert.deepEqual(preset.criteria.labelIds, ["board", "ai"]);
  assert.deepEqual(ids(list(state, { boardId: "platform", criteria: preset.criteria })).sort(), ["T-181", "T-201", "T-206", "T-208"]);
  assert.deepEqual(ids(list(state, { boardId: "platform", criteria: { labelIds: ["missing"], priority: "high" } })), []);
  assert.throws(() => change(state, { kind: "preset", id: "bad", name: "Bad", scope: "BOARD",
    criteria: { labelIds: Array.from({ length: 21 }, (_, n) => "label-" + n) } }), /INVALID_FILTER_CRITERIA/);
});
