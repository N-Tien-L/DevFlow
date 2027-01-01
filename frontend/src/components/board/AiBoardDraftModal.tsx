import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent, SyntheticEvent } from 'react';
import clsx from 'clsx';
import { proposeBoardDraft } from '../../api/aiApi';
import { createBoardFromDraft } from '../../api/boardApi';
import { AuthErrorCode, problemCode, problemMessage, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { diffCalendarDays, formatIsoDate } from '../../board/scheduleDateUtils';
import { useCountdown } from '../../hooks/useCountdown';
import { useStableT } from '../../utils/useStableT';
import { useI18n } from '../../i18n/I18nProvider';
import { FIELD_CLASS } from '../planning/planningStyles';
import {
  BOARD_DRAFT_COLUMN_CATEGORIES,
  BOARD_DRAFT_MAX_BOARD_NAME_LENGTH,
  BOARD_DRAFT_MAX_CHECKLIST_ITEMS,
  BOARD_DRAFT_MAX_CHECKLIST_ITEM_LENGTH,
  BOARD_DRAFT_MAX_COLUMN_NAME_LENGTH,
  BOARD_DRAFT_MAX_COLUMNS,
  BOARD_DRAFT_MAX_DESCRIPTION_LENGTH,
  BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH,
  BOARD_DRAFT_MAX_TASK_TITLE_LENGTH,
  BOARD_DRAFT_MAX_TASKS,
  BOARD_DRAFT_MIN_COLUMNS,
  BOARD_DRAFT_MIN_TASKS,
  BOARD_DRAFT_PRIORITIES,
  type BoardDraftColumnCategory,
  type BoardDraftProposal,
} from '../../types/ai';
import { ApiError, type BoardResponse, type TaskPriority } from '../../types/board';
import {
  AlertCircleIcon,
  PlusIcon,
  RefreshIcon,
  SparklesIcon,
  TrashIcon,
  XIcon,
} from '../common/Icons';
import { LoadingSpinner, PRIORITY_KEY } from '../common/UiPrimitives';
import { type Translate } from '../../utils/translate';
import { newId } from '../../utils/newId';

export interface AiBoardDraftModalProps {
  workspaceId: string;
  workspaceName: string;
  onClose(): void;
  onCreated(board: BoardResponse): void;
  /** Adds team size, deadline and what they compare to. */
  planning?: boolean;
}

interface EditableColumn {
  id: number;
  name: string;
  statusCategory: BoardDraftColumnCategory;
}

interface EditableTask {
  id: number;
  columnIndex: number;
  title: string;
  description: string;
  priority: TaskPriority | null;
  checklist: string;
}

interface EditableBoardDraft {
  sourceDescriptionSummary: string;
  boardName: string;
  columns: EditableColumn[];
  tasks: EditableTask[];
}

function checklistLines(value: string): string[] {
  return value
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean);
}

function isAbort(reason: unknown): boolean {
  return (
    (reason instanceof DOMException && reason.name === 'AbortError') ||
    (reason instanceof Error && reason.name === 'AbortError')
  );
}

function browserTimeZone(): string | undefined {
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  return zone && zone !== 'Etc/Unknown' ? zone : undefined;
}

function validateEditableDraft(draft: EditableBoardDraft, t: Translate): string | null {
  const name = draft.boardName.trim();
  if (!name) return t('boardValidation.enterABoardName');
  if (name.length > BOARD_DRAFT_MAX_BOARD_NAME_LENGTH) {
    return t('aiBoardDraft.boardNamesCannotBeLonger', { boardDraftMaxBoardNameLength: BOARD_DRAFT_MAX_BOARD_NAME_LENGTH });
  }
  if (draft.columns.length < BOARD_DRAFT_MIN_COLUMNS || draft.columns.length > BOARD_DRAFT_MAX_COLUMNS) {
    return t('aiBoardDraft.aBoardNeedsToColumns', { boardDraftMinColumns: BOARD_DRAFT_MIN_COLUMNS, boardDraftMaxColumns: BOARD_DRAFT_MAX_COLUMNS });
  }
  const seenColumns = new Set<string>();
  for (let i = 0; i < draft.columns.length; i += 1) {
    const colName = draft.columns[i].name.trim();
    if (!colName) return t('aiBoardDraft.columnNeedsAName', { value: i + 1 });
    if (colName.length > BOARD_DRAFT_MAX_COLUMN_NAME_LENGTH) {
      return t('aiBoardDraft.theNameOfColumnCannot', { value: i + 1, boardDraftMaxColumnNameLength: BOARD_DRAFT_MAX_COLUMN_NAME_LENGTH });
    }
    const normalized = colName.toLowerCase();
    if (seenColumns.has(normalized)) {
      return t('aiBoardDraft.theColumnNameIsUsed', { colName });
    }
    seenColumns.add(normalized);
  }
  if (draft.tasks.length < BOARD_DRAFT_MIN_TASKS || draft.tasks.length > BOARD_DRAFT_MAX_TASKS) {
    return t('aiBoardDraft.aBoardNeedsToStarter', { boardDraftMinTasks: BOARD_DRAFT_MIN_TASKS, boardDraftMaxTasks: BOARD_DRAFT_MAX_TASKS });
  }
  for (let i = 0; i < draft.tasks.length; i += 1) {
    const task = draft.tasks[i];
    const title = task.title.trim();
    if (!title) return t('aiBoardDraft.taskNeedsATitle', { value: i + 1 });
    if (title.length > BOARD_DRAFT_MAX_TASK_TITLE_LENGTH) {
      return t('aiBoardDraft.theTitleOfTaskCannot', { value: i + 1, boardDraftMaxTaskTitleLength: BOARD_DRAFT_MAX_TASK_TITLE_LENGTH });
    }
    if (task.description.length > BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH) {
      return t('aiBoardDraft.theDescriptionOfTaskCannot', { value: i + 1, boardDraftMaxTaskDescriptionLength: BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH });
    }
    const checklist = checklistLines(task.checklist);
    if (checklist.length > BOARD_DRAFT_MAX_CHECKLIST_ITEMS) {
      return t('aiBoardDraft.tooManyChecklistItems', { value: i + 1, items: BOARD_DRAFT_MAX_CHECKLIST_ITEMS });
    }
    if (checklist.some((item) => item.length > BOARD_DRAFT_MAX_CHECKLIST_ITEM_LENGTH)) {
      return t('aiBoardDraft.checklistItemTooLong', { value: i + 1, length: BOARD_DRAFT_MAX_CHECKLIST_ITEM_LENGTH });
    }
    if (!Number.isInteger(task.columnIndex) || task.columnIndex < 0 || task.columnIndex >= draft.columns.length) {
      return t('aiBoardDraft.taskPointsToAColumn', { value: i + 1 });
    }
  }
  return null;
}

