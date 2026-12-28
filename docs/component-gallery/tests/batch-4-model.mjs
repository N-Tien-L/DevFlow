import assert from "node:assert/strict";
import { initialTasks } from "../src/fixtures.ts";
import { sampleWorkspaces } from "../src/product/workspace/model.ts";
import { fixture, list, mutate } from "../src/product/board-review/model.ts";
import {
  addDaysIso, assignTasksToSprint, completeSprint, createSprint,
  getBoardBacklog, removeTaskFromSprint, reorderBacklog, seedPlanning,
  startSprint, updateSprint, validateScheduleUpdate,
} from "../src/product/board-review/planning.ts";
import {
  createCustomField, deleteCustomField, seedCustomFields,
  setTaskCustomFields, updateCustomField,
} from "../src/product/board-review/customFields.ts";
import {
  buildTaskFromTemplate, checkRecurrence, createRecurring, createRule, createTemplate,
  deleteTemplate, firstRun, nextRunAfter, runSimulatedRuleEvent, seedAutomation,
  triggerRecurringOnce, updateRule,
} from "../src/product/board-review/automation.ts";
import { computeBoardReport } from "../src/product/board-review/reports.ts";
import {
  buildBoardCsv, buildBoardPdf, encodeCsvCell, getExportScope, sanitizeFilenameSlug,
} from "../src/product/board-review/export.ts";

const asOf = "2026-12-22";
const base = fixture(sampleWorkspaces(), initialTasks, asOf);

const memberOf = (state, boardId, role) => ({
  ...state,
  workspaces: state.workspaces.map(space =>
    state.boards.some(b => b.id === boardId && b.workspaceId === space.id)
      ? { ...space, role }
      : space,
  ),
});

let passed = 0;
function test(name, fn) {
  fn();
  passed += 1;
  console.log(`PASS ${name}`);
}

test("GAP-021: OVERDUE excludes DONE and custom DONE columns, keeps TODAY/THIS_WEEK", () => {
  const doneCols = base.boards.find(b => b.id === "platform").columns.filter(c => c.status === "DONE").map(c => c.id);
  const overdue = list(base, { boardId: "platform", criteria: { due: "OVERDUE" }, size: 50 });
  assert.deepEqual(overdue.rows.filter(t => doneCols.includes(t.columnId)), []);
  assert.ok(overdue.rows.some(t => t.id === "T-201"));

  let s = mutate(base, "platform", { kind: "column", id: "shipped", name: "Shipped", status: "DONE", wip: null });
  s = mutate(s, "platform", { kind: "bulk", token: "m1", ids: ["T-201"], command: { kind: "move", columnId: "shipped" } });
  assert.equal(list(s, { boardId: "platform", criteria: { due: "OVERDUE" }, size: 50 }).rows.some(t => t.id === "T-201"), false);
  s = mutate(s, "platform", { kind: "bulk", token: "m2", ids: ["T-201"], command: { kind: "move", columnId: "progress" } });
  assert.equal(list(s, { boardId: "platform", criteria: { due: "OVERDUE" }, size: 50 }).rows.some(t => t.id === "T-201"), true);

  assert.equal(list(base, { boardId: "platform", criteria: { due: "TODAY" }, size: 50 }).total, 2);
  assert.equal(list(base, { boardId: "platform", criteria: { due: "THIS_WEEK" }, size: 50 }).total, 6);
  const noDue = list(base, { boardId: "platform", criteria: { due: "OVERDUE" }, size: 50 }).rows.every(t => !!t.due);
  assert.equal(noDue, true);
});

