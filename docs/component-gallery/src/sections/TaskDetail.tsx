import { CommentReactions } from "@/product/CommentReactions";
import { reviews } from "./dashboardReviews";
import { suggestions } from "./suggestions";
import { useEffect, useRef, useState } from "react";
import {
  ArrowLeft,
  ArrowUpRight,
  CalendarDays,
  CircleAlert,
  GitPullRequest,
  Heart,
  Pencil,
  ThumbsUp,
} from "lucide-react";
import { TZDate } from "react-day-picker";
import { enGB, vi } from "react-day-picker/locale";
import { Avatar, AvatarFallback } from "@/components/ui/avatar";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Calendar } from "@/components/ui/calendar";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { today, type Task } from "@/fixtures";
import { useGallery } from "@/gallery";
import { TaskCustomFieldsSection } from "@/product/board-review/CustomFieldsUi";
import {
  TaskConfigButton,
  TaskDescriptionBlock,
  TaskDiscussionPanel,
  TaskMetaSummary,
} from "@/product/board-review/TaskOpsUi";
import { useOptionalBoardWork } from "@/product/board-review/session";
import { TaskGitEvidencePanel } from "@/product/repository-review/TaskGitEvidencePanel";
import { TaskCollaborationPanel } from "@/product/task-collaboration/TaskCollaborationPanel";
import { TaskSummaryPanel } from "@/product/ai-review/TaskSummaryPanel";
import { TaskAiFixPanel } from "@/product/ai-review/TaskAiFixPanel";
import { useUnsaved } from "@/product/unsaved";
import { NotificationMuteMenu } from "@/product/notifications-settings/NotificationMuteMenu";
import { teamMembers } from "./shared";

function ProductCustomFields({ task }: { task: Task }) {
  const work = useOptionalBoardWork();
  if (!work) return null;
  const boardId = (task as Task & { boardId?: string }).boardId ?? "platform";
  return <TaskCustomFieldsSection key={task.id} work={work} boardId={boardId} taskId={task.id} />;
}

function ProductDiscussion({ task }: { task: Task }) {
  const work = useOptionalBoardWork();
  if (!work) return null;
  const boardId = (task as Task & { boardId?: string }).boardId ?? "platform";
  return <TaskDiscussionPanel key={task.id + ":disc"} work={work} boardId={boardId} taskId={task.id} />;
}
import { incidentBranch, pipelineRun } from "./PipelineEvidence";

const timeZone = "Asia/Ho_Chi_Minh";
const sprintToday = new TZDate(`${today}T00:00:00+07:00`, timeZone);

const reactions = [
  { id: "like", icon: ThumbsUp, vi: "Thích", en: "Like" },
  { id: "heart", icon: Heart, vi: "Yêu thích", en: "Love" },
];

function Deadline({ task }: { task: Task }) {
  const { lang, t, date, update, notify } = useGallery();
  const [open, setOpen] = useState(false);
  const selected = task.due ? new TZDate(`${task.due}T00:00:00+07:00`, timeZone) : undefined;

  function changeDue(day?: Date) {
    setOpen(false);
    const due = day ? new TZDate(day, timeZone).toISOString().slice(0, 10) : null;
    if (due === task.due) return;
    update(task.id, { due });
    notify(
      due ? `${task.id} · Đã cập nhật hạn chót` : `${task.id} · Đã xóa hạn chót`,
      due ? `${task.id} · Due date updated` : `${task.id} · Due date cleared`,
    );
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <Button variant="outline" size="sm">
          <CalendarDays data-icon="inline-start" />
          {t("Hạn chót", "Due date")} · {date(task.due)}
        </Button>
      </PopoverTrigger>
      <PopoverContent
        align="start"
        collisionPadding={12}
        aria-label={t("Đổi hạn chót", "Change due date")}
        className="w-auto gap-1 p-2"
      >
        <Calendar
          key={lang}
          mode="single"
          required
          autoFocus
          timeZone={timeZone}
          disabled={{ before: new TZDate(task.start + "T00:00:00+07:00", timeZone) }}
          today={sprintToday}
          locale={lang === "vi" ? vi : enGB}
          selected={selected}
          defaultMonth={selected ?? sprintToday}
          onSelect={changeDue}
        />
        <Button
          variant="ghost"
          size="sm"
          className="justify-start"
          disabled={!task.due}
          onClick={() => changeDue()}
        >
          {t("Xóa hạn chót", "Clear due date")}
        </Button>
      </PopoverContent>
    </Popover>
  );
}