function mapGenerateError(reason: unknown, t: Translate, planning: boolean): { message: string; retryAfter?: number } {
  if (reason instanceof ApiError) {
    if (reason.status === 0) {
      return {
        message: t('aiBoardDraft.theRequestTimedOutOr'),
      };
    }
    if (reason.status === 401) {
      return { message: t('boardBulkErrors.yourSessionHasExpiredPlease') };
    }
    switch (problemCode(reason)) {
      case 'AI_DESCRIPTION_UNPLANNABLE':
        // The server's reason is English, so with planning only the translated sentence is shown.
        if (planning) return { message: t('aiBoardDraft.theProjectDescriptionIsNot') };
        return {
          message: problemMessage(
            reason.problem ?? { status: reason.status },
            t('aiBoardDraft.theProjectDescriptionIsNot'),
          ),
        };
      case 'VALIDATION_ERROR':
        return { message: t(planning ? 'planning.draft.invalid' : 'aiBoardDraft.theProjectDescriptionMustBe') };
      case 'AI_FEATURE_DISABLED':
        return { message: t(planning ? 'planning.error.off' : 'aiBoardDraft.couldNotCreateABoard') };
      case 'WORKSPACE_ACCESS_DENIED':
        return { message: t('aiBoardDraft.youDoNotHavePermission') };
      case 'AI_RATE_LIMITED':
      case AuthErrorCode.RateLimitExceeded: {
        const wait = retryAfterSeconds(reason) ?? 10;
        return { message: t('aiBoardDraft.youHaveUsedUpYour', { wait }), retryAfter: wait };
      }
      case 'AI_INVALID_RESPONSE':
      case 'AI_OUTPUT_INVALID':
        return { message: t('aiBoardDraft.theAiReturnedAnInvalid') };
      case 'AI_PROVIDER_UNAVAILABLE':
        return { message: t('aiBoardDraft.theAiServiceIsTemporarily') };
      default:
        return { message: t('aiBoardDraft.couldNotCreateABoard') };
    }
  }
  return { message: t('aiBoardDraft.couldNotCreateABoard') };
}

function mapSaveError(reason: unknown, t: Translate): { message: string; retryAfter?: number; regenerateKey?: boolean } {
  if (reason instanceof ApiError) {
    if (reason.status === 0) {
      return {
        message: t('aiBoardDraft.theConnectionDroppedOrTimed'),
      };
    }
    if (reason.status === 401) {
      return { message: t('boardBulkErrors.yourSessionHasExpiredPlease') };
    }
    switch (problemCode(reason)) {
      case 'IDEMPOTENCY_KEY_CONFLICT':
        return {
          message: t('aiBoardDraft.theDuplicateProtectionKeyDid'),
          regenerateKey: true,
        };
      case 'VALIDATION_ERROR':
        return {
          message: problemMessage(
            reason.problem ?? { status: reason.status },
            t('aiBoardDraft.theDraftIsNotValid'),
          ),
        };
      case AuthErrorCode.RateLimitExceeded: {
        const wait = retryAfterSeconds(reason) ?? 5;
        return { message: t('boardValidation.youAreDoingThatToo', { wait }), retryAfter: wait };
      }
      case 'WORKSPACE_ACCESS_DENIED':
        return { message: t('aiBoardDraft.youNoLongerHavePermission') };
      default:
        if (reason.status === 403) {
          return { message: t('aiBoardDraft.youNoLongerHavePermission') };
        }
        if (reason.status === 404) {
          return { message: t('aiBoardDraft.theWorkspaceNoLongerExists') };
        }
        return { message: t('aiBoardDraft.couldNotSaveTheBoard') };
    }
  }
  return { message: t('aiBoardDraft.couldNotSaveTheBoard') };
}

/**
 * AI Board Draft Generator & Review Modal (T-073).
 * Generates a read-only draft via `POST /api/v1/ai/board-drafts`, lets the user edit every board/column/task field
 * as inert plain text, manages `Idempotency-Key` lifecycle (fresh key on draft arrival and every edit; reused key on
 * retry of an unchanged draft), and aborts in-flight requests on workspace/session change.
 */
export function AiBoardDraftModal(props: AiBoardDraftModalProps) {
  const { sessionGeneration, user } = useAuth();
  return (
    <ScopedAiBoardDraftModal
      key={JSON.stringify([sessionGeneration, user?.id, props.workspaceId])}
      {...props}
    />
  );
}

