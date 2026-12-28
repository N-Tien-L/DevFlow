import { useId, useRef, useState, type ReactNode } from "react";
import { toast } from "sonner";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { useGallery } from "@/gallery";
import { teamMembers } from "@/sections/shared";
import { DemoOnly } from "../demo-mode";
import { ErrorText } from "../errors";
import { patchTaskCollabSnapshot } from "../task-collaboration/sessionStore";
import {
  actionTypes, buildTaskFromTemplate, cadences, createRecurring, createRule, createTemplate, deleteRecurring,
  deleteRule, deleteTemplate, firstRun, MAX_CHECKLIST_ITEMS, MAX_COMMENT_LENGTH, runSimulatedRuleEvent,
  triggerRecurringOnce, triggerTypes, updateRecurring, updateRule, updateTemplate,
  type ActionType, type AutomationRule, type Cadence, type Recurrence, type RecurringSchedule, type TaskTemplate, type TriggerType,
} from "./automation";
import {
  actionLabels, cadenceLabels, executionLabels, options, priorityLabels, reasonText, statusLabels,
  triggerLabels, typeLabels, valueText, weekdays,
} from "./automationLabels";
import { priorities, statuses, types, type State, type Work } from "./model";
import { Choice, Field } from "./Review";
import type { BoardWork } from "./session";
import { VALID_STORY_POINTS } from "./taskOps";

type Board = State["boards"][number];
type Submit<T> = (input: T) => boolean;

function FormCard({ children, editing, submitLabel, cancel, onSubmit }: {
  children: ReactNode; editing: boolean; submitLabel: string; cancel: () => void; onSubmit: () => void;
}) {
  const { t } = useGallery();
  return <form data-automation-form={editing ? "edit" : "create"} className="space-y-3 rounded-xl border bg-card p-4"
    onSubmit={event => { event.preventDefault(); onSubmit(); }}>
    <div className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,11rem),1fr))] items-start gap-3">{children}</div>
    <div className="flex flex-wrap gap-2">
      <Button type="submit">{editing ? t("Lưu thay đổi", "Save changes") : submitLabel}</Button>
      {editing && <Button type="button" variant="ghost" onClick={cancel}>{t("Hủy", "Cancel")}</Button>}
    </div>
  </form>;
}