function Comment({ taskId, author, children }: { taskId: string; author: string; children: string }) {
  const { t, date, settings, setSettings, product } = useGallery();
  const member = teamMembers.find(({ initials }) => initials === author);
  return (
    <li className="flex items-start gap-3">
      <Avatar aria-hidden="true">
        <AvatarFallback className={member?.color}>{author}</AvatarFallback>
      </Avatar>
      <div className="min-w-0 space-y-2">
        <p className="flex flex-wrap items-baseline gap-x-2 text-sm">
          <span className="font-semibold">{member?.name ?? author}</span>
          <time dateTime={today} className="text-xs text-muted-foreground">
            {date(today)}
          </time>
        </p>
        <p className="text-sm wrap-break-word">{children}</p>
        {product ? <CommentReactions comment={taskId + "." + author}/> : <div className="flex flex-wrap gap-1.5">
          {reactions.map(({ id, icon: Icon, vi, en }) => {
            const key = `comment-reaction.${taskId}.${author}.${id}`;
            const pressed = settings[key] === "on";
            const label = t(vi, en);
            const count = pressed ? 1 : 0;
            const context = t(`bình luận của ${member?.name ?? author}`, `comment by ${member?.name ?? author}`);
            return (
              <Button
                key={id}
                variant={pressed ? "secondary" : "outline"}
                size="sm"
                aria-label={product ? undefined : `${label} ${context}`}
                aria-pressed={pressed}
                onClick={() =>
                  setSettings((previous) => ({ ...previous, [key]: previous[key] === "on" ? "off" : "on" }))
                }
              >
                <Icon data-icon="inline-start" />
                {product ? label + " " : label}
                <span aria-hidden={product ? undefined : true} className="tabular-nums">
                  {count}
                </span>
                {product && <span className="sr-only">{" · " + context}</span>}
              </Button>
            );
          })}
        </div>}
      </div>
    </li>
  );
}