function ScopedAiBoardDraftModal({ workspaceId, workspaceName, onClose, onCreated, planning = false }: AiBoardDraftModalProps) {
  const { request } = useAuth();
  const t = useStableT();
  const { locale } = useI18n();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const returnFocusRef = useRef<HTMLElement | null>(null);
  const focusRestoredRef = useRef(false);

  const [description, setDescription] = useState('');
  const [promptError, setPromptError] = useState<string | null>(null);
  const [generating, setGenerating] = useState(false);
  const [elapsedSeconds, setElapsedSeconds] = useState(0);
  const [generateError, setGenerateError] = useState<string | null>(null);
  const [teamSize, setTeamSize] = useState('');
  const [deadline, setDeadline] = useState('');
  const [planFieldError, setPlanFieldError] = useState<string | null>(null);

  const [draft, setDraft] = useState<EditableBoardDraft | null>(null);
  const [validationError, setValidationError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);

  const generateWait = useCountdown();
  const saveWait = useCountdown();

  const generateControllerRef = useRef<AbortController | null>(null);
  const saveControllerRef = useRef<AbortController | null>(null);
  const generateSeqRef = useRef(0);
  const savingRef = useRef(false);
  const idempotencyKeyRef = useRef<string | null>(null);
  const nextIdRef = useRef(1);

  const toEditableDraft = useCallback((proposal: BoardDraftProposal): EditableBoardDraft => ({
    sourceDescriptionSummary: proposal.sourceDescriptionSummary,
    boardName: proposal.boardName,
    columns: proposal.columns.map((column) => ({
      id: nextIdRef.current++,
      name: column.name,
      statusCategory: column.statusCategory,
    })),
    tasks: proposal.tasks.map((task) => ({
      id: nextIdRef.current++,
      columnIndex: task.columnIndex,
      title: task.title,
      description: task.description ?? '',
      priority: task.priority ?? null,
      checklist: (task.checklist ?? []).join('\n'),
    })),
  }), []);

  const restoreOpenerFocus = useCallback(() => {
    if (focusRestoredRef.current) return;
    const opener = returnFocusRef.current;
    focusRestoredRef.current = true;
    returnFocusRef.current = null;
    if (opener?.isConnected) {
      opener.focus();
    }
  }, []);

  useEffect(() => {
    const active = document.activeElement;
    if (active instanceof HTMLElement && active !== document.body) {
      returnFocusRef.current = active;
    }
    const dialog = dialogRef.current;
    if (dialog && !dialog.open) {
      if (typeof dialog.showModal === 'function') dialog.showModal();
      else dialog.setAttribute('open', '');
    }
    return () => {
      restoreOpenerFocus();
    };
  }, [restoreOpenerFocus]);

  useEffect(() => {
    return () => {
      generateControllerRef.current?.abort();
      generateControllerRef.current = null;
      saveControllerRef.current?.abort();
      saveControllerRef.current = null;
      savingRef.current = false;
    };
  }, []);

  useEffect(() => {
    if (!generating) return;
    setElapsedSeconds(0);
    const timer = window.setInterval(() => {
      setElapsedSeconds((seconds) => seconds + 1);
    }, 1000);
    return () => window.clearInterval(timer);
  }, [generating]);

  const updateDraft = useCallback((updater: (current: EditableBoardDraft) => EditableBoardDraft) => {
    setDraft((current) => (current ? updater(current) : current));
    idempotencyKeyRef.current = newId();
    setValidationError(null);
    setSaveError(null);
  }, []);

  const requestClose = useCallback(() => {
    if (saving || savingRef.current) return;
    generateControllerRef.current?.abort();
    generateControllerRef.current = null;
    dialogRef.current?.close?.();
    restoreOpenerFocus();
    onClose();
  }, [onClose, restoreOpenerFocus, saving]);

  const cancelGenerate = useCallback(() => {
    generateControllerRef.current?.abort();
    generateControllerRef.current = null;
    generateSeqRef.current += 1;
    setGenerating(false);
    setGenerateError(null);
  }, []);

  const handleCancel = useCallback(
    (event: SyntheticEvent<HTMLDialogElement>) => {
      event.preventDefault();
      requestClose();
    },
    [requestClose],
  );

  const runGenerate = useCallback(async () => {
    if (generating || saving || generateWait.active) return;
    const trimmed = description.trim();
    if (!trimmed) {
      setPromptError(t('aiBoardDraft.enterAProjectDescriptionBefore'));
      return;
    }
    if (description.length > BOARD_DRAFT_MAX_DESCRIPTION_LENGTH) {
      setPromptError(t('aiBoardDraft.projectDescriptionsCannotBeLonger', { count: BOARD_DRAFT_MAX_DESCRIPTION_LENGTH.toLocaleString(t('board.numberLocale')) }));
      return;
    }

    const people = Number(teamSize);
    if (planning && teamSize && !(Number.isInteger(people) && people >= 1 && people <= 100)) {
      setPlanFieldError(t('planning.draft.badTeamSize'));
      return;
    }
    if (planning && deadline && deadline < formatIsoDate(new Date())) {
      setPlanFieldError(t('planning.draft.pastDeadline'));
      return;
    }

    generateControllerRef.current?.abort();
    const controller = new AbortController();
    generateControllerRef.current = controller;
    const seq = ++generateSeqRef.current;

    setPromptError(null);
    setGenerateError(null);
    setGenerating(true);

    try {
      const proposal = await proposeBoardDraft(request, workspaceId, trimmed, {
        signal: controller.signal,
        planning: planning ? { teamSize: teamSize ? people : undefined, deadline: deadline || undefined, language: locale, timeZone: browserTimeZone() } : undefined,
      });
      if (controller.signal.aborted || seq !== generateSeqRef.current) return;
      setDraft(toEditableDraft(proposal));
      idempotencyKeyRef.current = newId();
      setValidationError(null);
      setSaveError(null);
    } catch (reason) {
      if (controller.signal.aborted || seq !== generateSeqRef.current || isAbort(reason)) return;
      const mapped = mapGenerateError(reason, t, planning);
      setGenerateError(mapped.message);
      if (mapped.retryAfter) generateWait.start(mapped.retryAfter);
    } finally {
      if (generateControllerRef.current === controller) generateControllerRef.current = null;
      if (!controller.signal.aborted && seq === generateSeqRef.current) setGenerating(false);
    }
  }, [deadline, description, generateWait, generating, locale, planning, request, saving, teamSize, toEditableDraft, workspaceId, t]);

  const discardDraft = useCallback(() => {
    if (saving || savingRef.current) return;
    generateControllerRef.current?.abort();
    generateControllerRef.current = null;
    generateSeqRef.current += 1;
    setGenerating(false);
    setGenerateError(null);
    setValidationError(null);
    setSaveError(null);
    setDraft(null);
    idempotencyKeyRef.current = null;
  }, [saving]);

  const handleSave = useCallback(async () => {
    if (!draft || saving || savingRef.current || generating || saveWait.active) return;
    const clientError = validateEditableDraft(draft, t);
    if (clientError) {
      setValidationError(clientError);
      return;
    }

    if (!idempotencyKeyRef.current) {
      idempotencyKeyRef.current = newId();
    }
    const idempotencyKey = idempotencyKeyRef.current;

    saveControllerRef.current?.abort();
    const controller = new AbortController();
    saveControllerRef.current = controller;
    savingRef.current = true;
    setSaving(true);
    setValidationError(null);
    setSaveError(null);

    try {
      const created = await createBoardFromDraft(
        request,
        workspaceId,
        {
          name: draft.boardName.trim(),
          columns: draft.columns.map((col) => ({
            name: col.name.trim(),
            statusCategory: col.statusCategory,
          })),
          tasks: draft.tasks.map((task) => ({
            columnIndex: task.columnIndex,
            title: task.title.trim(),
            description: task.description.trim() || null,
            priority: task.priority,
            checklist: checklistLines(task.checklist),
          })),
        },
        { idempotencyKey, signal: controller.signal },
      );
      if (controller.signal.aborted) return;
      setDraft(null);
      idempotencyKeyRef.current = null;
      dialogRef.current?.close?.();
      onCreated(created);
    } catch (reason) {
      if (controller.signal.aborted || isAbort(reason)) return;
      const mapped = mapSaveError(reason, t);
      if (mapped.regenerateKey) {
        idempotencyKeyRef.current = newId();
      }
      if (mapped.retryAfter) saveWait.start(mapped.retryAfter);
      setSaveError(mapped.message);
    } finally {
      if (saveControllerRef.current === controller) {
        saveControllerRef.current = null;
        savingRef.current = false;
      }
      if (!controller.signal.aborted) setSaving(false);
    }
  }, [draft, generating, onCreated, request, saveWait, saving, workspaceId, t]);

  const handleFormSubmit = useCallback(
    (event: FormEvent<HTMLFormElement>) => {
      event.preventDefault();
      if (draft) {
        void handleSave();
      } else {
        void runGenerate();
      }
    },
    [draft, handleSave, runGenerate],
  );

  const addColumn = useCallback(() => {
    updateDraft((current) => {
      if (current.columns.length >= BOARD_DRAFT_MAX_COLUMNS) return current;
      const existingLower = new Set(current.columns.map((c) => c.name.trim().toLowerCase()));
      let suffix = current.columns.length + 1;
      let candidate = t('aiBoardDraft.column', { suffix });
      while (existingLower.has(candidate.toLowerCase())) {
        suffix += 1;
        candidate = t('aiBoardDraft.column', { suffix });
      }
      return {
        ...current,
        columns: [
          ...current.columns,
          { id: nextIdRef.current++, name: candidate, statusCategory: 'TODO' },
        ],
      };
    });
  }, [updateDraft, t]);

  const moveColumn = useCallback(
    (columnIndex: number, delta: -1 | 1) => {
      updateDraft((current) => {
        const targetIndex = columnIndex + delta;
        if (targetIndex < 0 || targetIndex >= current.columns.length) return current;
        const nextColumns = [...current.columns];
        const [moved] = nextColumns.splice(columnIndex, 1);
        nextColumns.splice(targetIndex, 0, moved);
        const nextTasks = current.tasks.map((task) => {
          if (task.columnIndex === columnIndex) {
            return { ...task, columnIndex: targetIndex };
          }
          if (task.columnIndex === targetIndex) {
            return { ...task, columnIndex: columnIndex };
          }
          return task;
        });
        return { ...current, columns: nextColumns, tasks: nextTasks };
      });
    },
    [updateDraft],
  );

  const removeColumn = useCallback(
    (columnIndex: number) => {
      updateDraft((current) => {
        if (current.columns.length <= BOARD_DRAFT_MIN_COLUMNS) return current;
        const nextColumns = current.columns.filter((_, idx) => idx !== columnIndex);
        const nextTasks = current.tasks.map((task) => {
          if (task.columnIndex === columnIndex) {
            return { ...task, columnIndex: Math.min(columnIndex, nextColumns.length - 1) };
          }
          if (task.columnIndex > columnIndex) {
            return { ...task, columnIndex: task.columnIndex - 1 };
          }
          return task;
        });
        return { ...current, columns: nextColumns, tasks: nextTasks };
      });
    },
    [updateDraft],
  );

  const addTask = useCallback(() => {
    updateDraft((current) => {
      if (current.tasks.length >= BOARD_DRAFT_MAX_TASKS) return current;
      return {
        ...current,
        tasks: [
          ...current.tasks,
          { id: nextIdRef.current++, columnIndex: 0, title: '', description: '', priority: null, checklist: '' },
        ],
      };
    });
  }, [updateDraft]);

  const moveTask = useCallback(
    (taskIndex: number, delta: -1 | 1) => {
      updateDraft((current) => {
        const targetIndex = taskIndex + delta;
        if (targetIndex < 0 || targetIndex >= current.tasks.length) return current;
        const nextTasks = [...current.tasks];
        const [moved] = nextTasks.splice(taskIndex, 1);
        nextTasks.splice(targetIndex, 0, moved);
        return { ...current, tasks: nextTasks };
      });
    },
    [updateDraft],
  );

  const removeTask = useCallback(
    (taskId: number) => {
      updateDraft((current) => {
        if (current.tasks.length <= BOARD_DRAFT_MIN_TASKS) return current;
        return {
          ...current,
          tasks: current.tasks.filter((task) => task.id !== taskId),
        };
      });
    },
    [updateDraft],
  );

  // Numbers side by side only: the tasks have no points, so nothing can be concluded from them.
  const days = deadline ? diffCalendarDays(new Date(), new Date(`${deadline}T00:00`)) + 1 : 0;
  const comparison = planning && draft && (teamSize || days > 0)
    ? [
      t('planning.draft.tasks', { count: draft.tasks.length }),
      ...(teamSize ? [t('planning.draft.people', { count: teamSize })] : []),
      ...(days > 0 ? [t('planning.draft.days', { count: days })] : []),
    ].join(', ')
    : null;

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="ai-board-draft-title"
      data-testid="ai-board-draft-modal"
      onCancel={handleCancel}
      onClick={(event) => {
        if (event.target === event.currentTarget) requestClose();
      }}
      className="devflow-dialog m-auto max-h-[min(94dvh,900px)] w-[calc(100vw-16px)] max-w-none overflow-hidden rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] p-0 text-[var(--df-ink)] shadow-2xl sm:w-[min(860px,calc(100vw-32px))] sm:rounded-3xl"
    >
      <div className="flex max-h-[min(94dvh,900px)] flex-col">
        <header className="flex shrink-0 items-start gap-3 border-b border-[var(--df-border)] bg-[var(--df-surface)] px-4 py-3.5 sm:px-6 sm:py-4">
          <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-[var(--df-tint)] text-[var(--df-brand)] ring-1 ring-inset ring-[var(--df-border)]">
            <SparklesIcon className="size-5" />
          </span>
          <div className="min-w-0 flex-1">
            <h2 id="ai-board-draft-title" className="text-base font-bold tracking-tight text-slate-950 sm:text-lg">
              {t('ai.boardDraft.title')}
            </h2>
            <p className="mt-0.5 text-sm text-slate-600">
              {t('ai.boardDraft.subtitle', { workspaceName })}
            </p>
          </div>
          <button
            type="button"
            onClick={requestClose}
            disabled={saving}
            aria-label={t('ai.boardDraft.closeAria')}
            className="grid size-10 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
          >
            <XIcon className="size-5" />
          </button>
        </header>

        <form onSubmit={handleFormSubmit} noValidate className="flex min-h-0 flex-1 flex-col">
          <div className="devflow-scroll min-h-0 flex-1 space-y-5 overflow-y-auto px-4 py-4 sm:px-6 sm:py-5">
            {/* Prompt input section */}
            <section className="space-y-2">
              <label htmlFor="ai-board-draft-prompt" className="block text-xs font-semibold text-[var(--df-ink-secondary)]">
                {t('ai.boardDraft.promptLabel')} <span className="text-rose-600" aria-hidden="true">*</span>
              </label>
              <textarea
                id="ai-board-draft-prompt"
                rows={4}
                maxLength={BOARD_DRAFT_MAX_DESCRIPTION_LENGTH}
                disabled={generating || saving}
                value={description}
                onChange={(event) => {
                  setDescription(event.target.value);
                  setPromptError(null);
                }}
                aria-invalid={promptError ? true : undefined}
                placeholder={t('ai.boardDraft.promptPlaceholder')}
                className={clsx(
                  'w-full resize-y rounded-xl border bg-slate-50/60 p-3 text-sm leading-6 text-slate-900 outline-none transition placeholder:text-slate-400 focus:bg-white focus:ring-4 disabled:cursor-not-allowed disabled:bg-slate-100/80 disabled:text-slate-600',
                  promptError
                    ? 'border-rose-300 focus:border-rose-500 focus:ring-rose-500/15'
                    : 'border-slate-300/90 focus:border-indigo-500 focus:ring-indigo-500/15',
                )}
              />
              <div className="flex flex-wrap items-center justify-between gap-2">
                {promptError ? (
                  <p className="text-xs font-medium text-rose-700" role="alert">
                    {promptError}
                  </p>
                ) : (
                  <span className="text-xs text-slate-500">{t('ai.boardDraft.promptHint')}</span>
                )}
                <span className="tabular-nums text-[11px] text-slate-500" data-testid="ai-board-draft-char-count">
                  {description.length}/{BOARD_DRAFT_MAX_DESCRIPTION_LENGTH}
                </span>
              </div>

              {planning && (
                <div className="grid gap-2 sm:grid-cols-2">
                  <label className="block text-xs font-semibold text-[var(--df-ink-secondary)]">
                    {t('planning.draft.teamSize')}
                    <input
                      type="number"
                      min={1}
                      max={100}
                      value={teamSize}
                      disabled={generating || saving}
                      onChange={(event) => { setTeamSize(event.target.value); setPlanFieldError(null); }}
                      className={clsx(FIELD_CLASS, 'mt-1 font-normal')}
                    />
                  </label>
                  <label className="block text-xs font-semibold text-[var(--df-ink-secondary)]">
                    {t('planning.draft.deadline')}
                    <input
                      type="date"
                      min={formatIsoDate(new Date())}
                      value={deadline}
                      disabled={generating || saving}
                      onChange={(event) => { setDeadline(event.target.value); setPlanFieldError(null); }}
                      className={clsx(FIELD_CLASS, 'mt-1 font-normal')}
                    />
                  </label>
                  {planFieldError && <p role="alert" className="text-xs font-medium text-[var(--destructive)] sm:col-span-2">{planFieldError}</p>}
                </div>
              )}

              <div className="flex flex-wrap items-center gap-2 pt-1">
                <button
                  type="button"
                  disabled={generating || saving || generateWait.active}
                  onClick={() => void runGenerate()}
                  data-testid="ai-board-draft-generate-btn"
                  className="inline-flex min-h-10 items-center gap-2 rounded-xl border border-indigo-200 bg-indigo-50 px-3.5 py-2 text-sm font-semibold text-indigo-800 transition hover:border-indigo-300 hover:bg-indigo-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-55"
                >
                  {generating ? (
                    <LoadingSpinner className="size-4 text-indigo-700" />
                  ) : draft ? (
                    <RefreshIcon className="size-4" />
                  ) : (
                    <SparklesIcon className="size-4" />
                  )}
                  <span>
                    {generating
                      ? t('ai.boardDraft.generating')
                      : generateWait.active
                        ? t('aiBoardDraft.tryAgainInSeconds', { remaining: generateWait.remaining })
                        : draft
                          ? t('ai.boardDraft.regenerate')
                          : t('ai.boardDraft.generate')}
                  </span>
                </button>

                {draft && (
                  <button
                    type="button"
                    disabled={saving}
                    onClick={discardDraft}
                    data-testid="ai-board-draft-discard-btn"
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-xl border border-slate-300 bg-white px-3.5 py-2 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-55"
                  >
                    <XIcon className="size-4" />
                    <span>{t('ai.boardDraft.discard')}</span>
                  </button>
                )}
              </div>
              {generating && (
                <div
                  role="status"
                  data-testid="ai-board-draft-waiting"
                  className="rounded-xl border border-indigo-200/80 bg-indigo-50/60 p-3.5 text-sm text-indigo-950"
                >
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    {/* Hidden from screen readers, which would read the live region again every second. */}
                    <p className="font-semibold" aria-hidden="true">
                      {t('ai.boardDraft.waitingElapsed', { seconds: elapsedSeconds })}
                    </p>
                    <button
                      type="button"
                      onClick={cancelGenerate}
                      data-testid="ai-board-draft-cancel-generate-btn"
                      className="min-h-9 rounded-lg border border-indigo-200 bg-white px-3 py-1.5 text-xs font-semibold text-indigo-800 transition hover:border-indigo-300 hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                    >
                      {t('common.cancel')}
                    </button>
                  </div>
                  <p className="mt-1.5 text-xs text-indigo-900/80">{t('planning.draft.waiting')}</p>
                  <p className="mt-2 text-xs font-semibold text-indigo-900">
                    {t('ai.boardDraft.waitingWillGet')}
                  </p>
                  <ul className="mt-1 list-disc space-y-1 pl-5 text-xs text-indigo-900/90">
                    <li>{t('ai.boardDraft.waitingStepColumns')}</li>
                    <li>{t('ai.boardDraft.waitingStepTasks')}</li>
                    <li>{t('ai.boardDraft.waitingStepReview')}</li>
                  </ul>
                </div>
              )}
            </section>

            {generateError && (
              <div
                className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3.5 text-sm text-rose-900"
                role="alert"
                data-testid="ai-board-draft-generate-error"
              >
                <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                <div className="min-w-0 flex-1">
                  <p>{generateError}</p>
                  <button
                    type="button"
                    disabled={generating || saving || generateWait.active}
                    onClick={() => void runGenerate()}
                    className="mt-1.5 text-xs font-semibold text-rose-700 underline hover:text-rose-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-50"
                  >
                    {t('common.retry')}
                  </button>
                </div>
              </div>
            )}

            {/* Editable review state */}
            {draft && (
              <div className="space-y-5 border-t border-slate-200 pt-5" data-testid="ai-board-draft-review">
                <div className="rounded-xl border border-indigo-200/80 bg-indigo-50/60 p-3 text-xs text-indigo-950">
                  <p className="font-semibold">{t('ai.boardDraft.reviewNotice')}</p>
                  <p className="mt-1 text-indigo-900/90">
                    <span className="font-semibold">{t('ai.boardDraft.sourceSummaryLabel')}:</span>{' '}
                    <span data-testid="ai-board-draft-source-summary">{draft.sourceDescriptionSummary}</span>
                  </p>
                </div>

                {comparison && (
                  <div className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-3 text-sm" data-testid="ai-board-draft-comparison">
                    <p className="font-semibold">{comparison}</p>
                    <p className="mt-1 text-[var(--df-ink-muted)]">{t('planning.draft.comparison')}</p>
                  </div>
                )}

                {validationError && (
                  <div
                    className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3 text-xs font-medium text-rose-900"
                    role="alert"
                    data-testid="ai-board-draft-validation-error"
                  >
                    <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                    <span>{validationError}</span>
                  </div>
                )}

                {saveError && (
                  <div
                    className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3.5 text-sm text-rose-900"
                    role="alert"
                    data-testid="ai-board-draft-save-error"
                  >
                    <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                    <div className="min-w-0 flex-1">
                      <p>{saveError}</p>
                      <button
                        type="button"
                        disabled={saving || generating || saveWait.active}
                        onClick={() => void handleSave()}
                        data-testid="ai-board-draft-retry-save-btn"
                        className="mt-1.5 text-xs font-semibold text-rose-700 underline hover:text-rose-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-50"
                      >
                        {t('ai.boardDraft.retrySave')}
                      </button>
                    </div>
                  </div>
                )}

                {/* Board name */}
                <label className="block">
                  <span className="mb-1.5 block text-xs font-semibold text-[var(--df-ink-secondary)]">
                    {t('ai.boardDraft.boardNameLabel')} <span className="text-rose-600" aria-hidden="true">*</span>
                  </span>
                  <input
                    id="ai-board-draft-name"
                    type="text"
                    maxLength={BOARD_DRAFT_MAX_BOARD_NAME_LENGTH}
                    disabled={saving || generating}
                    value={draft.boardName}
                    onChange={(event) =>
                      updateDraft((current) => ({ ...current, boardName: event.target.value }))
                    }
                    className="min-h-11 w-full rounded-xl border border-slate-300/90 bg-white px-3.5 py-2 text-sm font-semibold text-slate-950 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                  />
                </label>

                {/* Columns editor (2..6) */}
                <section className="space-y-2.5" data-testid="ai-board-draft-columns">
                  <div className="flex items-center justify-between gap-2">
                    <h3 className="text-xs font-semibold text-[var(--df-ink-secondary)]">
                      {t('ai.boardDraft.columnsLabel', { count: draft.columns.length })}
                    </h3>
                    <button
                      type="button"
                      disabled={saving || generating || draft.columns.length >= BOARD_DRAFT_MAX_COLUMNS}
                      onClick={addColumn}
                      data-testid="ai-board-draft-add-column"
                      className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-indigo-700 transition hover:border-indigo-300 hover:bg-indigo-50/50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-45"
                    >
                      <PlusIcon className="size-3.5" />
                      <span>{t('ai.boardDraft.addColumn')}</span>
                    </button>
                  </div>

                  <ul className="space-y-2">
                    {draft.columns.map((column, index) => (
                      <li
                        key={column.id}
                        className="flex flex-wrap items-center gap-2 rounded-xl border border-slate-200 bg-slate-50/70 p-2.5 sm:flex-nowrap"
                      >
                        <input
                          type="text"
                          value={column.name}
                          maxLength={BOARD_DRAFT_MAX_COLUMN_NAME_LENGTH}
                          disabled={saving || generating}
                          aria-label={`${t('ai.boardDraft.columnNamePlaceholder')} ${index + 1}`}
                          placeholder={t('ai.boardDraft.columnNamePlaceholder')}
                          onChange={(event) => {
                            const nextName = event.target.value;
                            updateDraft((current) => ({
                              ...current,
                              columns: current.columns.map((item) =>
                                item.id === column.id ? { ...item, name: nextName } : item,
                              ),
                            }));
                          }}
                          className="min-h-9 min-w-0 flex-1 rounded-lg border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-100"
                        />
                        <select
                          value={column.statusCategory}
                          disabled={saving || generating}
                          aria-label={t('ai.boardDraft.columnCategoryLabel', { index: index + 1 })}
                          onChange={(event) => {
                            const nextCategory = event.target.value as BoardDraftColumnCategory;
                            updateDraft((current) => ({
                              ...current,
                              columns: current.columns.map((item) =>
                                item.id === column.id ? { ...item, statusCategory: nextCategory } : item,
                              ),
                            }));
                          }}
                          className="min-h-9 rounded-lg border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-100"
                        >
                          {BOARD_DRAFT_COLUMN_CATEGORIES.map((category) => (
                            <option key={category} value={category}>
                              {t(`ai.boardDraft.category.${category}`)}
                            </option>
                          ))}
                        </select>
                        <button
                          type="button"
                          disabled={saving || generating || index === 0}
                          onClick={() => moveColumn(index, -1)}
                          aria-label={t('board.moveColumnUp', { index: index + 1 })}
                          data-testid={`ai-board-draft-move-column-up-${index}`}
                          className="grid size-8 shrink-0 place-items-center rounded-lg border border-slate-200 bg-white text-xs font-semibold text-slate-600 transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-35"
                        >
                          ↑
                        </button>
                        <button
                          type="button"
                          disabled={saving || generating || index === draft.columns.length - 1}
                          onClick={() => moveColumn(index, 1)}
                          aria-label={t('board.moveColumnDown', { index: index + 1 })}
                          data-testid={`ai-board-draft-move-column-down-${index}`}
                          className="grid size-8 shrink-0 place-items-center rounded-lg border border-slate-200 bg-white text-xs font-semibold text-slate-600 transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-35"
                        >
                          ↓
                        </button>
                        <button
                          type="button"
                          disabled={saving || generating || draft.columns.length <= BOARD_DRAFT_MIN_COLUMNS}
                          onClick={() => removeColumn(index)}
                          aria-label={`${t('ai.boardDraft.removeColumn')} ${index + 1}`}
                          className="grid size-9 shrink-0 place-items-center rounded-lg text-slate-500 transition hover:bg-rose-50 hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-35"
                        >
                          <TrashIcon className="size-4" />
                        </button>
                      </li>
                    ))}
                  </ul>
                </section>

                {/* Starter tasks editor (1..12) */}
                <section className="space-y-2.5" data-testid="ai-board-draft-tasks">
                  <div className="flex items-center justify-between gap-2">
                    <h3 className="text-xs font-semibold text-[var(--df-ink-secondary)]">
                      {t('ai.boardDraft.tasksLabel', { count: draft.tasks.length })}
                    </h3>
                    <button
                      type="button"
                      disabled={saving || generating || draft.tasks.length >= BOARD_DRAFT_MAX_TASKS}
                      onClick={addTask}
                      data-testid="ai-board-draft-add-task"
                      className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-indigo-700 transition hover:border-indigo-300 hover:bg-indigo-50/50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-45"
                    >
                      <PlusIcon className="size-3.5" />
                      <span>{t('ai.boardDraft.addTask')}</span>
                    </button>
                  </div>

                  <ul className="space-y-2.5">
                    {draft.tasks.map((task, index) => (
                      <li
                        key={task.id}
                        className="space-y-2 rounded-xl border border-slate-200 bg-slate-50/70 p-3"
                      >
                        <div className="flex flex-wrap items-center gap-2 sm:flex-nowrap">
                          <input
                            type="text"
                            value={task.title}
                            maxLength={BOARD_DRAFT_MAX_TASK_TITLE_LENGTH}
                            disabled={saving || generating}
                            aria-label={`${t('ai.boardDraft.taskTitlePlaceholder')} ${index + 1}`}
                            placeholder={t('ai.boardDraft.taskTitlePlaceholder')}
                            onChange={(event) => {
                              const nextTitle = event.target.value;
                              updateDraft((current) => ({
                                ...current,
                                tasks: current.tasks.map((item) =>
                                  item.id === task.id ? { ...item, title: nextTitle } : item,
                                ),
                              }));
                            }}
                            className="min-h-9 min-w-0 flex-1 rounded-lg border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-100"
                          />
                          <select
                            value={String(task.columnIndex)}
                            disabled={saving || generating}
                            aria-label={t('ai.boardDraft.taskColumnLabel', { index: index + 1 })}
                            onChange={(event) => {
                              const nextIndex = Number(event.target.value);
                              updateDraft((current) => ({
                                ...current,
                                tasks: current.tasks.map((item) =>
                                  item.id === task.id ? { ...item, columnIndex: nextIndex } : item,
                                ),
                              }));
                            }}
                            className="min-h-9 rounded-lg border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-100"
                          >
                            {draft.columns.map((column, colIdx) => (
                              <option key={column.id} value={String(colIdx)}>
                                {column.name.trim() || `#${colIdx + 1}`}
                              </option>
                            ))}
                          </select>
                          <button
                            type="button"
                            disabled={saving || generating || index === 0}
                            onClick={() => moveTask(index, -1)}
                            aria-label={t('board.moveTaskUp', { index: index + 1 })}
                            data-testid={`ai-board-draft-move-task-up-${index}`}
                            className="grid size-8 shrink-0 place-items-center rounded-lg border border-slate-200 bg-white text-xs font-semibold text-slate-600 transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-35"
                          >
                            ↑
                          </button>
                          <button
                            type="button"
                            disabled={saving || generating || index === draft.tasks.length - 1}
                            onClick={() => moveTask(index, 1)}
                            aria-label={t('board.moveTaskDown', { index: index + 1 })}
                            data-testid={`ai-board-draft-move-task-down-${index}`}
                            className="grid size-8 shrink-0 place-items-center rounded-lg border border-slate-200 bg-white text-xs font-semibold text-slate-600 transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-35"
                          >
                            ↓
                          </button>
                          <button
                            type="button"
                            disabled={saving || generating || draft.tasks.length <= BOARD_DRAFT_MIN_TASKS}
                            onClick={() => removeTask(task.id)}
                            aria-label={`${t('ai.boardDraft.removeTask')} ${index + 1}`}
                            className="grid size-9 shrink-0 place-items-center rounded-lg text-slate-500 transition hover:bg-rose-50 hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-35"
                          >
                            <TrashIcon className="size-4" />
                          </button>
                        </div>

                        <textarea
                          rows={2}
                          value={task.description}
                          maxLength={BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH}
                          disabled={saving || generating}
                          aria-label={`${t('ai.boardDraft.taskDescPlaceholder')} ${index + 1}`}
                          placeholder={t('ai.boardDraft.taskDescPlaceholder')}
                          onChange={(event) => {
                            const nextDesc = event.target.value;
                            updateDraft((current) => ({
                              ...current,
                              tasks: current.tasks.map((item) =>
                                item.id === task.id ? { ...item, description: nextDesc } : item,
                              ),
                            }));
                          }}
                          className="w-full resize-y rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs leading-5 text-slate-700 placeholder:text-slate-400 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-100"
                        />

                        <div className="grid gap-2 sm:grid-cols-[minmax(0,9.5rem)_minmax(0,1fr)]">
                          <label className="block text-[11px] font-semibold text-slate-600">
                            <span className="mb-1 block">
                              {t('ai.boardDraft.taskPriorityLabel', { index: index + 1 })}
                            </span>
                            <select
                              value={task.priority ?? ''}
                              disabled={saving || generating}
                              aria-label={t('ai.boardDraft.taskPriorityLabel', { index: index + 1 })}
                              data-testid={`ai-board-draft-priority-${index}`}
                              onChange={(event) => {
                                const nextPriority = event.target.value
                                  ? (event.target.value as TaskPriority)
                                  : null;
                                updateDraft((current) => ({
                                  ...current,
                                  tasks: current.tasks.map((item) =>
                                    item.id === task.id ? { ...item, priority: nextPriority } : item,
                                  ),
                                }));
                              }}
                              className="min-h-9 w-full rounded-lg border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-100"
                            >
                              <option value="">{t('ai.boardDraft.noPriority')}</option>
                              {BOARD_DRAFT_PRIORITIES.map((priority) => (
                                <option key={priority} value={priority}>
                                  {t(PRIORITY_KEY[priority])}
                                </option>
                              ))}
                            </select>
                          </label>
                          <label className="block text-[11px] font-semibold text-slate-600">
                            <span className="mb-1 block">
                              {t('ai.boardDraft.taskChecklistLabel', { index: index + 1 })}
                            </span>
                            <textarea
                              rows={2}
                              value={task.checklist}
                              disabled={saving || generating}
                              aria-label={t('ai.boardDraft.taskChecklistLabel', { index: index + 1 })}
                              placeholder={t('ai.boardDraft.taskChecklistPlaceholder')}
                              data-testid={`ai-board-draft-checklist-${index}`}
                              onChange={(event) => {
                                const nextChecklist = event.target.value;
                                updateDraft((current) => ({
                                  ...current,
                                  tasks: current.tasks.map((item) =>
                                    item.id === task.id ? { ...item, checklist: nextChecklist } : item,
                                  ),
                                }));
                              }}
                              className="w-full resize-y rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs leading-5 text-slate-700 placeholder:text-slate-400 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-100"
                            />
                          </label>
                        </div>
                      </li>
                    ))}
                  </ul>
                </section>
              </div>
            )}
          </div>

          <footer className="flex shrink-0 flex-col-reverse gap-2.5 border-t border-slate-200/85 bg-slate-50/70 px-4 py-3.5 sm:flex-row sm:justify-end sm:px-6">
            <button
              type="button"
              onClick={requestClose}
              disabled={saving}
              className="inline-flex min-h-11 items-center justify-center rounded-xl border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 shadow-2xs transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {t('common.close')}
            </button>
            {draft && (
              <button
                type="submit"
                disabled={saving || generating || saveWait.active}
                aria-busy={saving || undefined}
                data-testid="ai-board-draft-save-btn"
                className="inline-flex min-h-11 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-4 py-2.5 text-sm font-semibold text-white shadow-sm shadow-indigo-600/20 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 disabled:cursor-not-allowed disabled:opacity-60"
              >
                {saving && <LoadingSpinner className="size-4 text-white" />}
                <span>
                  {saving
                    ? t('ai.boardDraft.saving')
                    : saveWait.active
                      ? t('aiBoardDraft.tryAgainInSeconds', { remaining: saveWait.remaining })
                      : t('ai.boardDraft.save')}
                </span>
              </button>
            )}
          </footer>
        </form>
      </div>
    </dialog>
  );
}