function RuleForm({ board, labels, rule, submit, cancel }: {
  board: Board; labels: BoardWork["labelsDeps"]["labels"]; rule?: AutomationRule;
  submit: Submit<Omit<AutomationRule, "id" | "boardId">>; cancel: () => void;
}) {
  const { t } = useGallery();
  const [name, setName] = useState(rule?.name ?? "");
  const [triggerType, setTriggerType] = useState<TriggerType>(rule?.triggerType ?? "TASK_MOVED_TO_COLUMN");
  const [triggerValue, setTriggerValue] = useState(rule?.triggerValue ?? "");
  const [actionType, setActionType] = useState<ActionType>(rule?.actionType ?? "SET_PRIORITY");
  const [actionValue, setActionValue] = useState(rule?.actionValue ?? "");
  const [enabled, setEnabled] = useState(rule?.enabled ?? true);
  const pick = ["", t("Chọn…", "Choose…")] as const;
  const columns = board.columns.map(column => [column.id, column.name] as const);
  const people = teamMembers.map(member => [member.initials, member.name] as const);
  const priority = options(priorityLabels, priorities, t);
  const triggerOptions = triggerType === "TASK_MOVED_TO_COLUMN" ? [pick, ...columns]
    : triggerType === "TASK_MOVED_TO_CATEGORY" ? [pick, ...options(statusLabels, statuses, t)]
      : triggerType === "TASK_PRIORITY_CHANGED" ? [pick, ...priority]
        : triggerType === "TASK_ASSIGNED" ? [["", t("Bất kỳ ai", "Anyone")] as const, ...people] : null;
  const actionOptions = actionType === "MOVE_TO_COLUMN" ? columns : actionType === "SET_PRIORITY" ? priority
    : actionType === "ASSIGN_USER" ? people : labels.map(label => [label.id, label.name] as const);
  return <FormCard editing={!!rule} submitLabel={t("Thêm quy tắc", "Add rule")} cancel={cancel} onSubmit={() => {
    if (submit({ name, triggerType, triggerValue, actionType, actionValue, enabled }) && !rule) { setName(""); setTriggerValue(""); setActionValue(""); }
  }}>
    <Field label={t("Tên quy tắc", "Rule name")}><Input required maxLength={120} value={name} onChange={event => setName(event.target.value)}/></Field>
    <Choice label={t("Sự kiện", "Trigger")} value={triggerType} options={options(triggerLabels, triggerTypes, t)}
      change={value => { setTriggerType(value as TriggerType); setTriggerValue(""); }}/>
    {triggerOptions && <Choice label={t("Điều kiện", "Condition")} value={triggerValue} options={triggerOptions} change={setTriggerValue}/>}
    <Choice label={t("Hành động", "Action")} value={actionType} options={options(actionLabels, actionTypes, t)}
      change={value => { setActionType(value as ActionType); setActionValue(""); }}/>
    {actionType === "ADD_COMMENT"
      ? <Field label={t("Nội dung bình luận", "Comment")}>
        <Textarea required maxLength={MAX_COMMENT_LENGTH} rows={2} value={actionValue} onChange={event => setActionValue(event.target.value)}/>
        <span className="text-xs font-normal text-muted-foreground tabular-nums">{actionValue.length}/{MAX_COMMENT_LENGTH}</span>
      </Field>
      : <Choice label={t("Giá trị", "Value")} value={actionValue} options={[pick, ...actionOptions]} change={setActionValue}/>}
    <label className="flex items-center gap-2 self-end py-2 text-sm font-medium">
      <input type="checkbox" checked={enabled} onChange={event => setEnabled(event.target.checked)}/>{t("Bật quy tắc", "Enable rule")}
    </label>
  </FormCard>;
}

function TemplateForm({ template, submit, cancel }: {
  template?: TaskTemplate; submit: Submit<Omit<TaskTemplate, "id" | "boardId" | "builtInKey">>; cancel: () => void;
}) {
  const { t } = useGallery();
  const [name, setName] = useState(template?.name ?? "");
  const [description, setDescription] = useState(template?.description ?? "");
  const [priority, setPriority] = useState(template?.defaultPriority ?? "medium");
  const [type, setType] = useState(template?.defaultType ?? "TASK");
  const [points, setPoints] = useState(template?.defaultPoints?.toString() ?? "");
  const [checklist, setChecklist] = useState(template?.checklist.join("\n") ?? "");
  const count = checklist.split("\n").filter(line => line.trim()).length;
  return <FormCard editing={!!template} submitLabel={t("Tạo mẫu", "Create template")} cancel={cancel} onSubmit={() => {
    if (submit({ name, description, defaultPriority: priority, defaultType: type, defaultPoints: points ? Number(points) : null,
      checklist: checklist.split("\n") }) && !template) { setName(""); setDescription(""); setPoints(""); setChecklist(""); }
  }}>
    <Field label={t("Tên mẫu", "Template name")}><Input required maxLength={120} value={name} onChange={event => setName(event.target.value)}/></Field>
    <Choice label={t("Loại mặc định", "Default type")} value={type} options={options(typeLabels, types, t)} change={value => setType(value as Work["type"])}/>
    <Choice label={t("Ưu tiên mặc định", "Default priority")} value={priority} options={options(priorityLabels, priorities, t)} change={value => setPriority(value as Work["priority"])}/>
    <Choice label="Story point" value={points} options={[["", t("Chưa ước lượng", "Not estimated")], ...VALID_STORY_POINTS.map(value => [String(value), String(value)] as const)]} change={setPoints}/>
    <div className="col-span-full grid gap-3 md:grid-cols-2">
      <Field label={t("Mô tả mẫu", "Description")}><Textarea maxLength={10_000} rows={4} value={description} onChange={event => setDescription(event.target.value)}/></Field>
      <Field label={t("Checklist (mỗi dòng một mục)", "Checklist (one item per line)")}>
        <Textarea rows={4} value={checklist} onChange={event => setChecklist(event.target.value)}/>
        <span className={"text-xs font-normal tabular-nums " + (count > MAX_CHECKLIST_ITEMS ? "text-destructive" : "text-muted-foreground")}>{count}/{MAX_CHECKLIST_ITEMS}</span>
      </Field>
    </div>
  </FormCard>;
}