test("GAP-023: backlog ranking, single active sprint, complete destination, conflict & completed immutability", () => {
  let planning = seedPlanning(base);
  const bl = getBoardBacklog(base, planning, "platform");
  assert.ok(bl.length >= 2);
  const [first, second] = bl;
  planning = reorderBacklog(base, planning, "platform", second.id, 0);
  assert.equal(getBoardBacklog(base, planning, "platform")[0].id, second.id);

  // Create planned sprint and assign task
  planning = createSprint(base, planning, "platform", { id: "sp-new", name: "Sprint 16", goal: "Polish" });
  planning = updateSprint(base, planning, "platform", "sp-new", { startDate: "2027-01-15", endDate: "2027-01-29" });
  planning = assignTasksToSprint(base, planning, "platform", "sp-new", [second.id]);
  assert.equal(getBoardBacklog(base, planning, "platform").some(t => t.id === second.id), false);

  // Cannot start second active sprint
  assert.throws(() => startSprint(base, planning, "platform", "sprint-15"), /ACTIVE_SPRINT_EXISTS/);

  // Version conflict check
  assert.throws(() => createSprint(base, planning, "platform", { id: "sp-bad", name: "X" }, planning.version - 1), /CONFLICT/);

  // Complete active sprint -> unfinished move to sprint-15
  const completed = completeSprint(base, planning, "platform", "sprint-14", "sprint-15");
  planning = completed.planning;
  assert.ok(completed.movedCount >= 0);
  const sp14 = planning.sprints.find(s => s.id === "sprint-14");
  assert.equal(sp14.status, "COMPLETED");
  assert.equal(sp14.completedAt, asOf);
  assert.throws(() => updateSprint(base, planning, "platform", "sprint-14", { name: "Nope" }), /INVALID_SPRINT_STATE/);
  assert.throws(() => assignTasksToSprint(base, planning, "platform", "sprint-14", [first.id]), /INVALID_SPRINT_STATE/);

  // Remove from planned returns to backlog without losing task
  planning = removeTaskFromSprint(base, planning, "platform", "sp-new", second.id);
  assert.equal(getBoardBacklog(base, planning, "platform").some(t => t.id === second.id), true);

  // Now starting sprint-15 succeeds
  planning = startSprint(base, planning, "platform", "sprint-15");
  assert.equal(planning.sprints.find(s => s.id === "sprint-15").status, "ACTIVE");

  // Archived board blocks mutations
  const archived = mutate(base, "platform", { kind: "archive", archived: true });
  assert.throws(() => createSprint(archived, planning, "platform", { id: "sp-arch", name: "Arch" }), /BOARD_ARCHIVED/);
  // Lost permission blocks access
  const lost = memberOf(base, "platform", undefined);
  assert.throws(() => getBoardBacklog(lost, planning, "platform"), /NOT_FOUND/);
});

test("GAP-024: schedule validation blocks reversed ranges and handles month boundary", () => {
  const ok = validateScheduleUpdate(base, "platform", "T-201", "2026-12-31", "2027-01-03");
  assert.deepEqual(ok, { start: "2026-12-31", due: "2027-01-03" });
  const cleared = validateScheduleUpdate(base, "platform", "T-201", "2026-12-31", null);
  assert.deepEqual(cleared, { start: "2026-12-31", due: null });
  assert.throws(() => validateScheduleUpdate(base, "platform", "T-201", "2026-12-25", "2026-12-20"), /INVALID_DATE_RANGE/);
  assert.throws(() => validateScheduleUpdate(base, "platform", "T-201", "2026-02-30", null), /INVALID_START_DATE/);
  const archived = mutate(base, "platform", { kind: "archive", archived: true });
  assert.throws(() => validateScheduleUpdate(archived, "platform", "T-201", "2026-12-22", "2026-12-25"), /BOARD_ARCHIVED/);
});

test("GAP-027: custom fields roles, 0/empty, type/option errors, deleted field preserves valid values", () => {
  let cf = seedCustomFields(base);
  const memberState = memberOf(base, "platform", "MEMBER");

  // Member cannot define/delete/update fields
  assert.throws(() => createCustomField(memberState, cf, "platform", { id: "cf-x", name: "X", fieldType: "TEXT" }), /FORBIDDEN/);
  assert.throws(() => updateCustomField(memberState, cf, "platform", "cf-notes", { name: "Y" }), /FORBIDDEN/);
  assert.throws(() => deleteCustomField(memberState, cf, "platform", "cf-notes"), /FORBIDDEN/);

  // Member CAN set valid value including 0
  cf = setTaskCustomFields(memberState, cf, "platform", "T-201", { "cf-estimate-hours": 0, "cf-notes": "" });
  assert.equal(cf.values["T-201"]["cf-estimate-hours"], 0);
  assert.equal(cf.values["T-201"]["cf-notes"], undefined);

  // Invalid number / stale SELECT / invalid DATE do NOT overwrite existing valid value
  assert.throws(() => setTaskCustomFields(memberState, cf, "platform", "T-201", { "cf-estimate-hours": "abc" }), /INVALID_FIELD_VALUE/);
  assert.throws(() => setTaskCustomFields(memberState, cf, "platform", "T-201", { "cf-component": "retired-opt" }), /INVALID_SELECT_OPTION/);
  assert.throws(() => setTaskCustomFields(memberState, cf, "platform", "T-201", { "cf-target-date": "2026-13-40" }), /INVALID_FIELD_VALUE/);
  assert.equal(cf.values["T-201"]["cf-estimate-hours"], 0);

  // Field deleted while form open rejects atomically
  cf = deleteCustomField(base, cf, "platform", "cf-notes");
  assert.throws(() => setTaskCustomFields(memberState, cf, "platform", "T-201", { "cf-estimate-hours": 8, "cf-notes": "stale" }), /CUSTOM_FIELD_NOT_FOUND/);
  assert.equal(cf.values["T-201"]["cf-estimate-hours"], 0);
});

