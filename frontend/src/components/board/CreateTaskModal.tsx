import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent, SyntheticEvent } from 'react';
import clsx from 'clsx';
import { createTask, createTaskFromTemplate, listBoardTaskTemplates } from '../../api/boardApi';
import { AuthErrorCode, fieldErrors, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import {
  FIBONACCI_STORY_POINTS,
  type ColumnResponse,
  type TaskIssueType,
  type TaskListItem,
  type TaskPriority,
  type TaskTemplate,
  type WorkspaceMember,
} from '../../types/board';
import { useCountdown } from '../../hooks/useCountdown';
import {
  TASK_TITLE_MAX_LENGTH,
  TASK_DESCRIPTION_MAX_LENGTH,
  validateTaskTitle,
  validateTaskDescription,
  validateScheduleRange,
  boardCrudErrorMessage,
  localizedFieldError,
} from '../../board/boardValidation';
import { AlertCircleIcon, CalendarIcon, CheckSquareIcon, PlusIcon, SparklesIcon, XIcon } from '../common/Icons';
import { ISSUE_TYPE_LABEL, LoadingSpinner, PRIORITY_LABEL } from '../common/UiPrimitives';
import { TaskAssigneeMultiPicker } from './TaskAssigneeMultiPicker';
import { useI18n } from '../../i18n/I18nProvider';

export interface CreateTaskModalProps {
  columns: ColumnResponse[];
  initialColumnId: string;
  workspaceMembers: WorkspaceMember[];
  onClose(): void;
  onCreated(task: TaskListItem): void;
}

const PRIORITIES: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
const ISSUE_TYPES: TaskIssueType[] = ['TASK', 'BUG', 'FEATURE', 'CHORE'];

export function CreateTaskModal({
  columns,
  initialColumnId,
  workspaceMembers,
  onClose,
  onCreated,
}: CreateTaskModalProps) {
  const { t } = useI18n();
  const { request } = useAuth();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const titleRef = useRef<HTMLInputElement | null>(null);
  const mountedRef = useRef(true);
  const submittingRef = useRef(false);
  const [busy, setBusy] = useState(false);
  const [columnId, setColumnId] = useState(
    () => columns.find((column) => column.id === initialColumnId)?.id ?? columns[0]?.id ?? '',
  );
  // Derive an active column ID so a concurrent column deletion via STOMP never leaves the select stale.
  const effectiveColumnId = columns.some((column) => column.id === columnId) ? columnId : (columns[0]?.id ?? '');
  const [title, setTitle] = useState('');
  const [description, setDescription] = useState('');
  const [priority, setPriority] = useState<TaskPriority>('MEDIUM');
  const [issueType, setIssueType] = useState<TaskIssueType>('TASK');
  const [storyPoints, setStoryPoints] = useState<string>('');
  const [assigneeIds, setAssigneeIds] = useState<string[]>([]);
  const [startLocal, setStartLocal] = useState('');
  const [dueLocal, setDueLocal] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [titleError, setTitleError] = useState<string | null>(null);
  const [descriptionError, setDescriptionError] = useState<string | null>(null);
  const [scheduleError, setScheduleError] = useState<string | null>(null);
  const [templateState, setTemplateState] = useState<{ boardId: string; items: TaskTemplate[] }>({
    boardId: '',
    items: [],
  });
  const [selectedTemplateId, setSelectedTemplateId] = useState<string | null>(null);
  const wait = useCountdown();
  const boardId = columns[0]?.boardId ?? '';
  const templates = templateState.boardId === boardId ? templateState.items : [];
  const selectedTemplate = templates.find((item) => item.id === selectedTemplateId) ?? null;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (dialog && !dialog.open) {
      if (typeof dialog.showModal === 'function') dialog.showModal();
      else dialog.setAttribute('open', '');
    }
    titleRef.current?.focus();
  }, []);

  useEffect(() => {
    if (!boardId) return undefined;
    const controller = new AbortController();
    let active = true;
    void listBoardTaskTemplates(request, boardId, controller.signal)
      .then((result) => {
        if (active && mountedRef.current && !controller.signal.aborted && Array.isArray(result)) {
          setTemplateState({ boardId, items: result });
        }
      })
      .catch(() => {
        // Template lookup is optional enhancement; manual task creation always stays available.
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [boardId, request]);

  const applyTemplate = (template: TaskTemplate | null) => {
    setError(null);
    if (!template) {
      setSelectedTemplateId(null);
      return;
    }
    setSelectedTemplateId(template.id);
    setIssueType(template.defaultIssueType);
    setPriority(template.defaultPriority);
    setStoryPoints(template.defaultStoryPoints !== null ? String(template.defaultStoryPoints) : '');
    setDescription(template.descriptionTemplate ?? '');
    setDescriptionError(null);
  };

  const requestClose = useCallback(() => {
    if (busy || submittingRef.current) return;
    dialogRef.current?.close?.();
    onClose();
  }, [busy, onClose]);

  const handleCancel = (event: SyntheticEvent<HTMLDialogElement>) => {
    event.preventDefault();
    requestClose();
  };

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (submittingRef.current || busy || wait.active) return;
    setError(null);
    setTitleError(null);
    setDescriptionError(null);
    setScheduleError(null);

    const titleProblem = validateTaskTitle(title, t);
    if (titleProblem) {
      setTitleError(titleProblem);
      titleRef.current?.focus();
      return;
    }
    const descriptionProblem = validateTaskDescription(description, t);
    if (descriptionProblem) {
      setDescriptionError(descriptionProblem);
      return;
    }
    if (!effectiveColumnId) {
      setError(t('createTask.selectTheColumnForThe'));
      return;
    }

    let startDate: string | null = null;
    if (startLocal.trim()) {
      const parsed = new Date(startLocal);
      if (!Number.isFinite(parsed.getTime())) {
        setScheduleError(t('createTask.theStartDateIsNot'));
        return;
      }
      startDate = parsed.toISOString();
    }

    let dueDate: string | null = null;
    if (dueLocal.trim()) {
      const parsed = new Date(dueLocal);
      if (!Number.isFinite(parsed.getTime())) {
        setScheduleError(t('boardValidation.theDueDateIsNot'));
        return;
      }
      dueDate = parsed.toISOString();
    }

    const rangeProblem = validateScheduleRange(startDate, dueDate, t);
    if (rangeProblem) {
      setScheduleError(rangeProblem);
      return;
    }
    submittingRef.current = true;
    setBusy(true);
    try {
      const primaryAssigneeId = assigneeIds[0] ?? null;
      const created = selectedTemplate
        ? await createTaskFromTemplate(request, effectiveColumnId, {
          templateId: selectedTemplate.id,
          title: title.trim(),
          description: description.trim() ? description : null,
          priority,
          assigneeId: primaryAssigneeId,
          dueDate,
          issueType,
          storyPoints: storyPoints ? Number(storyPoints) : null,
        })
        : await createTask(request, effectiveColumnId, {
          title: title.trim(),
          description: description.trim() ? description : null,
          priority,
          assigneeId: primaryAssigneeId,
          assigneeIds,
          ...(startDate ? { startDate } : {}),
          dueDate,
          issueType,
          storyPoints: storyPoints ? Number(storyPoints) : null,
        });
      if (!mountedRef.current) return;
      dialogRef.current?.close?.();
      onCreated(created);
    } catch (reason) {
      if (!mountedRef.current) return;
      const errors = fieldErrors(reason);
      let handledField = false;
      if (errors.title) {
        setTitleError(localizedFieldError('taskTitle', title, t));
        handledField = true;
      }
      if (errors.description) {
        setDescriptionError(localizedFieldError('taskDescription', description, t));
        handledField = true;
      }
      if (problemCode(reason) === 'INVALID_DATE_RANGE') {
        setScheduleError(t('boardValidation.theStartDateMustBe'));
        handledField = true;
      }
      if (problemCode(reason) === AuthErrorCode.RateLimitExceeded) {
        wait.start(retryAfterSeconds(reason) ?? 5);
      }
      if (!handledField) {
        setError(boardCrudErrorMessage(reason, t('createTask.couldNotCreateTheTask'), t));
      }
    } finally {
      submittingRef.current = false;
      if (mountedRef.current) {
        setBusy(false);
      }
    }
  };

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="create-task-title"
      onCancel={handleCancel}
      onClick={(event) => { if (event.target === event.currentTarget) requestClose(); }}
      className="devflow-dialog m-auto max-h-[min(94dvh,760px)] w-[calc(100vw-24px)] max-w-lg overflow-hidden rounded-xl border border-slate-200 bg-white p-0 text-slate-900 shadow-xl"
    >
      <div className="flex max-h-[min(94dvh,760px)] flex-col">
        <header className="flex shrink-0 items-start justify-between gap-3 border-b border-slate-200/85 bg-white px-5 py-4 sm:px-6">
          <div className="min-w-0 flex-1">
            <h2 id="create-task-title" className="text-lg font-bold tracking-tight text-slate-950">
              {t('createTask.createTask')}
            </h2>
          </div>
          <button
            type="button"
            onClick={requestClose}
            disabled={busy}
            aria-label={t('common.close')}
            className="inline-flex size-9 shrink-0 items-center justify-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
          >
            <XIcon className="size-4" />
          </button>
        </header>

        <form onSubmit={handleSubmit} noValidate className="flex min-h-0 flex-1 flex-col">
          <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4 sm:px-6">
            {error && (
              <div className="mb-4 flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3.5 text-sm text-rose-900" role="alert">
                <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                <span>{error}</span>
              </div>
            )}

            {/* Dùng mẫu (Bug / Feature / Tùy chỉnh) — T-075 */}
            {templates.length > 0 && (
              <section className="mb-4 rounded-xl border border-indigo-100 bg-indigo-50/50 p-3" aria-label={t('createTask.useATaskTemplate')}>
                <div className="mb-2 flex items-center justify-between gap-2">
                  <span className="inline-flex items-center gap-1.5 text-xs font-bold uppercase tracking-wider text-indigo-800">
                    <SparklesIcon className="size-3.5 text-indigo-600" />
                    <span>{t('createTask.useATemplateBugFeature')}</span>
                  </span>
                  {selectedTemplate && (
                    <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-indigo-700">
                      <CheckSquareIcon className="size-3" />
                      <span>{t('createTask.checklistItems', { count: selectedTemplate.checklistItems.length })}</span>
                    </span>
                  )}
                </div>
                <div className="flex flex-wrap gap-1.5" role="group" aria-label={t('createTask.selectATaskTemplate')}>
                  <button
                    type="button"
                    disabled={busy}
                    aria-pressed={selectedTemplate === null}
                    onClick={() => applyTemplate(null)}
                    className={clsx(
                      'inline-flex min-h-8 items-center rounded-lg border px-2.5 py-1 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                      selectedTemplate === null
                        ? 'border-indigo-600 bg-indigo-600 text-white shadow-2xs'
                        : 'border-slate-200 bg-white text-slate-700 hover:border-indigo-300 hover:text-indigo-700',
                    )}
                  >
                    {t('createTask.blank')}
                  </button>
                  {templates.map((tpl) => {
                    const active = selectedTemplate?.id === tpl.id;
                    return (
                      <button
                        key={tpl.id}
                        type="button"
                        disabled={busy}
                        aria-pressed={active}
                        onClick={() => applyTemplate(tpl)}
                        className={clsx(
                          'inline-flex min-h-8 items-center gap-1.5 rounded-lg border px-2.5 py-1 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                          active
                            ? 'border-indigo-600 bg-indigo-600 text-white shadow-2xs'
                            : 'border-slate-200 bg-white text-slate-700 hover:border-indigo-300 hover:text-indigo-700',
                        )}
                      >
                        <span>{tpl.name}</span>
                        {tpl.builtIn && (
                          <span
                            className={clsx(
                              'rounded px-1 py-0.5 text-[10px] font-bold uppercase',
                              active ? 'bg-white/20 text-white' : 'bg-indigo-100 text-indigo-700',
                            )}
                          >
                            {tpl.builtInKey === 'BUG' ? 'Bug' : 'Feature'}
                          </span>
                        )}
                      </button>
                    );
                  })}
                </div>
                {selectedTemplate && (
                  <p className="mt-2 text-xs text-indigo-900/90">
                    {t('createTask.applyingTemplate')}{' '}<strong>{selectedTemplate.name}</strong> ({ISSUE_TYPE_LABEL[selectedTemplate.defaultIssueType]} · {PRIORITY_LABEL[selectedTemplate.defaultPriority]}
                    {selectedTemplate.defaultStoryPoints !== null ? ` · ${selectedTemplate.defaultStoryPoints} SP` : ''}
                    {selectedTemplate.checklistItems.length > 0 ? t('createTask.createsChecklistItemsAutomatically', { count: selectedTemplate.checklistItems.length }) : ''}).
                  </p>
                )}
              </section>
            )}

            {/* Tiêu đề */}
            <label className="block mb-4">
              <span className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">
                {t('boardList.title')}
              </span>
              <input
                ref={titleRef}
                required
                maxLength={TASK_TITLE_MAX_LENGTH}
                autoFocus
                disabled={busy}
                aria-invalid={titleError ? true : undefined}
                aria-describedby={titleError ? 'create-task-title-error' : undefined}
                value={title}
                onChange={(event) => {
                  setTitle(event.target.value);
                  setTitleError(null);
                }}
                className="min-h-11 w-full rounded-xl border border-slate-300/90 bg-white px-3.5 py-2.5 text-base font-semibold text-slate-950 shadow-2xs outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-50 disabled:text-slate-600"
              />
              {titleError && (
                <p id="create-task-title-error" className="mt-1.5 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
                  {titleError}
                </p>
              )}
              <div className="mt-1.5 flex justify-end text-[11px] text-slate-500">
                <span className="tabular-nums">
                  {[...title].length.toLocaleString(t('board.numberLocale'))} / {TASK_TITLE_MAX_LENGTH.toLocaleString(t('board.numberLocale'))}
                </span>
              </div>
            </label>

            {/* Cột */}
            <label className="block mb-4">
              <span className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">
                {t('boardList.column')}
              </span>
              <select
                value={effectiveColumnId}
                onChange={(event) => setColumnId(event.target.value)}
                disabled={busy}
                className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm font-medium text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
              >
                {columns.map((column) => (
                  <option key={column.id} value={column.id}>
                    {column.name}
                  </option>
                ))}
              </select>
            </label>

            {/* Độ ưu tiên */}
            <label className="block mb-4">
              <span className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">
                {t('createTask.priority')}
              </span>
              <select
                value={priority}
                onChange={(event) => setPriority(event.target.value as TaskPriority)}
                disabled={busy}
                className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm font-medium text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
              >
                {PRIORITIES.map((item) => (
                  <option key={item} value={item}>{PRIORITY_LABEL[item]}</option>
                ))}
              </select>
            </label>

            {/* Người phụ trách */}
            <div className="mb-4">
              <TaskAssigneeMultiPicker
                id="create-task-assignees"
                label={t('boardList.assignee')}
                selectedIds={assigneeIds}
                members={workspaceMembers}
                disabled={busy}
                onChange={setAssigneeIds}
              />
            </div>

            {/* Loại công việc & Story Points */}
            <div className="mb-4 grid grid-cols-1 gap-3 sm:grid-cols-2">
              <label className="block">
                <span className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">
                  {t('createTask.issueType')}
                </span>
                <select
                  id="create-task-issue-type"
                  aria-label={t('createTask.issueType')}
                  value={issueType}
                  onChange={(event) => setIssueType(event.target.value as TaskIssueType)}
                  disabled={busy}
                  className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm font-medium text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                >
                  {ISSUE_TYPES.map((item) => (
                    <option key={item} value={item}>{ISSUE_TYPE_LABEL[item]}</option>
                  ))}
                </select>
              </label>

              <label className="block">
                <span className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">
                  Story Points
                </span>
                <select
                  id="create-task-story-points"
                  aria-label="Story Points"
                  value={storyPoints}
                  onChange={(event) => setStoryPoints(event.target.value)}
                  disabled={busy}
                  className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm font-medium text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                >
                  <option value="">{t('createTask.notEstimated')}</option>
                  {FIBONACCI_STORY_POINTS.map((points) => (
                    <option key={points} value={String(points)}>{points}</option>
                  ))}
                </select>
              </label>
            </div>

            {/* Ngày bắt đầu & Hạn chót */}
            <div className="mb-4">
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <label className="block">
                  <span className="mb-1.5 inline-flex items-center gap-1.5 text-xs font-bold uppercase tracking-wider text-slate-500">
                    <CalendarIcon className="size-3.5 text-slate-500" />
                    <span>{t('boardTimeline.startDate')}</span>
                  </span>
                  <input
                    id="create-task-start-input"
                    type="datetime-local"
                    value={startLocal}
                    onChange={(event) => {
                      setStartLocal(event.target.value);
                      setScheduleError(null);
                    }}
                    disabled={busy}
                    aria-invalid={scheduleError ? true : undefined}
                    aria-describedby={scheduleError ? 'create-task-schedule-error' : undefined}
                    className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                  />
                </label>

                <label className="block">
                  <span className="mb-1.5 inline-flex items-center gap-1.5 text-xs font-bold uppercase tracking-wider text-slate-500">
                    <CalendarIcon className="size-3.5 text-slate-500" />
                    <span>{t('createTask.dueDate')}</span>
                  </span>
                  <input
                    id="create-task-due-input"
                    type="datetime-local"
                    value={dueLocal}
                    onChange={(event) => {
                      setDueLocal(event.target.value);
                      setScheduleError(null);
                    }}
                    disabled={busy}
                    aria-invalid={scheduleError ? true : undefined}
                    aria-describedby={scheduleError ? 'create-task-schedule-error' : undefined}
                    className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                  />
                </label>
              </div>
              {scheduleError && (
                <p id="create-task-schedule-error" className="mt-1.5 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
                  {scheduleError}
                </p>
              )}
            </div>

            {/* Mô tả */}
            <label className="block mb-4">
              <span className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">
                {t('boardSettings.description')}
              </span>
              <textarea
                rows={6}
                maxLength={TASK_DESCRIPTION_MAX_LENGTH}
                disabled={busy}
                aria-invalid={descriptionError ? true : undefined}
                aria-describedby={descriptionError ? 'create-task-description-error' : undefined}
                value={description}
                onChange={(event) => {
                  setDescription(event.target.value);
                  setDescriptionError(null);
                }}
                placeholder={t('createTask.requirementsAcceptanceCriteriaOrTechnical')}
                className="font-mono-code w-full resize-y rounded-xl border border-slate-200/90 bg-slate-50/60 p-3 text-sm leading-6 text-slate-900 outline-none transition placeholder:font-sans placeholder:text-slate-400 focus:border-indigo-500 focus:bg-white focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100/80 disabled:text-slate-600"
              />
              {descriptionError && (
                <p id="create-task-description-error" className="mt-1.5 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
                  {descriptionError}
                </p>
              )}
              <div className="mt-1.5 flex justify-end text-[11px] text-slate-500">
                <span className="tabular-nums">
                  {[...description].length.toLocaleString(t('board.numberLocale'))} / {TASK_DESCRIPTION_MAX_LENGTH.toLocaleString(t('board.numberLocale'))}
                </span>
              </div>
            </label>
          </div>

          {/* Sticky Modal Action Footer */}
          <footer className="flex shrink-0 flex-wrap items-center justify-between gap-3 border-t border-slate-200/85 bg-slate-50/90 px-4 py-3 sm:px-6 sm:py-3.5">
            <button
              type="button"
              onClick={requestClose}
              disabled={busy}
              className="inline-flex min-h-10 items-center justify-center rounded-xl border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
            >
              {t('common.cancel')}
            </button>
            <button
              type="submit"
              disabled={busy || wait.active}
              className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white shadow-xs shadow-indigo-600/20 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 disabled:cursor-not-allowed disabled:opacity-50"
            >
              {busy ? <LoadingSpinner className="size-4 text-white" /> : <PlusIcon className="size-4" />}
              <span>{busy ? t('column.creating') : wait.active ? t('aiBoardDraft.tryAgainInSeconds', { remaining: wait.remaining }) : t('createTask.createTask')}</span>
            </button>
          </footer>
        </form>
      </div>
    </dialog>
  );
}
