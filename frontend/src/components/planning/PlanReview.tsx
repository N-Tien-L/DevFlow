import { useEffect, useLayoutEffect, useRef, useState, type MouseEvent, type MutableRefObject } from 'react';
import { Link } from 'react-router-dom';
import clsx from 'clsx';
import { listBoards, listBoardSprints, listColumns, listWorkspaceMembers, type ApiRequest } from '../../api/boardApi';
import { createPlannedTasks } from '../../api/planningApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { boardCrudErrorMessage } from '../../board/boardValidation';
import { useCountdown } from '../../hooks/useCountdown';
import { useI18n } from '../../i18n/I18nProvider';
import {
  ApiError,
  FIBONACCI_STORY_POINTS,
  type BoardSummary,
  type ColumnResponse,
  type SprintResponse,
  type TaskPriority,
  type WorkspaceMember,
} from '../../types/board';
import {
  PLANNED_MAX_CHECKLIST_ITEM_LENGTH,
  PLANNED_MAX_CHECKLIST_ITEMS,
  PLANNED_MAX_DESCRIPTION_LENGTH,
  PLANNED_MAX_TITLE_LENGTH,
  type CreatedPlanTask,
  type PlannedTaskInput,
  type PlannedTasksRequest,
  type ProposedPlanTask,
} from '../../types/planning';
import { newId } from '../../utils/newId';
import type { Translate } from '../../utils/translate';
import { Countdown } from '../ask/askShared';
import { linkClass, primaryButtonClass, secondaryButtonClass } from '../auth/FormControls';
import { PRIORITY_KEY } from '../common/UiPrimitives';
import { ALERT_CLASS, FIELD_CLASS } from './planningStyles';

/** What closing the modal would lose. */
export interface ReviewGuard {
  dirty: boolean;
  busy: boolean;
  /** A create was sent and it is not known what became of it. */
  unknown: boolean;
}

interface Props {
  request: ApiRequest;
  workspaceId: string;
  boardId?: string;
  proposed: ProposedPlanTask[];
  guard: MutableRefObject<ReviewGuard>;
  onLink(event: MouseEvent<HTMLElement>): void;
  onCreated(boardId: string, tasks: CreatedPlanTask[]): void;
}

interface Row {
  selected: boolean;
  title: string;
  assigneeId: string;
  /** yyyy-mm-dd */
  due: string;
  sprintId: string;
  priority: TaskPriority | '';
  points: string;
  description: string;
  /** One item per line. */
  checklist: string;
  open: boolean;
  edited: boolean;
}

// One card per task; from 1024 px on the same fields line up as a table.
const GRID_CLASS = 'grid grid-cols-2 gap-2 lg:grid-cols-[minmax(0,2.4fr)_repeat(5,minmax(0,1fr))_auto] lg:items-center';
const LABEL_CLASS = 'mb-1 block text-xs font-semibold text-[var(--df-ink-muted)] lg:sr-only';
const MEMBER_PAGES = 5;

/** A title is one line of text, but a long one wraps so that all of it can be read. */
function TitleField({ label, value, onChange }: { label: string; value: string; onChange(title: string): void }) {
  const field = useRef<HTMLTextAreaElement>(null);
  useLayoutEffect(() => {
    const fit = () => {
      const element = field.current;
      if (!element) return;
      element.style.height = 'auto';
      if (element.scrollHeight) element.style.height = `${element.scrollHeight + 2}px`;
    };
    fit();
    window.addEventListener('resize', fit);
    return () => window.removeEventListener('resize', fit);
  }, [value]);
  return (
    <textarea
      ref={field}
      rows={1}
      value={value}
      maxLength={PLANNED_MAX_TITLE_LENGTH}
      aria-label={label}
      onKeyDown={(event) => { if (event.key === 'Enter' && !event.nativeEvent.isComposing) event.preventDefault(); }}
      onChange={(event) => onChange(event.target.value.replace(/[\r\n]+/g, ' '))}
      className={clsx(FIELD_CLASS, 'resize-none overflow-hidden py-2')}
    />
  );
}