test("GAP-026: automation rules, idempotent replay, templates, recurring cadence math", () => {
  let auto = seedAutomation(base);
  const memberState = memberOf(base, "platform", "MEMBER");

  // Member cannot mutate rules/templates/recurring
  assert.throws(() => createRule(memberState, auto, "platform", {
    id: "r-m", name: "No", triggerType: "TASK_CREATED", triggerValue: "", actionType: "SET_PRIORITY", actionValue: "low", enabled: true,
  }), /FORBIDDEN/);
  assert.throws(() => createTemplate(memberState, auto, "platform", {
    id: "t-m", name: "No", description: "", defaultPriority: "low", defaultType: "TASK", defaultPoints: null, checklist: [],
  }), /FORBIDDEN/);

  // Built-in template cannot be deleted
  assert.throws(() => deleteTemplate(base, auto, "platform", "builtin-platform-bug"), /BUILT_IN_TEMPLATE_IMMUTABLE/);

  // Member CAN create task from template
  const created = buildTaskFromTemplate(memberState, auto, "platform", "builtin-platform-bug", "backlog", "T-999", "Fix crash");
  assert.equal(created.id, "T-999");
  assert.equal(created.type, "BUG");
  assert.equal(created.priority, "high");

  // Rule event replay is idempotent
  const r1 = runSimulatedRuleEvent(memberState, auto, "platform", { eventId: "evt-abc", ruleId: "rule-review-priority", taskId: "T-201" });
  assert.equal(r1.duplicate, false);
  const r2 = runSimulatedRuleEvent(memberState, r1.auto, "platform", { eventId: "evt-abc", ruleId: "rule-review-priority", taskId: "T-201" });
  assert.equal(r2.duplicate, true);
  assert.equal(r2.auto.executions.length, r1.auto.executions.length);

  // Rule toggle
  auto = updateRule(base, r2.auto, "platform", "rule-review-priority", { enabled: false });
  assert.equal(auto.rules.find(r => r.id === "rule-review-priority").enabled, false);

  // Recurring cadence math
  assert.equal(nextRunAfter("2027-01-28", { cadence: "MONTHLY", interval: 1, dayOfWeek: null, dayOfMonth: 28 }), "2027-02-28");
  assert.equal(nextRunAfter("2026-12-22", { cadence: "WEEKLY", interval: 2, dayOfWeek: 2, dayOfMonth: null }), "2027-01-05");
  assert.equal(nextRunAfter("2026-12-31", { cadence: "DAILY", interval: 1, dayOfWeek: null, dayOfMonth: null }), "2027-01-01");

  // Contract rules: triggers and actions need a value that exists, recurrence stays in range
  const rule = { id: "r-x", name: "Rule", triggerType: "TASK_ASSIGNED", triggerValue: "", actionType: "ADD_COMMENT", actionValue: "Hi", enabled: true };
  assert.equal(createRule(base, auto, "platform", rule).rules[0].id, "r-x");
  assert.throws(() => createRule(base, auto, "platform", { ...rule, triggerType: "TASK_MOVED_TO_COLUMN" }), /INVALID_TRIGGER_CONFIG/);
  assert.throws(() => createRule(base, auto, "platform", { ...rule, actionType: "MOVE_TO_COLUMN", actionValue: "gone" }), /INVALID_ACTION_CONFIG/);
  assert.throws(() => createRule(base, auto, "platform", { ...rule, actionValue: "x".repeat(1001) }), /INVALID_ACTION_CONFIG/);
  assert.throws(() => updateRule(base, auto, "platform", "rule-review-priority", { actionType: "ADD_LABEL", actionValue: "" }), /INVALID_ACTION_CONFIG/);
  const schedule = { cadence: "MONTHLY", interval: 1, dayOfWeek: null, dayOfMonth: 28 };
  checkRecurrence(schedule);
  for (const bad of [{ ...schedule, dayOfMonth: 29 }, { ...schedule, dayOfWeek: 1 }, { ...schedule, interval: 13 },
    { cadence: "DAILY", interval: 31, dayOfWeek: null, dayOfMonth: null }, { cadence: "WEEKLY", interval: 1, dayOfWeek: null, dayOfMonth: null }])
    assert.throws(() => checkRecurrence(bad), /INVALID_RECURRENCE_CONFIG/);
  // An empty date runs on the next matching day, never today (2026-12-22 is a Tuesday)
  assert.equal(firstRun("2026-12-22", { cadence: "WEEKLY", interval: 1, dayOfWeek: 2, dayOfMonth: null }), "2026-12-29");
  assert.equal(firstRun("2026-12-22", { cadence: "MONTHLY", interval: 1, dayOfWeek: null, dayOfMonth: 5 }), "2027-01-05");
  const template = { id: "t-x", name: "Bug report", description: "", defaultPriority: "low", defaultType: "TASK", defaultPoints: 3, checklist: [] };
  assert.throws(() => createTemplate(base, auto, "platform", template), /TASK_TEMPLATE_NAME_TAKEN/);
  assert.throws(() => createTemplate(base, auto, "platform", { ...template, name: "Ops", checklist: Array(21).fill("x") }), /TEMPLATE_CHECKLIST_LIMIT_EXCEEDED/);

  // Recurring tick replay is idempotent
  auto = createRecurring(base, auto, "platform", {
    id: "rec-1", title: "Weekly audit", cadence: "WEEKLY", interval: 1, dayOfWeek: 2, dayOfMonth: null, type: "TASK", templateId: null, columnId: "backlog", owner: "TL", priority: "low", nextRunDate: "2026-12-22", enabled: true,
  });
  const tick1 = triggerRecurringOnce(base, auto, "platform", "rec-1", "tick-1", "T-998");
  assert.equal(tick1.duplicate, false);
  assert.equal(tick1.task.id, "T-998");
  const tick2 = triggerRecurringOnce(base, tick1.auto, "platform", "rec-1", "tick-1", "T-997");
  assert.equal(tick2.duplicate, true);
  assert.equal(tick2.task, null);
});