function RecurringForm({ board, today, templates, item, submit, cancel }: {
  board: Board; today: string; templates: TaskTemplate[]; item?: RecurringSchedule;
  submit: Submit<Omit<RecurringSchedule, "id" | "boardId" | "lastEventId">>; cancel: () => void;
}) {
  const { t } = useGallery();
  const [title, setTitle] = useState(item?.title ?? "");
  const [columnId, setColumnId] = useState(item?.columnId ?? board.columns[0]?.id ?? "");
  const [templateId, setTemplateId] = useState(item?.templateId ?? "");
  const [type, setType] = useState(item?.type ?? "TASK");
  const [priority, setPriority] = useState(item?.priority ?? "medium");
  const [owner, setOwner] = useState(item?.owner ?? "");
  const [cadence, setCadence] = useState<Cadence>(item?.cadence ?? "WEEKLY");
  const [interval, setInterval] = useState(String(item?.interval ?? 1));
  const [dayOfWeek, setDayOfWeek] = useState(String(item?.dayOfWeek ?? 1));
  const [dayOfMonth, setDayOfMonth] = useState(String(item?.dayOfMonth ?? 1));
  const [nextRun, setNextRun] = useState(item?.nextRunDate ?? "");
  const [enabled, setEnabled] = useState(item?.enabled ?? true);
  const unit = { DAILY: t("ngày", "days"), WEEKLY: t("tuần", "weeks"), MONTHLY: t("tháng", "months") }[cadence];
  return <FormCard editing={!!item} submitLabel={t("Thêm lịch lặp", "Add schedule")} cancel={cancel} onSubmit={() => {
    const rule: Recurrence = { cadence, interval: Number(interval),
      dayOfWeek: cadence === "WEEKLY" ? Number(dayOfWeek) : null, dayOfMonth: cadence === "MONTHLY" ? Number(dayOfMonth) : null };
    if (submit({ ...rule, title, columnId, templateId: templateId || null, type, priority, owner, enabled,
      nextRunDate: nextRun || firstRun(today, rule) }) && !item) { setTitle(""); setNextRun(""); }
  }}>
    <Field label={t("Tiêu đề công việc lặp", "Recurring task title")}><Input required maxLength={255} value={title} onChange={event => setTitle(event.target.value)}/></Field>
    <Choice label={t("Cột", "Column")} value={columnId} options={board.columns.map(column => [column.id, column.name] as const)} change={setColumnId}/>
    <Choice label={t("Mẫu", "Template")} value={templateId} options={[["", t("Không dùng mẫu", "No template")], ...templates.map(template => [template.id, template.name] as const)]} change={setTemplateId}/>
    <Choice label={t("Loại", "Type")} value={type} options={options(typeLabels, types, t)} change={value => setType(value as Work["type"])}/>
    <Choice label={t("Ưu tiên", "Priority")} value={priority} options={options(priorityLabels, priorities, t)} change={value => setPriority(value as Work["priority"])}/>
    <Choice label={t("Người phụ trách", "Assignee")} value={owner} options={[["", t("Chưa giao", "Unassigned")], ...teamMembers.map(member => [member.initials, member.name] as const)]} change={setOwner}/>
    <Choice label={t("Chu kỳ", "Cadence")} value={cadence} options={options(cadenceLabels, cadences, t)} change={value => setCadence(value as Cadence)}/>
    <Field label={t(`Lặp lại sau mỗi (${unit})`, `Repeat every (${unit})`)}>
      <Input type="number" required min={1} max={cadence === "DAILY" ? 30 : 12} value={interval} onChange={event => setInterval(event.target.value)}/>
    </Field>
    {cadence === "WEEKLY" && <Choice label={t("Ngày trong tuần", "Day of week")} value={dayOfWeek} options={weekdays.map((day, index) => [String(index + 1), t(...day)] as const)} change={setDayOfWeek}/>}
    {cadence === "MONTHLY" && <Field label={t("Ngày trong tháng (1–28)", "Day of month (1–28)")}>
      <Input type="number" required min={1} max={28} value={dayOfMonth} onChange={event => setDayOfMonth(event.target.value)}/>
    </Field>}
    <Field label={t("Lần chạy kế tiếp (tùy chọn)", "Next run (optional)")}><Input type="date" value={nextRun} onChange={event => setNextRun(event.target.value)}/></Field>
    <label className="flex items-center gap-2 self-end py-2 text-sm font-medium">
      <input type="checkbox" checked={enabled} onChange={event => setEnabled(event.target.checked)}/>{t("Bật lịch lặp", "Enable schedule")}
    </label>
  </FormCard>;
}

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
  const [editing, setEditing] = useState<string>();
  const [removing, setRemoving] = useState<string>();
  const [titles, setTitles] = useState<Record<string, string>>({});
  const [lastEventId, setLastEventId] = useState("");
  const [lastTickId, setLastTickId] = useState("");

  const board = work.state.boards.find(item => item.id === boardId);
  if (!board) return null;
  const space = work.state.workspaces.find(item => item.id === board.workspaceId);
  const canManage = space?.role === "OWNER" || space?.role === "ADMIN";
  const editable = canManage && !board.archived;
  const { state, automation } = work;
  const rules = automation.rules.filter(item => item.boardId === boardId);
  const templates = automation.templates.filter(item => item.boardId === boardId);
  const recurring = automation.recurring.filter(item => item.boardId === boardId);
  const executions = automation.executions.filter(item => item.boardId === boardId);
  const labels = work.labelsDeps.labels.filter(item => item.boardId === boardId);
  const names = { columns: board.columns, labels, members: teamMembers, t };
  const listClass = "divide-y rounded-xl border bg-card";
  const rowClass = "flex flex-wrap items-center justify-between gap-2 p-3 text-sm";

  function run(action: () => void, message?: string) {
    try {
      action();
      setError("");
      if (message) toast.success(message);
      return true;
    } catch (reason) {
      setError((reason as Error).message);
      return false;
    }
  }
  function save(action: () => void, message: string) {
    const ok = run(action, message);
    if (ok) setEditing(undefined);
    return ok;
  }
  const newId = (kind: string) => `${prefix}-${kind}-${++seq.current}`;
  const cancel = () => { setEditing(undefined); setError(""); };
  const manage = (id: string, name: string, remove: () => void) => removing === id
    ? <span role="group" aria-label={t(`Xác nhận xóa ${name}`, `Confirm deleting ${name}`)} className="flex flex-wrap items-center gap-1.5">
      <span>{t("Xóa mục này?", "Delete this?")}</span>
      <Button size="sm" variant="destructive" onClick={() => { run(remove); setRemoving(undefined); }}>{t("Xóa", "Delete")}</Button>
      <Button size="sm" variant="ghost" onClick={() => setRemoving(undefined)}>{t("Giữ lại", "Keep")}</Button>
    </span>
    : <>
      <Button size="sm" variant="outline" aria-label={t(`Sửa ${name}`, `Edit ${name}`)} onClick={() => { setEditing(id); setError(""); }}>{t("Sửa", "Edit")}</Button>
      <Button size="sm" variant="ghost" aria-label={t(`Xóa ${name}`, `Delete ${name}`)} onClick={() => setRemoving(id)}>{t("Xóa", "Delete")}</Button>
    </>;

  function createFromTemplate(template: TaskTemplate) {
    run(() => {
      const id = work.nextTaskId();
      const task = buildTaskFromTemplate(state, automation, boardId, template.id, board!.columns[0].id, id, titles[template.id]);
      work.addTask(boardId, task);
      work.setTaskOps(previous => ({ ...previous, descriptions: { ...previous.descriptions, [id]: template.description } }));
      patchTaskCollabSnapshot(board!.workspaceId, boardId, id, current => ({ ...current, items: template.checklist.map((title, position) => ({
        id: `chk-${id}-${position}`, taskId: id, title, completed: false, position, source: "MANUAL", updatedAt: state.date + "T00:00:00Z",
      })) }));
      setTitles(previous => ({ ...previous, [template.id]: "" }));
      toast.success(t(`Đã tạo ${id} từ mẫu ${template.name}.`, `Created ${id} from ${template.name}.`));
      openTask(id);
    });
  }

  function simulateRule(ruleId: string, eventId: string) {
    run(() => {
      const taskId = state.tasks.find(task => task.boardId === boardId && !task.archived)?.id;
      if (!taskId) throw new Error("TASK_NOT_FOUND");
      const result = runSimulatedRuleEvent(state, automation, boardId, { eventId, ruleId, taskId });
      work.setAutomation(result.auto);
      setLastEventId(eventId);
      toast.info(result.duplicate ? t("Đã bỏ qua sự kiện trùng.", "Duplicate event skipped.") : t("Đã mô phỏng chạy quy tắc.", "Simulated rule run."));
    });
  }

  function simulateTick(itemId: string, eventId: string) {
    run(() => {
      const result = triggerRecurringOnce(state, automation, boardId, itemId, eventId, work.nextTaskId());
      work.setAutomation(result.auto);
      if (result.task) work.addTask(boardId, result.task);
      setLastTickId(eventId);
      toast.info(result.duplicate ? t("Đã bỏ qua lần chạy trùng.", "Duplicate run skipped.") : t("Đã mô phỏng tạo công việc.", "Simulated task creation."));
    });
  }

  function recurrenceText(item: RecurringSchedule) {
    const every = item.interval > 1 ? { DAILY: t(`Mỗi ${item.interval} ngày`, `Every ${item.interval} days`),
      WEEKLY: t(`Mỗi ${item.interval} tuần`, `Every ${item.interval} weeks`), MONTHLY: t(`Mỗi ${item.interval} tháng`, `Every ${item.interval} months`) }[item.cadence]
      : t(...cadenceLabels[item.cadence]);
    if (item.dayOfWeek) return `${every} · ${t(...weekdays[item.dayOfWeek - 1])}`;
    return item.dayOfMonth ? `${every} · ${t(`ngày ${item.dayOfMonth}`, `day ${item.dayOfMonth}`)}` : every;
  }
  const stateBadge = (enabled: boolean) => <Badge variant={enabled ? "default" : "secondary"}>{enabled ? t("Bật", "Enabled") : t("Tắt", "Disabled")}</Badge>;

  return (
    <section className="min-w-0 space-y-4" data-automation-page>
      <header className="flex flex-wrap items-start justify-between gap-2">
        <div>
          <h2 className="text-2xl font-bold">{t("Tự động hóa", "Automation")}</h2>
          <p className="text-sm text-muted-foreground">{board.name}</p>
        </div>
        <div className="flex flex-wrap gap-1 rounded-xl border bg-muted p-1">
          {([
            ["rules", t("Quy tắc", "Rules")],
            ["templates", t("Mẫu task", "Templates")],
            ["recurring", t("Lịch lặp", "Recurring")],
            ["logs", t("Nhật ký", "Executions")],
          ] as const).map(([key, label]) => (
            <Button key={key} size="sm" variant={tab === key ? "outline" : "ghost"} aria-pressed={tab === key}
              onClick={() => { setTab(key); setEditing(undefined); setRemoving(undefined); setError(""); }}>{label}</Button>
          ))}
        </div>
      </header>

      {error && <p role="alert" className="rounded-lg border border-destructive/40 bg-destructive/10 px-3 py-2 text-sm text-destructive"><ErrorText code={error}/></p>}
      {!canManage && <p className="text-xs text-muted-foreground">{t("Chỉ chủ sở hữu và quản trị viên được thay đổi phần này.", "Only owners and admins can change this.")}</p>}

      {tab === "rules" && <div className="space-y-4">
        {editable && !editing && <RuleForm board={board} labels={labels} cancel={cancel}
          submit={input => save(() => work.setAutomation(createRule(state, automation, boardId, { ...input, id: newId("rule") })), t("Đã tạo quy tắc.", "Rule created."))}/>}
        <ul className={listClass}>
          {rules.length === 0 && <li className="p-4 text-sm text-muted-foreground">{t("Chưa có quy tắc.", "No rules yet.")}</li>}
          {rules.map(rule => editing === rule.id && editable ? <li key={rule.id} className="p-3">
            <RuleForm board={board} labels={labels} rule={rule} cancel={cancel}
              submit={input => save(() => work.setAutomation(updateRule(state, automation, boardId, rule.id, input)), t("Đã lưu quy tắc.", "Rule saved."))}/>
          </li> : <li key={rule.id} data-rule={rule.id} className={rowClass}>
            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-2"><strong>{rule.name}</strong>{stateBadge(rule.enabled)}</div>
              <p className="text-xs wrap-anywhere text-muted-foreground">
                {t(...triggerLabels[rule.triggerType])} <b>{valueText(rule.triggerType, rule.triggerValue, names)}</b> → {t(...actionLabels[rule.actionType])} <b>{valueText(rule.actionType, rule.actionValue, names)}</b>
              </p>
            </div>
            <div className="flex flex-wrap gap-1.5">
              {!board.archived && <DemoOnly>
                <Button size="sm" variant="outline" onClick={() => simulateRule(rule.id, newId("evt"))}>{t("Chạy thử", "Simulate")}</Button>
                {lastEventId && <Button size="sm" variant="ghost" onClick={() => simulateRule(rule.id, lastEventId)}>{t("Gửi lại sự kiện cuối", "Replay last event")}</Button>}
              </DemoOnly>}
              {editable && <>
                <Button size="sm" variant="outline" onClick={() => run(() => work.setAutomation(updateRule(state, automation, boardId, rule.id, { enabled: !rule.enabled })))}>
                  {rule.enabled ? t("Tắt", "Disable") : t("Bật", "Enable")}</Button>
                {manage(rule.id, rule.name, () => work.setAutomation(deleteRule(state, automation, boardId, rule.id)))}
              </>}
            </div>
          </li>)}
        </ul>
      </div>}

      {tab === "templates" && <div className="space-y-4">
        {editable && !editing && <TemplateForm cancel={cancel}
          submit={input => save(() => work.setAutomation(createTemplate(state, automation, boardId, { ...input, id: newId("tpl") })), t("Đã tạo mẫu.", "Template created."))}/>}
        <ul className="grid gap-3 md:grid-cols-2">
          {templates.map(template => editing === template.id && editable ? <li key={template.id} className="md:col-span-2">
            <TemplateForm template={template} cancel={cancel}
              submit={input => save(() => work.setAutomation(updateTemplate(state, automation, boardId, template.id, input)), t("Đã lưu mẫu.", "Template saved."))}/>
          </li> : <li key={template.id} data-template={template.id} className="space-y-3 rounded-xl border bg-card p-4 text-sm">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="min-w-0">
                <strong className="mr-2">{template.name}</strong>
                <Badge variant="outline">{template.builtInKey ? t("Có sẵn", "Built-in") : t("Tự tạo", "Custom")}</Badge>
              </div>
              {editable && !template.builtInKey && <div className="flex flex-wrap gap-1.5">
                {manage(template.id, template.name, () => work.setAutomation(deleteTemplate(state, automation, boardId, template.id)))}
              </div>}
            </div>
            <p className="text-xs text-muted-foreground">{[t(...typeLabels[template.defaultType]), t(...priorityLabels[template.defaultPriority]),
              template.defaultPoints !== null && template.defaultPoints + " SP",
              template.checklist.length > 0 && t(`${template.checklist.length} mục checklist`, `${template.checklist.length} checklist items`)].filter(Boolean).join(" · ")}</p>
            {template.description && <p className="line-clamp-2 wrap-anywhere">{template.description}</p>}
            {!board.archived && board.columns[0] && <div className="flex flex-wrap gap-2">
              <Input className="min-w-36 flex-1" maxLength={255} aria-label={t(`Tiêu đề công việc từ mẫu ${template.name}`, `Title for the task from ${template.name}`)}
                placeholder={t("Tiêu đề công việc (tùy chọn)", "Task title (optional)")} value={titles[template.id] ?? ""}
                onChange={event => setTitles(previous => ({ ...previous, [template.id]: event.target.value }))}/>
              <Button size="sm" onClick={() => createFromTemplate(template)}>{t("Tạo task", "Create task")}</Button>
            </div>}
          </li>)}
        </ul>
      </div>}

      {tab === "recurring" && <div className="space-y-4">
        {editable && !editing && <RecurringForm board={board} today={state.date} templates={templates} cancel={cancel}
          submit={input => save(() => work.setAutomation(createRecurring(state, automation, boardId, { ...input, id: newId("rec") })), t("Đã thêm lịch lặp.", "Recurring schedule added."))}/>}
        <ul className={listClass}>
          {recurring.length === 0 && <li className="p-4 text-sm text-muted-foreground">{t("Chưa có lịch lặp.", "No recurring schedules yet.")}</li>}
          {recurring.map(item => editing === item.id && editable ? <li key={item.id} className="p-3">
            <RecurringForm board={board} today={state.date} templates={templates} item={item} cancel={cancel}
              submit={input => save(() => work.setAutomation(updateRecurring(state, automation, boardId, item.id, input)), t("Đã lưu lịch lặp.", "Schedule saved."))}/>
          </li> : <li key={item.id} data-recurring={item.id} className={rowClass}>
            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-2"><strong>{item.title}</strong><Badge variant="outline">{recurrenceText(item)}</Badge>{stateBadge(item.enabled)}</div>
              <p className="text-xs text-muted-foreground tabular-nums">{[board.columns.find(column => column.id === item.columnId)?.name,
                templates.find(template => template.id === item.templateId)?.name, t(...typeLabels[item.type]), t(...priorityLabels[item.priority]),
                teamMembers.find(member => member.initials === item.owner)?.name ?? t("Chưa giao", "Unassigned"),
                t("Chạy kế tiếp: ", "Next run: ") + item.nextRunDate].filter(Boolean).join(" · ")}</p>
            </div>
            {editable && <div className="flex flex-wrap gap-1.5">
              <DemoOnly>
                <Button size="sm" variant="outline" disabled={!item.enabled} onClick={() => simulateTick(item.id, newId("tick"))}>{t("Chạy thử", "Simulate")}</Button>
                {lastTickId && <Button size="sm" variant="ghost" onClick={() => simulateTick(item.id, lastTickId)}>{t("Gửi lại lần chạy cuối", "Replay last run")}</Button>}
              </DemoOnly>
              <Button size="sm" variant="outline" onClick={() => run(() => work.setAutomation(updateRecurring(state, automation, boardId, item.id, { enabled: !item.enabled })))}>
                {item.enabled ? t("Tắt", "Disable") : t("Bật", "Enable")}</Button>
              {manage(item.id, item.title, () => work.setAutomation(deleteRecurring(state, automation, boardId, item.id)))}
            </div>}
          </li>)}
        </ul>
      </div>}

      {tab === "logs" && <ul className={listClass} data-execution-log>
        {executions.length === 0 && <li className="p-4 text-sm text-muted-foreground">{t("Chưa có lần chạy nào.", "No executions recorded.")}</li>}
        {executions.map(item => <li key={item.id} className={rowClass}>
          <div className="min-w-0">
            <strong>{item.ruleName}</strong> · <span className="font-mono text-xs">{item.taskId}</span>
            {reasonText(item, t) && <p className="text-xs text-muted-foreground">{reasonText(item, t)}</p>}
          </div>
          <div className="flex items-center gap-2">
            <Badge data-execution-status={item.status} variant={item.status === "SUCCEEDED" ? "default" : item.status === "FAILED" ? "destructive" : "secondary"}>{t(...executionLabels[item.status])}</Badge>
            <time className="text-xs text-muted-foreground tabular-nums">{item.executedAt}</time>
          </div>
        </li>)}
      </ul>}
    </section>
  );
}