async function allMembers(request: ApiRequest, workspaceId: string, signal: AbortSignal) {
  const members: WorkspaceMember[] = [];
  for (let page = 0; page < MEMBER_PAGES; page += 1) {
    const result = await listWorkspaceMembers(request, workspaceId, '', page, signal);
    members.push(...result.items);
    if (page + 1 >= result.totalPages) break;
  }
  return members;
}

const checklistOf = (row: Row) => row.checklist.split('\n').map((line) => line.trim()).filter(Boolean);

/** The end of that day in the browser's zone, as the calendar view sets a due date. */
function dueInstant(day: string): string | null | undefined {
  if (!day) return null;
  const parsed = new Date(`${day}T23:59`);
  return Number.isFinite(parsed.getTime()) ? parsed.toISOString() : undefined;
}

function plannedTasks(rows: Row[], t: Translate): PlannedTaskInput[] | string {
  const tasks: PlannedTaskInput[] = [];
  for (const [at, row] of rows.entries()) {
    if (!row.selected) continue;
    const index = at + 1;
    const title = row.title.trim();
    if (!title) return t('planning.create.needTitle', { index });
    const checklist = checklistOf(row);
    if (checklist.length > PLANNED_MAX_CHECKLIST_ITEMS || checklist.some((item) => item.length > PLANNED_MAX_CHECKLIST_ITEM_LENGTH)) {
      return t('planning.create.checklistTooLong', { index, items: PLANNED_MAX_CHECKLIST_ITEMS, length: PLANNED_MAX_CHECKLIST_ITEM_LENGTH });
    }
    const dueDate = dueInstant(row.due);
    if (dueDate === undefined) return t('planning.create.badDate', { index });
    tasks.push({
      title,
      description: row.description.trim(),
      priority: row.priority || null,
      assigneeId: row.assigneeId || null,
      dueDate,
      sprintId: row.sprintId || null,
      storyPoints: row.points ? Number(row.points) : null,
      checklist,
    });
  }
  return tasks;
}

/** The server names the refused task by its place in what was sent: `tasks[1]: …`. */
function createErrorMessage(reason: unknown, rows: Row[], t: Translate): string {
  const place = reason instanceof ApiError ? /^tasks\[(\d+)\]/.exec(reason.problem?.detail ?? '') : null;
  const at = place ? rows.map((row, index) => (row.selected ? index : -1)).filter((index) => index >= 0)[Number(place[1])] : undefined;
  const message = refusal(reason, t);
  return at === undefined ? message : t('planning.create.refusedTask', { index: at + 1, message });
}

function refusal(reason: unknown, t: Translate): string {
  switch (problemCode(reason)) {
    case 'BOARD_NOT_FOUND': return t('planning.error.boardGone');
    case 'INVALID_SPRINT_STATE':
    case 'INVALID_TARGET_SPRINT': return t('planning.create.sprintClosed');
    case 'INVALID_ASSIGNEE':
    case 'ASSIGNEE_NOT_MEMBER': return t('boardValidation.theSelectedAssigneeIsNo');
    case AuthErrorCode.RateLimitExceeded: return t('planning.error.limit');
    default: return boardCrudErrorMessage(reason, t('planning.create.failed'), t);
  }
}