test("GAP-025: reports distinguish missing source from 0 and compute thresholds accurately", () => {
  const planning = seedPlanning(base);
  const designReport = computeBoardReport(base, planning, "design");
  assert.equal(designReport.available, false);
  assert.equal(designReport.reason, "MISSING_SOURCE");

  const report = computeBoardReport(base, planning, "platform", { maxTasks: 2, maxPoints: 5 });
  assert.equal(report.available, true);
  assert.equal(report.scopeCount, base.tasks.filter(t => t.boardId === "platform" && !t.archived).length);
  assert.equal(report.cfd.length, 14);
  assert.equal(report.cfd.at(-1).date, base.date);
  assert.equal(report.cycleTime.histogram.reduce((sum, bucket) => sum + bucket.count, 0), report.cycleTime.sampleSize);
  assert.ok(report.cycleTime.p85Days >= report.cycleTime.medianDays);
  const cfdSum = report.cfd[0].TODO + report.cfd[0].IN_PROGRESS + report.cfd[0].IN_REVIEW + report.cfd[0].DONE;
  assert.equal(cfdSum, report.scopeCount);
  assert.ok(report.workload.some(w => w.overloaded));

  // Hand-check burndown on sprint-14
  const spReport = computeBoardReport(base, planning, "platform", { sprintId: "sprint-14" });
  assert.equal(spReport.available, true);
  assert.ok(spReport.burndown.length > 0);
  assert.equal(spReport.burndown[0].idealPoints, spReport.totalPoints);
  assert.equal(spReport.burndown.at(-1).idealPoints, 0);
  assert.equal(spReport.burndown[0].idealTasks, spReport.scopeCount);
  assert.equal(spReport.burndown.at(-1).actualTasks, null, "future days have no actual value");

  // Invalid threshold rejected
  assert.throws(() => computeBoardReport(base, planning, "platform", { maxTasks: 0 }), /INVALID_THRESHOLD/);

  // Workload matches origin/develop BoardReportsService: excludes DONE and separates unassigned.
  const customState = {
    ...base,
    tasks: [
      ...base.tasks,
      {
        id: "T-990", boardId: "platform", columnId: "done", column: "done",
        title: "Done task", en: "Done task", owner: "ZZ", assigneeIds: ["ZZ"],
        tag: "test", start: "2026-12-01", due: "2026-12-10", priority: "low",
        type: "TASK", points: 8, blocked: false, archived: false,
      },
      {
        id: "T-991", boardId: "platform", columnId: "backlog", column: "backlog",
        title: "Unassigned active", en: "Unassigned active", owner: "", assigneeIds: [],
        tag: "test", start: "2026-12-01", due: "2026-12-10", priority: "medium",
        type: "TASK", points: 3, blocked: false, archived: false,
      },
    ],
  };
  const wlReport = computeBoardReport(customState, planning, "platform", { maxTasks: 2, maxPoints: 5 });
  assert.equal(wlReport.available, true);
  assert.equal(wlReport.workload.some(w => w.owner === "ZZ"), false, "DONE task must be excluded from active workload");
  assert.equal(wlReport.workload.some(w => w.owner === "unassigned"), false, "unassigned must not be listed as a member row");
  assert.ok(wlReport.unassignedTaskCount >= 1);
  assert.ok(wlReport.unassignedStoryPoints >= 3);
  assert.ok(wlReport.unassignedOverdueCount >= 1);
  assert.equal(wlReport.overloadedMemberCount, wlReport.workload.filter(w => w.overloaded).length);
});

