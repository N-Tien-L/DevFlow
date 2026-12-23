import { useId, useRef, useState } from "react";
import { toast } from "sonner";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { useGallery } from "@/gallery";
import {
  actionTypes, buildTaskFromTemplate, cadences, createRecurring, createRule,
  createTemplate, deleteRecurring, deleteRule, deleteTemplate, runSimulatedRuleEvent,
  triggerRecurringOnce, triggerTypes, updateRecurring, updateRule,
  type ActionType, type Cadence, type TriggerType,
} from "./automation";
import { priorities, types, type Work } from "./model";
import { Choice, Field } from "./Review";
import type { BoardWork } from "./session";

export function AutomationPage({ work, boardId, openTask }: {
  work: BoardWork;
  boardId: string;
  openTask: (id: string) => void;
}) {
  const { t } = useGallery();
  const prefix = useId();
  const seq = useRef(0);
  const [error, setError] = useState("");
  const [tab, setTab] = useState<"rules" | "templates" | "recurring" | "logs">("rules");

  // Rule form
  const [ruleName, setRuleName] = useState("");
  const [triggerType, setTriggerType] = useState<TriggerType>("TASK_MOVED_TO_COLUMN");
  const [triggerValue, setTriggerValue] = useState("review");
  const [actionType, setActionType] = useState<ActionType>("SET_PRIORITY");
  const [actionValue, setActionValue] = useState("high");
  const [lastEventId, setLastEventId] = useState("");

  // Template form
  const [tplName, setTplName] = useState("");
  const [tplPrefix, setTplPrefix] = useState("");
  const [tplPriority, setTplPriority] = useState<Work["priority"]>("medium");
  const [tplType, setTplType] = useState<Work["type"]>("TASK");
  const [tplTitle, setTplTitle] = useState<Record<string, string>>({});

  // Recurring form
  const [recTitle, setRecTitle] = useState("");
  const [recCadence, setRecCadence] = useState<Cadence>("WEEKLY");
  const [recDate, setRecDate] = useState(work.state.date);
  const [lastTickId, setLastTickId] = useState("");

  const board = work.state.boards.find(b => b.id === boardId);
  const canManage = work.state.workspaces.some(w => w.id === board?.workspaceId && (w.role === "OWNER" || w.role === "ADMIN"));
  if (!board) return null;

  const rules = work.automation.rules.filter(r => r.boardId === boardId);
  const templates = work.automation.templates.filter(item => item.boardId === boardId);
  const recurring = work.automation.recurring.filter(r => r.boardId === boardId);
  const executions = work.automation.executions.filter(e => e.boardId === boardId);
  const readOnly = board.archived;

  function run(fn: () => void, okMsg?: string) {
    try {
      fn();
      setError("");
      if (okMsg) toast.success(okMsg);
    } catch (reason) {
      setError((reason as Error).message);
    }
  }

  return (
    <section className="min-w-0 space-y-4" data-automation-page>
      <header className="flex flex-wrap items-start justify-between gap-2">
        <div>
          <h2 className="text-2xl font-bold">{t("Tự động hóa", "Automation")}</h2>
          <p className="text-sm text-muted-foreground">
            {board.name} · {t("Mô phỏng cục bộ (không chạy scheduler thật)", "Local simulation (no real scheduler)")}
          </p>
        </div>
        <div className="flex flex-wrap gap-1 rounded-xl border bg-muted p-1">
          {([
            ["rules", t("Quy tắc", "Rules")],
            ["templates", t("Mẫu task", "Templates")],
            ["recurring", t("Lịch lặp", "Recurring")],
            ["logs", t("Nhật ký", "Executions")],
          ] as const).map(([key, label]) => (
            <Button key={key} size="sm" variant={tab === key ? "outline" : "ghost"} aria-pressed={tab === key} onClick={() => setTab(key)}>
              {label}
            </Button>
          ))}
        </div>
      </header>

      {error && <p role="alert" className="rounded-lg border border-destructive/40 bg-destructive/10 px-3 py-2 text-sm text-destructive">{error}</p>}

      {tab === "rules" && (
        <div className="space-y-4">
          {canManage && !readOnly && (
            <form className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,10rem),1fr))] items-end gap-3 rounded-xl border bg-card p-4"
              onSubmit={e => {
                e.preventDefault();
                run(() => {
                  work.setAutomation(createRule(work.state, work.automation, boardId, {
                    id: `${prefix}-rule-${++seq.current}`,
                    name: ruleName,
                    triggerType, triggerValue, actionType, actionValue, enabled: true,
                  }));
                  setRuleName("");
                }, t("Đã tạo quy tắc.", "Rule created."));
              }}>
              <Field label={t("Tên quy tắc", "Rule name")}><Input required maxLength={120} value={ruleName} onChange={e => setRuleName(e.target.value)} /></Field>
              <Choice label={t("Sự kiện", "Trigger")} value={triggerType} options={triggerTypes.map(v => [v, v] as const)} change={v => setTriggerType(v as TriggerType)} />
              <Field label={t("Điều kiện", "Condition")}><Input value={triggerValue} onChange={e => setTriggerValue(e.target.value)} placeholder="review" /></Field>
              <Choice label={t("Hành động", "Action")} value={actionType} options={actionTypes.map(v => [v, v] as const)} change={v => setActionType(v as ActionType)} />
              <Field label={t("Giá trị", "Value")}><Input value={actionValue} onChange={e => setActionValue(e.target.value)} placeholder="high" /></Field>
              <Button type="submit">{t("Thêm quy tắc", "Add rule")}</Button>
            </form>
          )}
          {!canManage && <p className="text-xs text-muted-foreground">{t("MEMBER chỉ xem quy tắc, không thể sửa định nghĩa.", "MEMBER can view rules but cannot modify definitions.")}</p>}
          <ul className="divide-y rounded-xl border bg-card">
            {rules.length === 0 && <li className="p-4 text-sm text-muted-foreground">{t("Chưa có quy tắc.", "No rules yet.")}</li>}
            {rules.map(rule => (
              <li key={rule.id} className="flex flex-wrap items-center justify-between gap-2 p-3 text-sm">
                <div className="min-w-0">
                  <div className="flex flex-wrap items-center gap-2">
                    <strong>{rule.name}</strong>
                    <Badge variant={rule.enabled ? "default" : "secondary"}>{rule.enabled ? t("Bật", "Enabled") : t("Tắt", "Disabled")}</Badge>
                  </div>
                  <p className="text-xs text-muted-foreground">{rule.triggerType} ({rule.triggerValue || "*"}) → {rule.actionType} ({rule.actionValue || "default"})</p>
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {!readOnly && (
                    <Button size="sm" variant="outline" onClick={() => run(() => {
                      const taskId = work.state.tasks.find(tk => tk.boardId === boardId && !tk.archived)?.id;
                      if (!taskId) throw new Error("TASK_NOT_FOUND");
                      const evtId = `${prefix}-evt-${++seq.current}`;
                      setLastEventId(evtId);
                      const res = runSimulatedRuleEvent(work.state, work.automation, boardId, { eventId: evtId, ruleId: rule.id, taskId });
                      work.setAutomation(res.auto);
                    }, t("Đã mô phỏng chạy quy tắc.", "Simulated rule run."))}>{t("Chạy thử", "Simulate")}</Button>
                  )}
                  {!readOnly && lastEventId && (
                    <Button size="sm" variant="ghost" onClick={() => run(() => {
                      const taskId = work.state.tasks.find(tk => tk.boardId === boardId && !tk.archived)?.id ?? "";
                      const res = runSimulatedRuleEvent(work.state, work.automation, boardId, { eventId: lastEventId, ruleId: rule.id, taskId });
                      work.setAutomation(res.auto);
                      toast.info(res.duplicate ? t("Đã bỏ qua sự kiện trùng (idempotent).", "Duplicate event skipped (idempotent).") : t("Đã chạy sự kiện.", "Event executed."));
                    })}>{t("Gửi lại sự kiện cuối", "Replay last event")}</Button>
                  )}
                  {canManage && !readOnly && (
                    <>
                      <Button size="sm" variant="outline" onClick={() => run(() => {
                        work.setAutomation(updateRule(work.state, work.automation, boardId, rule.id, { enabled: !rule.enabled }));
                      })}>{rule.enabled ? t("Tắt", "Disable") : t("Bật", "Enable")}</Button>
                      <Button size="sm" variant="ghost" onClick={() => run(() => {
                        work.setAutomation(deleteRule(work.state, work.automation, boardId, rule.id));
                      })}>{t("Xóa", "Delete")}</Button>
                    </>
                  )}
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}

      {tab === "templates" && (
        <div className="space-y-4">
          {canManage && !readOnly && (
            <form className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,10rem),1fr))] items-end gap-3 rounded-xl border bg-card p-4"
              onSubmit={e => {
                e.preventDefault();
                run(() => {
                  work.setAutomation(createTemplate(work.state, work.automation, boardId, {
                    id: `${prefix}-tpl-${++seq.current}`,
                    name: tplName,
                    titlePrefix: tplPrefix,
                    description: "",
                    defaultPriority: tplPriority,
                    defaultType: tplType,
                    defaultTag: "board",
                    checklist: [],
                  }));
                  setTplName(""); setTplPrefix("");
                }, t("Đã tạo mẫu task.", "Template created."));
              }}>
              <Field label={t("Tên mẫu", "Template name")}><Input required maxLength={120} value={tplName} onChange={e => setTplName(e.target.value)} /></Field>
              <Field label={t("Tiền tố tiêu đề", "Title prefix")}><Input maxLength={80} value={tplPrefix} onChange={e => setTplPrefix(e.target.value)} placeholder="[Task] " /></Field>
              <Choice label={t("Ưu tiên mặc định", "Default priority")} value={tplPriority} options={priorities.map(v => [v, v] as const)} change={v => setTplPriority(v as Work["priority"])} />
              <Choice label={t("Loại mặc định", "Default type")} value={tplType} options={types.map(v => [v, v] as const)} change={v => setTplType(v as Work["type"])} />
              <Button type="submit">{t("Tạo mẫu", "Create template")}</Button>
            </form>
          )}
          <ul className="grid gap-3 md:grid-cols-2">
            {templates.map(tpl => (
              <li key={tpl.id} className="space-y-3 rounded-xl border bg-card p-4">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <strong className="mr-2">{tpl.name}</strong>
                    <Badge variant="outline">{tpl.builtInKey ? t("Có sẵn", "Built-in") : t("Tự tạo", "Custom")}</Badge>
                  </div>
                  {canManage && !readOnly && !tpl.builtInKey && (
                    <Button size="sm" variant="ghost" onClick={() => run(() => {
                      work.setAutomation(deleteTemplate(work.state, work.automation, boardId, tpl.id));
                    })}>{t("Xóa", "Delete")}</Button>
                  )}
                </div>
                <p className="text-xs text-muted-foreground">{tpl.defaultType} · {tpl.defaultPriority} · tag: {tpl.defaultTag}</p>
                {!readOnly && board.columns[0] && (
                  <div className="flex flex-wrap gap-2">
                    <Input className="min-w-36 flex-1" placeholder={t("Tiêu đề task mới (tùy chọn)", "New task title (optional)")}
                      value={tplTitle[tpl.id] ?? ""}
                      onChange={e => setTplTitle(prev => ({ ...prev, [tpl.id]: e.target.value }))} />
                    <Button size="sm" onClick={() => run(() => {
                      const newId = work.nextTaskId();
                      const created = buildTaskFromTemplate(work.state, work.automation, boardId, tpl.id, board.columns[0].id, newId, tplTitle[tpl.id]);
                      work.addTask(boardId, created);
                      setTplTitle(prev => ({ ...prev, [tpl.id]: "" }));
                      toast.success(t(`Đã tạo ${newId} từ mẫu ${tpl.name}.`, `Created ${newId} from ${tpl.name}.`));
                      openTask(newId);
                    })}>{t("Tạo task", "Create task")}</Button>
                  </div>
                )}
              </li>
            ))}
          </ul>
        </div>
      )}

      {tab === "recurring" && (
        <div className="space-y-4">
          {canManage && !readOnly && (
            <form className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,10rem),1fr))] items-end gap-3 rounded-xl border bg-card p-4"
              onSubmit={e => {
                e.preventDefault();
                run(() => {
                  if (!board.columns[0]) throw new Error("COLUMN_NOT_FOUND");
                  work.setAutomation(createRecurring(work.state, work.automation, boardId, {
                    id: `${prefix}-rec-${++seq.current}`,
                    title: recTitle,
                    cadence: recCadence,
                    columnId: board.columns[0].id,
                    owner: "TL",
                    priority: "medium",
                    nextRunDate: recDate,
                    enabled: true,
                  }));
                  setRecTitle("");
                }, t("Đã thêm lịch lặp.", "Recurring schedule added."));
              }}>
              <Field label={t("Tiêu đề công việc lặp", "Recurring task title")}><Input required maxLength={255} value={recTitle} onChange={e => setRecTitle(e.target.value)} /></Field>
              <Choice label={t("Chu kỳ", "Cadence")} value={recCadence} options={cadences.map(v => [v, v] as const)} change={v => setRecCadence(v as Cadence)} />
              <Field label={t("Ngày chạy tiếp", "Next run date")}><Input type="date" required value={recDate} onChange={e => setRecDate(e.target.value)} /></Field>
              <Button type="submit">{t("Thêm lịch lặp", "Add schedule")}</Button>
            </form>
          )}
          <ul className="divide-y rounded-xl border bg-card">
            {recurring.length === 0 && <li className="p-4 text-sm text-muted-foreground">{t("Chưa có lịch lặp.", "No recurring schedules yet.")}</li>}
            {recurring.map(item => (
              <li key={item.id} className="flex flex-wrap items-center justify-between gap-2 p-3 text-sm">
                <div>
                  <div className="flex flex-wrap items-center gap-2">
                    <strong>{item.title}</strong>
                    <Badge variant="outline">{item.cadence}</Badge>
                    <Badge variant={item.enabled ? "default" : "secondary"}>{item.enabled ? t("Bật", "Enabled") : t("Tắt", "Disabled")}</Badge>
                  </div>
                  <p className="text-xs text-muted-foreground tabular-nums">{t("Chạy kế tiếp:", "Next run:")} {item.nextRunDate}</p>
                </div>
                {canManage && !readOnly && (
                  <div className="flex flex-wrap gap-1.5">
                    <Button size="sm" variant="outline" disabled={!item.enabled} onClick={() => run(() => {
                      const evtId = `${prefix}-tick-${++seq.current}`;
                      setLastTickId(evtId);
                      const newId = work.nextTaskId();
                      const res = triggerRecurringOnce(work.state, work.automation, boardId, item.id, evtId, newId);
                      work.setAutomation(res.auto);
                      if (res.task) work.addTask(boardId, res.task);
                    }, t("Đã mô phỏng tạo task từ lịch lặp.", "Simulated recurring task creation."))}>{t("Chạy thử", "Simulate tick")}</Button>
                    {lastTickId && (
                      <Button size="sm" variant="ghost" onClick={() => run(() => {
                        const res = triggerRecurringOnce(work.state, work.automation, boardId, item.id, lastTickId, work.nextTaskId());
                        work.setAutomation(res.auto);
                        toast.info(res.duplicate ? t("Bỏ qua tick trùng (không tạo task lặp).", "Duplicate tick skipped.") : t("Đã tạo task.", "Task created."));
                      })}>{t("Retry tick cuối", "Replay last tick")}</Button>
                    )}
                    <Button size="sm" variant="outline" onClick={() => run(() => {
                      work.setAutomation(updateRecurring(work.state, work.automation, boardId, item.id, { enabled: !item.enabled }));
                    })}>{item.enabled ? t("Tắt", "Disable") : t("Bật", "Enable")}</Button>
                    <Button size="sm" variant="ghost" onClick={() => run(() => {
                      work.setAutomation(deleteRecurring(work.state, work.automation, boardId, item.id));
                    })}>{t("Xóa", "Delete")}</Button>
                  </div>
                )}
              </li>
            ))}
          </ul>
        </div>
      )}

      {tab === "logs" && (
        <ul className="divide-y rounded-xl border bg-card" data-execution-log>
          {executions.length === 0 && <li className="p-4 text-sm text-muted-foreground">{t("Chưa có lần chạy nào.", "No executions recorded.")}</li>}
          {executions.map(exec => (
            <li key={exec.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm">
              <div>
                <strong>{exec.ruleName}</strong> · <span className="font-mono text-xs">{exec.taskId}</span>
                <p className="text-xs text-muted-foreground">{exec.message} · event: {exec.eventId}</p>
              </div>
              <div className="flex items-center gap-2">
                <Badge variant={exec.status === "SUCCESS" ? "default" : "secondary"}>{exec.status}</Badge>
                <time className="text-xs text-muted-foreground tabular-nums">{exec.executedAt}</time>
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