export function PlanReview({ request, workspaceId, boardId: fixedBoardId, proposed, guard, onLink, onCreated }: Props) {
  const { t } = useI18n();
  const [rows, setRows] = useState<Row[]>(() => proposed.map((task) => ({
    selected: true, title: task.title, assigneeId: '', due: '', sprintId: '', priority: task.priority ?? '',
    points: '', description: task.description, checklist: task.checklist.join('\n'), open: false, edited: false,
  })));
  const [touched, setTouched] = useState(false);
  const [chosenBoard, setChosenBoard] = useState('');
  const [columnId, setColumnId] = useState('');
  const [boards, setBoards] = useState<BoardSummary[] | null>(null);
  const [members, setMembers] = useState<WorkspaceMember[]>([]);
  const [boardData, setBoardData] = useState<{ boardId: string; columns: ColumnResponse[]; sprints: SprintResponse[] } | null>(null);
  const [loadFailed, setLoadFailed] = useState(false);
  const [reload, setReload] = useState(0);
  const [busy, setBusy] = useState(false);
  const [locked, setLocked] = useState(false);
  const [error, setError] = useState<{ message: string; conflict?: boolean; until?: number } | null>(null);
  /** Tries that ended without a clear answer. */
  const [unclear, setUnclear] = useState(0);
  const wait = useCountdown();
  /** The last body that was sent: an unchanged retry keeps its planId. */
  const sent = useRef<{ boardId: string; content: string; body: PlannedTasksRequest } | null>(null);
  const creating = useRef(false);

  const boardId = fixedBoardId ?? (chosenBoard || boards?.[0]?.id || '');

  useEffect(() => {
    const controller = new AbortController();
    setLoadFailed(false);
    Promise.all([
      allMembers(request, workspaceId, controller.signal),
      fixedBoardId ? null : listBoards(request, workspaceId, 0, controller.signal),
    ]).then(([people, page]) => {
      if (controller.signal.aborted) return;
      setMembers(people);
      if (page) setBoards(page.items.filter((board) => !board.archived));
    }).catch(() => {
      if (!controller.signal.aborted) setLoadFailed(true);
    });
    return () => controller.abort();
  }, [request, workspaceId, fixedBoardId, reload]);

  useEffect(() => {
    if (!boardId) return undefined;
    const controller = new AbortController();
    Promise.all([listColumns(request, boardId, controller.signal), listBoardSprints(request, boardId, controller.signal)])
      .then(([columns, sprints]) => {
        if (controller.signal.aborted) return;
        setBoardData({
          boardId,
          columns: [...columns].sort((a, b) => a.position - b.position),
          sprints: sprints.filter((sprint) => sprint.status !== 'COMPLETED'),
        });
      }).catch(() => {
        if (!controller.signal.aborted) setLoadFailed(true);
      });
    return () => controller.abort();
  }, [request, boardId, reload]);

  useEffect(() => {
    guard.current = { dirty: touched || locked || busy, busy, unknown: locked };
  }, [guard, touched, locked, busy]);

  const data = boardData?.boardId === boardId ? boardData : null;
  const column = data?.columns.find((item) => item.id === columnId)
    ?? data?.columns.find((item) => item.statusCategory === 'TODO')
    ?? data?.columns[0];
  const selected = rows.filter((row) => row.selected).length;
  const frozen = busy || locked;

  const edit = (at: number, patch: Partial<Row>) => {
    setRows((all) => all.map((row, index) => (index === at
      ? { ...row, ...patch, edited: row.edited || patch.selected === undefined }
      : row)));
    setTouched(true);
    setError(null);
  };

  const chooseBoard = (next: string) => {
    setChosenBoard(next);
    setColumnId('');
    setRows((all) => all.map((row) => ({ ...row, sprintId: '' })));
    setTouched(true);
    setError(null);
  };

  const create = async () => {
    if (creating.current || wait.active) return;
    // While the outcome is unknown exactly the same body goes out again, whatever has loaded since.
    let attempt = locked ? sent.current : null;
    if (!attempt) {
      if (!column) return;
      const tasks = plannedTasks(rows, t);
      if (typeof tasks === 'string') {
        setError({ message: tasks });
        return;
      }
      if (tasks.length === 0) return;
      const content = JSON.stringify([boardId, column.id, tasks]);
      const planId = sent.current?.content === content ? sent.current.body.planId : newId();
      const edited = rows.filter((row) => row.selected && row.edited).length;
      attempt = { boardId, content, body: { planId, columnId: column.id, tasks, proposed: proposed.length, edited } };
      sent.current = attempt;
    }
    creating.current = true;
    setBusy(true);
    setError(null);
    try {
      const result = await createPlannedTasks(request, attempt.boardId, attempt.body);
      guard.current = { dirty: false, busy: false, unknown: false };
      onCreated(attempt.boardId, result.tasks);
    } catch (reason) {
      const conflict = problemCode(reason) === 'PLAN_CONFLICT';
      const unknown = !(reason instanceof ApiError) || reason.uncertain || reason.status === 0;
      // A limit on the retry says nothing about the first attempt.
      if (unknown) setUnclear((count) => count + 1);
      setLocked(unknown || (locked && reason instanceof ApiError && reason.status === 429));
      const limited = reason instanceof ApiError && reason.status === 429;
      const seconds = limited ? retryAfterSeconds(reason) ?? 5 : 0;
      if (seconds) wait.start(seconds);
      setError(unknown ? null : {
        message: conflict ? t('planning.create.conflict') : createErrorMessage(reason, rows, t),
        conflict,
        until: seconds ? Date.now() + seconds * 1000 : undefined,
      });
    } finally {
      creating.current = false;
      setBusy(false);
    }
  };

  const noBoard = !fixedBoardId && boards?.length === 0;

  return (
    <form className="space-y-3" noValidate onSubmit={(event) => { event.preventDefault(); void create(); }}>
      <h3 tabIndex={-1} data-plan-heading className="sr-only">{t('planning.review', { count: rows.length })}</h3>
      <fieldset disabled={frozen} className="min-w-0 space-y-3">
        <div className="grid gap-2 sm:grid-cols-2">
          {!fixedBoardId && (
            <label className="block text-sm font-semibold">
              {t('planning.board')}
              <select value={boardId} onChange={(event) => chooseBoard(event.target.value)} className={clsx(FIELD_CLASS, 'mt-1 font-normal')}>
                {(boards ?? []).map((board) => <option key={board.id} value={board.id}>{board.name}</option>)}
              </select>
            </label>
          )}
          <label className="block text-sm font-semibold">
            {t('planning.column')}
            <select
              value={column?.id ?? ''}
              onChange={(event) => { setColumnId(event.target.value); setTouched(true); setError(null); }}
              className={clsx(FIELD_CLASS, 'mt-1 font-normal')}
            >
              {(data?.columns ?? []).map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}
            </select>
          </label>
        </div>

        <div aria-hidden="true" className={clsx(GRID_CLASS, 'hidden! px-3 text-xs font-semibold text-[var(--df-ink-muted)] lg:grid!')}>
          <span>{t('planning.task.title')}</span>
          <span>{t('planning.task.assignee')}</span>
          <span>{t('planning.task.due')}</span>
          <span>{t('planning.task.sprint')}</span>
          <span>{t('planning.task.priority')}</span>
          <span>{t('planning.task.points')}</span>
          <span className="invisible px-4 text-sm">{t('planning.task.details')}</span>
        </div>

        <ul className="space-y-2">
          {rows.map((row, at) => {
            const index = at + 1;
            const named = (field: string) => t('planning.task.of', { field, index });
            return (
              <li key={at} data-testid="plan-task" className="rounded-xl border border-[var(--df-border)] p-3">
                <div className={GRID_CLASS}>
                  <div className="col-span-2 flex min-w-0 items-center gap-2 lg:col-span-1">
                    <input
                      type="checkbox"
                      checked={row.selected}
                      aria-label={t('planning.task.select', { index })}
                      onChange={(event) => edit(at, { selected: event.target.checked })}
                      className="size-5 shrink-0"
                    />
                    <TitleField label={named(t('planning.task.title'))} value={row.title} onChange={(title) => edit(at, { title })} />
                  </div>
                  <label className="min-w-0">
                    <span className={LABEL_CLASS}>{t('planning.task.assignee')}</span>
                    <select aria-label={named(t('planning.task.assignee'))} value={row.assigneeId} onChange={(event) => edit(at, { assigneeId: event.target.value })} className={FIELD_CLASS}>
                      <option value="">{t('planning.task.nobody')}</option>
                      {members.map((member) => <option key={member.userId} value={member.userId}>{member.fullName}</option>)}
                    </select>
                  </label>
                  <label className="min-w-0">
                    <span className={LABEL_CLASS}>{t('planning.task.due')}</span>
                    <input type="date" aria-label={named(t('planning.task.due'))} value={row.due} onChange={(event) => edit(at, { due: event.target.value })} className={FIELD_CLASS} />
                  </label>
                  <label className="min-w-0">
                    <span className={LABEL_CLASS}>{t('planning.task.sprint')}</span>
                    <select aria-label={named(t('planning.task.sprint'))} value={row.sprintId} onChange={(event) => edit(at, { sprintId: event.target.value })} className={FIELD_CLASS}>
                      <option value="">{t('planning.task.noSprint')}</option>
                      {(data?.sprints ?? []).map((sprint) => <option key={sprint.id} value={sprint.id}>{sprint.name}</option>)}
                    </select>
                  </label>
                  <label className="min-w-0">
                    <span className={LABEL_CLASS}>{t('planning.task.priority')}</span>
                    <select aria-label={named(t('planning.task.priority'))} value={row.priority} onChange={(event) => edit(at, { priority: event.target.value as Row['priority'] })} className={FIELD_CLASS}>
                      <option value="">{t('planning.task.noPriority')}</option>
                      {(Object.keys(PRIORITY_KEY) as TaskPriority[]).map((item) => <option key={item} value={item}>{t(PRIORITY_KEY[item])}</option>)}
                    </select>
                  </label>
                  <label className="min-w-0">
                    <span className={LABEL_CLASS}>{t('planning.task.points')}</span>
                    <select aria-label={named(t('planning.task.points'))} value={row.points} onChange={(event) => edit(at, { points: event.target.value })} className={FIELD_CLASS}>
                      <option value="">—</option>
                      {FIBONACCI_STORY_POINTS.map((points) => <option key={points} value={String(points)}>{points}</option>)}
                    </select>
                  </label>
                  <button
                    type="button"
                    aria-expanded={row.open}
                    aria-label={named(t('planning.task.details'))}
                    // Showing a field is not an edit.
                    onClick={() => setRows((all) => all.map((item, i) => (i === at ? { ...item, open: !item.open } : item)))}
                    className={clsx(secondaryButtonClass, 'min-h-10! self-end lg:self-center')}
                  >
                    {t('planning.task.details')}
                  </button>
                </div>
                {row.open && (
                  <div className="mt-2 grid gap-2 lg:grid-cols-2">
                    <label className="block text-xs font-semibold text-[var(--df-ink-muted)]">
                      {t('planning.task.description')}
                      <textarea rows={4} maxLength={PLANNED_MAX_DESCRIPTION_LENGTH} aria-label={named(t('planning.task.description'))} value={row.description} onChange={(event) => edit(at, { description: event.target.value })} className={clsx(FIELD_CLASS, 'mt-1 py-2 font-normal')} />
                    </label>
                    <label className="block text-xs font-semibold text-[var(--df-ink-muted)]">
                      {t('planning.task.checklist')}
                      <textarea rows={4} aria-label={named(t('planning.task.checklist'))} value={row.checklist} onChange={(event) => edit(at, { checklist: event.target.value })} className={clsx(FIELD_CLASS, 'mt-1 py-2 font-normal')} />
                    </label>
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      </fieldset>

      {!data && !loadFailed && !noBoard && <p role="status" className="text-sm text-[var(--df-ink-muted)]">{t('planning.load.loading')}</p>}
      {noBoard && <p role="status" className="text-sm">{t('planning.load.noBoard')}</p>}
      {loadFailed && (
        <div role="alert" className={ALERT_CLASS}>
          <p>{t('planning.load.failed')}</p>
          <button type="button" onClick={() => setReload((value) => value + 1)} className={secondaryButtonClass}>{t('common.retry')}</button>
        </div>
      )}
      {locked && !busy && <p role="alert" className={ALERT_CLASS}>{t('planning.create.unknown')}</p>}
      {locked && !busy && unclear > 1 && (
        <div className="flex flex-wrap items-center gap-3 text-sm">
          <p className="min-w-0 flex-1 basis-60">{t('planning.create.editAnywayHint')}</p>
          <button
            type="button"
            onClick={() => {
              sent.current = null;
              setLocked(false);
              setUnclear(0);
              setTouched(true);
            }}
            className={secondaryButtonClass}
          >
            {t('planning.create.editAnyway')}
          </button>
        </div>
      )}
      {error && (
        <div role="alert" className={ALERT_CLASS}>
          <p>{error.message}</p>
          {error.until && wait.active && <p>{t('planning.error.retryIn')} <Countdown until={error.until} /></p>}
          {error.conflict && sent.current && (
            <Link to={`/boards/${sent.current.boardId}`} onClick={onLink} className={linkClass}>{t('planning.create.openBoard')}</Link>
          )}
        </div>
      )}

      <button
        type="submit"
        disabled={busy || wait.active || (!locked && (!column || selected === 0))}
        className={primaryButtonClass}
      >
        {busy ? t('planning.create.busy') : locked ? t('common.retry') : t('planning.create.button', { count: selected })}
      </button>
    </form>
  );
}