test("GAP-028: CSV formula neutralization, BOM, Vietnamese, includeArchived, valid PDF", () => {
  assert.equal(encodeCsvCell("=SUM(A1:A2)"), "'=SUM(A1:A2)");
  assert.equal(encodeCsvCell("  +cmd|' /C calc'!A0"), "'  +cmd|' /C calc'!A0");
  assert.equal(encodeCsvCell("@IMPORTXML()"), "'@IMPORTXML()");
  assert.equal(encodeCsvCell("Tiếng Việt, \"đặc biệt\""), "\"Tiếng Việt, \"\"đặc biệt\"\"\"");
  assert.equal(sanitizeFilenameSlug("Bảng Điều Phối!"), "bang-dieu-phoi");

  let s = mutate(base, "platform", { kind: "bulk", token: "arch-1", ids: ["T-201"], command: { kind: "archive", archived: true } });
  const cf = seedCustomFields(s);
  const scopeActive = getExportScope(s, "platform", false);
  const scopeAll = getExportScope(s, "platform", true);
  assert.equal(scopeAll.count, scopeActive.count + 1);

  const csv = buildBoardCsv(s, cf, "platform", true);
  assert.ok(csv.content.startsWith("\uFEFF"));
  assert.ok(csv.content.includes("T-201"));
  assert.ok(csv.filename.endsWith(".csv"));

  const pdf = buildBoardPdf(s, "platform", false);
  const pdfText = new TextDecoder().decode(pdf.bytes);
  assert.ok(pdfText.startsWith("%PDF-1.4\n"));
  assert.ok(pdfText.includes("xref\n"));
  assert.ok(pdfText.includes("%%EOF\n"));
  assert.ok(pdf.filename.endsWith(".pdf"));
});

test("E2E model chain: template -> custom field -> sprint -> schedule -> complete -> report -> export", () => {
  const auto = seedAutomation(base);
  const task = buildTaskFromTemplate(base, auto, "platform", "builtin-platform-bug", "backlog", "T-777", "Kiểm thử E2E =1+1");
  let s = { ...base, tasks: [task, ...base.tasks] };
  let cf = seedCustomFields(s);
  cf = setTaskCustomFields(s, cf, "platform", "T-777", { "cf-component": "board", "cf-estimate-hours": 0, "cf-notes": "Đạt" });
  let planning = seedPlanning(s);
  planning = assignTasksToSprint(s, planning, "platform", "sprint-14", ["T-777"]);
  const sched = validateScheduleUpdate(s, "platform", "T-777", "2026-12-22", "2027-01-05");
  s = { ...s, tasks: s.tasks.map(t => t.id === "T-777" ? { ...t, ...sched } : t) };
  const done = completeSprint(s, planning, "platform", "sprint-14", "BACKLOG");
  planning = done.planning;
  assert.equal(getBoardBacklog(s, planning, "platform").some(t => t.id === "T-777"), true);
  const report = computeBoardReport(s, planning, "platform");
  assert.equal(report.available, true);
  const csv = buildBoardCsv(s, cf, "platform", false);
  assert.ok(csv.content.includes("T-777"));
  assert.ok(csv.content.includes("Kiểm thử E2E =1+1"));
});

console.log(`\nALL ${passed}/${passed} BATCH-4 MODEL TESTS PASSED`);