export function TaskDetail({dashboard = false}: {dashboard?: boolean} = {}) {
  const {
    current: task, team, product, failure, update,
    t,
    go,
    title,
    date,
    status,
    comparing,
    accepted,
    reviewKey,
    reviewTask,
    notify,
    settings,
    setSettings,
  } = useGallery();
  const heading = useRef<HTMLHeadingElement>(null);
  const editTrigger = useRef<HTMLButtonElement>(null);
  const titleInput = useRef<HTMLInputElement>(null);
  const [newTitle, setNewTitle] = useState<string>();
  const editing = newTitle !== undefined;
  const titleLength = [...(newTitle ?? "").trim()].length;
  useUnsaved(editing && newTitle !== title(task));
  useEffect(() => {
    heading.current?.focus({ preventScroll: true });
  }, [task.id]);
  useEffect(() => {
    if (editing) {
      titleInput.current?.focus();
      titleInput.current?.select();
    }
  }, [editing]);
  function closeEditor() {
    setNewTitle(undefined);
    editTrigger.current?.focus();
  }
  const draftKey = task.id + ":draft";
  const draft = settings[draftKey] ?? "";
  const setDraft = (value: string) => setSettings(s => ({...s, [draftKey]: value}));
  const incident = task.id === "T-201";
  const linked = product ? incident : reviewTask.id === task.id;
  const split = !product && settings.detailLayout === "split";
  const owner = teamMembers.find(({ initials }) => initials === task.owner);
  const run = pipelineRun(failure, t);
  const links = [
    {
      id: "PR #142",
      icon: GitPullRequest,
      detail: t("Đồng bộ board khi kết nối lại", "Resync the board after reconnecting"),
    },
    {
      id: product ? run.id : "CI #882",
      icon: product ? run.Icon : CircleAlert,
      detail: product ? "board-sync.test.ts · " + run.state : t("board-sync.test.ts thất bại", "board-sync.test.ts failed"),
      tone: product ? run.tone : "text-destructive",
    },
  ];

  const work = useOptionalBoardWork();
  const isProductBoard = product && !!work;
  const taskBoardId = (task as Task & { boardId?: string }).boardId ?? "platform";
  const taskBoardObj = work?.state.boards.find((b) => b.id === taskBoardId);
  const taskWorkspaceId = taskBoardObj?.workspaceId ?? "devflow";
  const taskBoardArchived = taskBoardObj?.archived ?? false;
  const [collabRev, setCollabRev] = useState(0);
  const summary = (
    <header className="space-y-3 rounded-xl border border-border bg-card p-4 sm:p-5">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-mono text-xs text-muted-foreground">{task.id}</span>
        <Badge variant="secondary">{status(task.column)}</Badge>
        {!isProductBoard && <Badge variant="outline">{task.tag}</Badge>}
        {isProductBoard && (
          <div className="ml-auto flex flex-wrap items-center gap-1.5">
            <TaskConfigButton work={work} boardId={taskBoardId} taskId={task.id} />
          </div>
        )}
      </div>
      <div className="flex flex-wrap items-start justify-between gap-2">
        <h2
          ref={heading}
          tabIndex={product ? 0 : -1}
          className="min-w-0 rounded-sm text-xl font-semibold wrap-break-word sm:text-2xl"
        >
          {title(task)}
        </h2>
        {product && <Button ref={editTrigger} type="button" data-edit-title
          variant="outline" size="sm" aria-expanded={editing}
          onClick={()=>editing ? closeEditor() : setNewTitle(title(task))}>
          <Pencil />{t("Sửa tiêu đề", "Edit title")}
        </Button>}
        {isProductBoard && (
          <NotificationMuteMenu
            workspaceId={taskWorkspaceId}
            boardId={taskBoardId}
            taskId={task.id}
            scope="TASK"
            compact
          />
        )}
      </div>
      {isProductBoard && <TaskMetaSummary work={work} boardId={taskBoardId} taskId={task.id} />}
      {product && editing && <form className="grid gap-2" onSubmit={event=>{
        event.preventDefault();
        const value = newTitle?.trim();
        if (!value || titleLength > 255) return;
        if (value !== title(task)) update(task.id, {title: value, en: value});
        closeEditor();
      }}>
        <label className="grid gap-1 text-sm font-semibold">
          {t("Tiêu đề công việc", "Task title")}
          <input ref={titleInput} required value={newTitle} aria-invalid={titleLength > 255 || undefined}
            onChange={event=>setNewTitle(event.target.value)}
            className="min-h-10 min-w-0 rounded-lg border bg-background px-3 font-normal"/>
        </label>
        <div className="flex flex-wrap gap-2">
          <span className={"self-center text-xs tabular-nums " + (titleLength > 255 ? "text-destructive" : "text-muted-foreground")}>{titleLength}/255</span>
          <Button type="submit" disabled={!titleLength || titleLength > 255}>{t("Lưu tiêu đề", "Save title")}</Button>
          <Button type="button" variant="outline" onClick={closeEditor}>{t("Huỷ", "Cancel")}</Button>
        </div>
      </form>}
      {isProductBoard ? (
        <TaskDescriptionBlock
          key={task.id + ":desc"}
          work={work}
          boardId={taskBoardId}
          taskId={task.id}
          fallback={incident
            ? t("Đối chiếu trạng thái thẻ sau khi STOMP kết nối lại. Kiểm tra CI #882 trước khi duyệt PR #142.",
                "Check the card state after STOMP reconnects. Review CI #882 before approving PR #142.")
            : undefined}
        />
      ) : team && incident ? (
        <p className="text-sm leading-relaxed">
          {t("Khi Lan mất mạng, đồng đội chuyển thẻ sang Đang làm. Sau khi kết nối lại, Lan vẫn thấy thẻ ở Chờ làm cho tới khi tải lại trang.",
             "While Lan is offline a teammate moves a card to In progress. After reconnecting she still sees it in Backlog until she reloads.")}
        </p>
      ) : incident && (
        <p className="max-w-prose text-sm text-muted-foreground">
          {t(
            "Đối chiếu trạng thái thẻ sau khi STOMP kết nối lại. Kiểm tra CI #882 trước khi duyệt PR #142.",
            "Check the card state after STOMP reconnects. Review CI #882 before approving PR #142.",
          )}
        </p>
      )}
      {!isProductBoard && <>
        <dl className="flex flex-wrap gap-x-6 gap-y-2 text-sm">
          <div>
            <dt className="text-xs text-muted-foreground">{t("Phụ trách", "Assignee")}</dt>
            <dd>{owner?.name ?? task.owner}</dd>
          </div>
          <div>
            <dt className="text-xs text-muted-foreground">{t("Bắt đầu", "Starts")}</dt>
            <dd>
              <time dateTime={task.start}>{date(task.start)}</time>
            </dd>
          </div>
        </dl>
        <Deadline key={task.id} task={task} />
        {product && <ProductCustomFields task={task} />}
      </>}
      {team && incident && (
        <fieldset className="grid gap-2 border-t pt-3 text-sm">
          <legend className="pr-2 font-semibold">{t("Điều kiện nghiệm thu", "Acceptance criteria")}</legend>
          {[t("Giữ bộ lọc khi mất kết nối", "Keep filters while offline"),
            t("Hiện đúng cột sau khi kết nối lại", "Restore the correct column on reconnect"),
            t("Chỉ nhận mỗi sự kiện một lần", "Receive each event once")].map((label, i) => (
            <label className="flex items-start gap-2" key={i}>
              <input type="checkbox" className="mt-1 accent-primary"
                checked={(settings["criterion"+i] ?? (i === 0 ? "yes" : "no")) === "yes"}
                onChange={e => {
                  const value = e.target.checked ? "yes" : "no";
                  setSettings(s => ({...s, ["criterion"+i]: value}));
                }} />
              {label}
            </label>
          ))}
        </fieldset>
      )}
    </header>
  );
  const discussion = (
    <section className="min-w-0 space-y-4 rounded-xl border border-border bg-card p-4 sm:p-5">
      {linked && accepted.length > 0 && (
        <fieldset className="grid gap-2 border-b pb-4 text-sm">
          <legend className="mb-2 text-base font-semibold">
            {t("Danh sách kiểm tra từ AI", "AI checklist")}
          </legend>
          {accepted.map((id) => (
            <label key={id} className="flex items-start gap-2">
              <input
                type="checkbox"
                className="mt-1 accent-primary"
                checked={settings[reviewKey + "done" + id] === "yes"}
                onChange={() =>
                  setSettings((prev) => ({
                    ...prev,
                    [reviewKey + "done" + id]: prev[reviewKey + "done" + id] === "yes" ? "no" : "yes",
                  }))
                }
              />
              {suggestions(t)[Number(id)]}
            </label>
          ))}
        </fieldset>
      )}
      {isProductBoard ? (
        <ProductDiscussion task={task} />
      ) : (
        <>
          <h3 className="text-base font-semibold">{t("Bình luận", "Comments")}</h3>
          <ul className="space-y-4">
            {team && incident && <Comment taskId={task.id} author="MK">
              {t("Mình tái hiện được trên hai cửa sổ. Bộ lọc vẫn còn, nhưng thẻ không đổi cột.", "Reproduced in two windows. Filters survive but the card stays put.")}
            </Comment>}
            <Comment taskId={task.id} author={incident ? "XL" : task.owner}>
              {incident
                ? t(
                    "CI #882 tái hiện lỗi đồng bộ. Mình đã liên kết log với PR #142 để cả nhóm cùng xem.",
                    "CI #882 reproduced the sync failure. I linked the logs to PR #142 for the team.",
                  )
                : t(
                    "Mình sẽ cập nhật tiến độ của tác vụ này trong Sprint 14.",
                    "I’ll post progress on this task during Sprint 14.",
                  )}
            </Comment>
            {team && Object.entries(settings).filter(([key]) => key.startsWith(task.id+":reply:")).map(([key, value]) =>
              <li key={key} className="rounded-lg bg-muted p-3 text-sm whitespace-pre-wrap wrap-anywhere"><b>{t("Bạn", "You")} · </b>{value}{product && <CommentReactions comment={key}/>}</li>
            )}
          </ul>
          {team && <form className="grid gap-2" onSubmit={e => {
            e.preventDefault();
            if (!draft.trim()) return;
            const key = task.id+":reply:"+Date.now();
            setSettings(s => ({...s, [key]: draft.trim()}));
            setDraft("");
          }}>
            <textarea aria-label={t("Bình luận mới", "New comment")} placeholder={t("Trả lời nhóm…", "Reply to the team…")}
              className="w-full rounded-lg border p-3 text-sm" maxLength={1500} value={draft} onChange={e => setDraft(e.target.value)} />
            <Button className="justify-self-end" disabled={!draft.trim()}>{t("Gửi", "Send")}</Button>
          </form>}
        </>
      )}
    </section>
  );
  const request = (dashboard || product) && !linked && reviews.find(pr => pr.task === task.id);
  const git = request ? (
    <section className="min-w-0 space-y-3 rounded-xl border bg-card p-4 text-sm">
      <h3 className="text-base font-semibold">PR #{request.id} · {t("Chờ bạn review", "Review requested")}</h3>
      <p>{request.author} · <span className="text-[var(--success)]">{t("CI thành công", "CI passed")}</span></p>
      <code className="wrap-anywhere">{request.branch} → develop</code>
      <p>{request.files} {t("tệp", "files")} · +{request.added} / −{request.removed}</p>
    </section>
  ) : !linked ? (
    <section className="min-w-0 space-y-3 rounded-xl border bg-card p-4 sm:p-5">
      <h3 className="font-semibold">{t("Git và CI", "Git and CI")}</h3>
      <p className="text-sm text-muted-foreground">
        {product ? t("Chưa có PR liên kết.", "No linked pull request.") : t(
          "Chưa có PR. Thử phân tích lỗi đồng bộ trên PR #142 bằng dữ liệu mẫu.",
          "No linked PR. Try the sync failure on sample PR #142.",
        )}
      </p>
      {!product && <Button
        variant="outline"
        disabled={comparing}
        onClick={() => {
          setSettings((s) => ({ ...s, ["link:" + task.id]: "142" }));
          notify(
            task.id + " · CI #882 thất bại trên PR #142",
            task.id + " · CI #882 failed on PR #142",
            true, "ci", task.id,
          );
        }}
      >
        {t("Liên kết PR mẫu", "Link sample PR")}
      </Button>}
    </section>
  ) : (
    <section className="min-w-0 space-y-3 rounded-xl border border-border bg-card p-4 sm:p-5">
      <h3 className="text-base font-semibold">{t("Git và CI", "Git and CI")}</h3>
      {team && incident && <div className="space-y-2 text-sm">
        <p className="font-mono text-xs text-muted-foreground">{incidentBranch} → develop</p>
        <p>{product && run.passed
          ? t("Bản sửa đã vượt qua kiểm thử CI.", "The fix passed CI.")
          : product && run.pending
            ? t("Đang chạy CI để xác nhận bản sửa.", "CI is running to verify the fix.")
            : t("Xuan Le đang chờ bản sửa trước khi duyệt.", "Xuan Le is waiting for a fix before approval.")}</p>
        {(!product || (!run.passed && !run.pending)) && <div className="rounded-lg bg-muted p-3 font-mono text-xs leading-5">
          board-sync.test.ts<br />Expected: progress<br /><span className="text-destructive">Received: backlog</span>
        </div>}
      </div>}
      <ul className="space-y-2">
        {links.map(({ id, icon: Icon, detail, tone }) => (
          <li key={id}>
            <Button
              type="button"
              variant="outline"
              className="h-auto w-full justify-start gap-2 py-2 text-left whitespace-normal"
              onClick={() => go("triage")}
              disabled={comparing}
            >
              <Icon className={"shrink-0 " + (tone ?? "")} />
              <span className="min-w-0 flex-1">
                <span className="block">{id}</span>
                <span
                  className={"block text-sm " + (tone ?? "text-muted-foreground")}
                >
                  {detail}
                </span>
              </span>
              <ArrowUpRight className="shrink-0" />
            </Button>
          </li>
        ))}
      </ul>
    </section>
  );
  return (
    <section className="min-w-0 space-y-4" data-detail={split ? "split" : "original"}>
      {!product && !comparing && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          {!team && <a href="#team" className="text-sm font-semibold text-primary underline">{t("Thử từ bảng của nhóm", "Try from team board")}</a>}
          <Button variant="ghost" size="sm" onClick={() => go("board")}>
            <ArrowLeft data-icon="inline-start" />
            {dashboard ? t("Về tổng quan", "Back to overview") : t("Về bảng Kanban", "Back to board")}
          </Button>
          <div
            role="group"
            aria-label={t("Bố cục chi tiết", "Detail layout")}
            className="flex rounded-lg border bg-muted p-1"
          >
            {(["original", "split"] as const).map((layout) => (
              <Button
                key={layout}
                size="sm"
                variant={split === (layout === "split") ? "outline" : "ghost"}
                aria-current={split === (layout === "split") ? "true" : undefined}
                onClick={() => setSettings((s) => ({ ...s, detailLayout: layout }))}
              >
                {layout === "original" ? t("Bản gốc", "Original") : t("Hai ngăn", "Split view")}
              </Button>
            ))}
          </div>
        </div>
      )}
      {split ? (
        <div className="grid items-start gap-4 min-[900px]:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)]">
          {summary}
          <div className="min-w-0 min-[900px]:row-span-2">{git}</div>
          {discussion}
        </div>
      ) : (
        <>
          {summary}
          <div className="grid items-start gap-4 min-[900px]:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)]">
            <div className="min-w-0 space-y-4">
              {discussion}
              {isProductBoard && (
                <>
                  <TaskSummaryPanel
                    key={task.id + ":summary"}
                    workspaceId={taskWorkspaceId}
                    taskId={task.id}
                    taskTitle={title(task)}
                    commentCount={incident ? 2 : 1}
                    boardArchived={taskBoardArchived}
                  />
                  <TaskCollaborationPanel
                    key={task.id + ":collab"}
                    workspaceId={taskWorkspaceId}
                    taskId={task.id}
                    boardId={taskBoardId}
                    boardArchived={taskBoardArchived}
                    revision={collabRev}
                  />
                </>
              )}
            </div>
            {isProductBoard ? (
              <div className="min-w-0 space-y-4">
                <TaskGitEvidencePanel
                  key={task.id + ":git"}
                  workspaceId={taskWorkspaceId}
                  taskId={task.id}
                  onOpenTriage={() => go("triage")}
                  onOpenClusters={() => go("triage")}
                />
                <TaskAiFixPanel
                  key={task.id + ":aifix"}
                  workspaceId={taskWorkspaceId}
                  boardId={taskBoardId}
                  taskId={task.id}
                  boardArchived={taskBoardArchived}
                  onChecklistSaved={() => setCollabRev((v) => v + 1)}
                />
              </div>
            ) : (
              git
            )}
          </div>
        </>
      )}
    </section>
  );
}
