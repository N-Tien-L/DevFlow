import { useCallback, useEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import { summarizeTask } from '../../api/aiApi';
import { problemCode, problemMessage, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useI18n } from '../../i18n/I18nProvider';
import {
  TASK_SUMMARY_MAX_ITEM_LENGTH,
  TASK_SUMMARY_MAX_ITEMS_PER_SECTION,
  TASK_SUMMARY_MAX_OVERVIEW_LENGTH,
  type TaskSummaryGitContext,
  type TaskSummaryProposal,
} from '../../types/ai';
import { ApiError } from '../../types/board';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  GitBranchIcon,
  PlusIcon,
  RefreshIcon,
  SparklesIcon,
  XIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';

export interface TaskSummarySectionProps {
  workspaceId: string;
  taskId: string;
}

interface EditableListItem {
  id: number;
  text: string;
}

interface EditableSummary {
  overview: string;
  decisions: EditableListItem[];
  openQuestions: EditableListItem[];
  nextActions: EditableListItem[];
}

type ListSectionKey = 'decisions' | 'openQuestions' | 'nextActions';

function isAbort(reason: unknown): boolean {
  return (
    (reason instanceof DOMException && reason.name === 'AbortError') ||
    (reason instanceof Error && reason.name === 'AbortError')
  );
}

function mapSummaryError(reason: unknown): { message: string; retryable: boolean } {
  if (reason instanceof ApiError) {
    if (reason.status === 0) {
      return {
        message: 'Yêu cầu quá thời gian chờ hoặc mất kết nối. Chưa có dữ liệu nào bị ghi, bạn có thể thử lại.',
        retryable: true,
      };
    }
    if (reason.status === 401) {
      return {
        message: 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại rồi thử lại.',
        retryable: false,
      };
    }
    switch (problemCode(reason)) {
      case 'AI_SUMMARY_NO_INPUT':
        return {
          message: 'Công việc chưa có bình luận và chưa có ngữ cảnh Git/CI để tóm tắt.',
          retryable: false,
        };
      case 'TASK_ARCHIVED':
        return {
          message: 'Công việc hoặc board đã lưu trữ nên không thể tóm tắt.',
          retryable: false,
        };
      case 'WORKSPACE_ACCESS_DENIED':
        return {
          message: 'Bạn không còn quyền truy cập công việc hoặc workspace này.',
          retryable: false,
        };
      case 'AI_RATE_LIMITED':
      case 'RATE_LIMIT_EXCEEDED': {
        const wait = retryAfterSeconds(reason) ?? 10;
        return {
          message: `Bạn đã dùng hết hạn mức AI. Thử lại sau ${wait} giây.`,
          retryable: true,
        };
      }
      case 'AI_INVALID_RESPONSE':
      case 'AI_OUTPUT_INVALID':
        return {
          message: 'AI trả về bản tóm tắt không hợp lệ. Vui lòng thử lại.',
          retryable: true,
        };
      case 'AI_PROVIDER_UNAVAILABLE':
        return {
          message: 'Dịch vụ AI tạm thời không khả dụng. Vui lòng thử lại sau ít phút.',
          retryable: true,
        };
      default:
        return {
          message: problemMessage(reason.problem ?? { status: reason.status }, 'Không tạo được bản tóm tắt công việc.'),
          retryable: reason.status >= 500 || reason.status === 429,
        };
    }
  }
  return { message: 'Không tạo được bản tóm tắt công việc.', retryable: true };
}

/**
 * Editable, read-only AI summary panel for a task's comment thread and optional Git/CI context (T-073).
 * Never writes to the board automatically; switching task, workspace, or session aborts in-flight requests
 * and discards stale state cleanly.
 */
export function TaskSummarySection({ workspaceId, taskId }: TaskSummarySectionProps) {
  const { sessionGeneration, user } = useAuth();
  return (
    <ScopedTaskSummary
      key={JSON.stringify([sessionGeneration, user?.id, workspaceId, taskId])}
      workspaceId={workspaceId}
      taskId={taskId}
    />
  );
}

function ScopedTaskSummary({ workspaceId, taskId }: TaskSummarySectionProps) {
  const { request } = useAuth();
  const { t } = useI18n();
  const [proposal, setProposal] = useState<TaskSummaryProposal | null>(null);
  const [editable, setEditable] = useState<EditableSummary | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<{ message: string; retryable: boolean } | null>(null);

  const controllerRef = useRef<AbortController | null>(null);
  const sequenceRef = useRef(0);
  const nextItemIdRef = useRef(1);

  const toEditable = useCallback((data: TaskSummaryProposal): EditableSummary => {
    const mapItems = (items: string[]): EditableListItem[] =>
      items.map((text) => ({ id: nextItemIdRef.current++, text }));
    return {
      overview: data.overview,
      decisions: mapItems(data.decisions),
      openQuestions: mapItems(data.openQuestions),
      nextActions: mapItems(data.nextActions),
    };
  }, []);

  useEffect(() => {
    return () => {
      controllerRef.current?.abort();
      controllerRef.current = null;
    };
  }, []);

  const runSummarize = useCallback(async () => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    const seq = ++sequenceRef.current;

    setLoading(true);
    setError(null);
    try {
      const data = await summarizeTask(request, taskId, {
        workspaceId,
        signal: controller.signal,
      });
      if (controller.signal.aborted || seq !== sequenceRef.current) return;
      setProposal(data);
      setEditable(toEditable(data));
    } catch (reason) {
      if (controller.signal.aborted || seq !== sequenceRef.current || isAbort(reason)) return;
      setError(mapSummaryError(reason));
    } finally {
      if (controllerRef.current === controller) controllerRef.current = null;
      if (!controller.signal.aborted && seq === sequenceRef.current) setLoading(false);
    }
  }, [request, taskId, toEditable, workspaceId]);

  const discardSummary = useCallback(() => {
    controllerRef.current?.abort();
    controllerRef.current = null;
    sequenceRef.current += 1;
    setLoading(false);
    setError(null);
    setProposal(null);
    setEditable(null);
  }, []);

  const updateListItem = useCallback((section: ListSectionKey, id: number, text: string) => {
    setEditable((current) => {
      if (!current) return current;
      return {
        ...current,
        [section]: current[section].map((item) => (item.id === id ? { ...item, text } : item)),
      };
    });
  }, []);

  const addListItem = useCallback((section: ListSectionKey) => {
    setEditable((current) => {
      if (!current || current[section].length >= TASK_SUMMARY_MAX_ITEMS_PER_SECTION) return current;
      return {
        ...current,
        [section]: [...current[section], { id: nextItemIdRef.current++, text: '' }],
      };
    });
  }, []);

  const removeListItem = useCallback((section: ListSectionKey, id: number) => {
    setEditable((current) => {
      if (!current) return current;
      return {
        ...current,
        [section]: current[section].filter((item) => item.id !== id),
      };
    });
  }, []);

  const coverageBanner = proposal
    ? proposal.selectionStrategy === 'NEWEST_FIRST'
      ? t('ai.summary.coverageNewestFirst', {
          included: proposal.includedCommentCount,
          total: proposal.totalCommentCount,
        })
      : proposal.totalCommentCount === 0
        ? t('ai.summary.coverageGitOnly')
        : t('ai.summary.coverageAll', {
            included: proposal.includedCommentCount,
            total: proposal.totalCommentCount,
          })
    : null;

  return (
    <section
      className="space-y-3 rounded-2xl border border-slate-200/90 bg-slate-50/75 p-4"
      aria-label={t('ai.summary.title')}
      data-testid="task-summary-section"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="inline-flex items-center gap-1.5 text-xs font-bold uppercase tracking-wider text-[var(--df-ink-muted)]">
          <SparklesIcon className="size-3.5 text-[var(--df-brand)]" />
          <span>{t('ai.summary.title')}</span>
        </h3>

        {!proposal ? (
          <button
            type="button"
            disabled={loading}
            onClick={() => void runSummarize()}
            data-testid="task-summary-trigger"
            className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-[var(--df-border)] bg-[var(--df-tint)] px-2.5 text-xs font-semibold text-[var(--df-brand)] transition hover:opacity-90 focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)] disabled:cursor-not-allowed disabled:opacity-45"
          >
            {loading ? <LoadingSpinner className="size-3.5" /> : <SparklesIcon className="size-3.5" />}
            <span>{t('ai.summary.trigger')}</span>
          </button>
        ) : (
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              disabled={loading}
              onClick={() => void runSummarize()}
              data-testid="task-summary-regenerate"
              className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 text-xs font-semibold text-[var(--df-brand)] transition hover:bg-[var(--df-surface-subtle)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)] disabled:cursor-not-allowed disabled:opacity-45"
            >
              <RefreshIcon className={clsx('size-3.5', loading && 'animate-spin motion-reduce:animate-none')} />
              <span>{t('ai.summary.regenerate')}</span>
            </button>
            <button
              type="button"
              onClick={discardSummary}
              data-testid="task-summary-discard"
              className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 text-xs font-semibold text-[var(--df-ink-secondary)] transition hover:bg-[var(--df-surface-subtle)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)]"
            >
              <XIcon className="size-3.5" />
              <span>{t('ai.summary.discard')}</span>
            </button>
          </div>
        )}
      </div>

      {loading && (
        <div className="flex items-center gap-2 text-xs text-slate-500" role="status" data-testid="task-summary-loading">
          <LoadingSpinner className="size-3.5 text-indigo-600" />
          <span>{t('ai.summary.loading')}</span>
        </div>
      )}

      {error && (
        <div
          className="rounded-xl border border-rose-200 bg-rose-50/90 p-2.5 text-xs text-rose-800"
          role="alert"
          data-testid="task-summary-error"
        >
          <div className="flex items-start gap-2">
            <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
            <div className="min-w-0 flex-1">
              <p>{error.message}</p>
              {error.retryable && (
                <button
                  type="button"
                  disabled={loading}
                  onClick={() => void runSummarize()}
                  className="mt-1.5 font-semibold text-rose-700 underline hover:text-rose-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-45"
                >
                  {t('common.retry')}
                </button>
              )}
            </div>
          </div>
        </div>
      )}

      {!proposal && !loading && !error && (
        <p className="text-[11px] leading-4 text-slate-500">{t('ai.summary.idleHint')}</p>
      )}

      {proposal && editable && (
        <div className="space-y-3 text-xs" data-testid="task-summary-result">
          {/* Coverage and truncation banner */}
          <div
            className={clsx(
              'space-y-1.5 rounded-xl border p-2.5',
              proposal.truncated
                ? 'border-amber-200 bg-amber-50/90 text-amber-950'
                : 'border-indigo-200/80 bg-indigo-50/60 text-indigo-950',
            )}
            data-testid="task-summary-coverage"
          >
            <p className="font-semibold leading-4">{coverageBanner}</p>
            {proposal.truncated && (
              <p className="flex items-start gap-1.5 text-[11px] leading-4 text-amber-900" data-testid="task-summary-truncated-notice">
                <AlertTriangleIcon className="mt-0.5 size-3.5 shrink-0 text-amber-700" />
                <span>{t('ai.summary.truncatedNotice')}</span>
              </p>
            )}
          </div>

          {/* Git/CI context badge & summary */}
          <GitContextBanner
            included={proposal.gitContextIncluded}
            gitContext={proposal.gitContext}
          />

          {/* Editable overview */}
          <label className="block space-y-1">
            <span className="block font-semibold text-slate-700">{t('ai.summary.section.overview')}</span>
            <textarea
              value={editable.overview}
              maxLength={TASK_SUMMARY_MAX_OVERVIEW_LENGTH}
              rows={3}
              aria-label={t('ai.summary.section.overview')}
              onChange={(event) => setEditable({ ...editable, overview: event.target.value })}
              className="w-full resize-y rounded-xl border border-slate-200 bg-white p-2 text-xs leading-5 text-slate-800 focus:border-indigo-400 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            />
          </label>

          {/* Editable list sections */}
          <EditableSummaryList
            label={t('ai.summary.section.decisions')}
            sectionKey="decisions"
            items={editable.decisions}
            onChange={updateListItem}
            onAdd={addListItem}
            onRemove={removeListItem}
          />
          <EditableSummaryList
            label={t('ai.summary.section.openQuestions')}
            sectionKey="openQuestions"
            items={editable.openQuestions}
            onChange={updateListItem}
            onAdd={addListItem}
            onRemove={removeListItem}
          />
          <EditableSummaryList
            label={t('ai.summary.section.nextActions')}
            sectionKey="nextActions"
            items={editable.nextActions}
            onChange={updateListItem}
            onAdd={addListItem}
            onRemove={removeListItem}
          />

          <p className="text-[11px] leading-4 text-slate-500">{t('ai.summary.readOnlyNotice')}</p>
        </div>
      )}
    </section>
  );
}

function GitContextBanner({
  included,
  gitContext,
}: {
  included: boolean;
  gitContext: TaskSummaryGitContext | null;
}) {
  const { t } = useI18n();

  if (!included || !gitContext) {
    return (
      <div
        className="flex items-center gap-1.5 rounded-xl border border-slate-200/80 bg-white/80 px-2.5 py-2 text-[11px] text-slate-500"
        data-testid="task-summary-git-context"
      >
        <GitBranchIcon className="size-3.5 shrink-0 text-slate-400" />
        <span>{t('ai.summary.gitNotIncluded')}</span>
      </div>
    );
  }

  return (
    <div
      className="space-y-1.5 rounded-xl border border-slate-200 bg-white px-2.5 py-2 text-[11px] text-slate-700"
      data-testid="task-summary-git-context"
    >
      <div className="flex flex-wrap items-center gap-1.5">
        <span className="inline-flex items-center gap-1 rounded bg-emerald-50 px-1.5 py-0.5 text-[10px] font-bold text-emerald-800 ring-1 ring-inset ring-emerald-200">
          <GitBranchIcon className="size-3" />
          <span>{t('ai.summary.gitIncluded')}</span>
        </span>
        <span className="tabular-nums text-slate-600">{gitContext.commitCount} commit</span>
        {gitContext.prCount > 0 && (
          <span className="tabular-nums text-slate-600">
            · {gitContext.prCount} PR ({gitContext.openPrCount} mở)
          </span>
        )}
      </div>

      {gitContext.latestCommitShortSha && (
        <p className="break-words text-slate-600">
          <code className="font-mono-code rounded bg-slate-100 px-1 py-0.5 text-[10px] text-slate-800">
            {gitContext.latestCommitShortSha}
          </code>
          {gitContext.latestCommitMessagePreview ? ` ${gitContext.latestCommitMessagePreview}` : ''}
        </p>
      )}

      {gitContext.primaryPrNumber !== null && (
        <p className="break-words text-slate-600">
          PR #{gitContext.primaryPrNumber}
          {gitContext.primaryPrTitle ? `: ${gitContext.primaryPrTitle}` : ''}
          {gitContext.primaryPrStatus ? ` (${gitContext.primaryPrStatus})` : ''}
        </p>
      )}

      {(gitContext.ciStatus || gitContext.ciConclusion) && (
        <p className="break-words text-slate-600">
          CI: {[gitContext.ciStatus, gitContext.ciConclusion].filter(Boolean).join(' / ')}
          {gitContext.ciStaleForLatestCommit ? ` · ${t('ai.summary.gitCiStale')}` : ''}
        </p>
      )}
    </div>
  );
}

function EditableSummaryList({
  label,
  sectionKey,
  items,
  onChange,
  onAdd,
  onRemove,
}: {
  label: string;
  sectionKey: ListSectionKey;
  items: EditableListItem[];
  onChange(section: ListSectionKey, id: number, text: string): void;
  onAdd(section: ListSectionKey): void;
  onRemove(section: ListSectionKey, id: number): void;
}) {
  const { t } = useI18n();
  return (
    <div className="space-y-1.5" data-testid={`task-summary-${sectionKey}`}>
      <div className="flex items-center justify-between gap-2">
        <span className="font-semibold text-slate-700">{label}</span>
        {items.length < TASK_SUMMARY_MAX_ITEMS_PER_SECTION && (
          <button
            type="button"
            onClick={() => onAdd(sectionKey)}
            className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-semibold text-indigo-700 hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            <PlusIcon className="size-3" />
            <span>{t('ai.summary.addItem')}</span>
          </button>
        )}
      </div>

      {items.length === 0 ? (
        <p className="text-[11px] text-slate-400">{t('ai.summary.emptySection')}</p>
      ) : (
        <ul className="space-y-1.5">
          {items.map((item, index) => (
            <li key={item.id} className="flex items-center gap-1.5">
              <input
                type="text"
                value={item.text}
                maxLength={TASK_SUMMARY_MAX_ITEM_LENGTH}
                aria-label={`${label} ${index + 1}`}
                onChange={(event) => onChange(sectionKey, item.id, event.target.value)}
                className="min-w-0 flex-1 rounded-lg border border-slate-200 bg-white px-2 py-1 text-xs text-slate-800 focus:border-indigo-400 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              />
              <button
                type="button"
                onClick={() => onRemove(sectionKey, item.id)}
                aria-label={`${t('ai.summary.removeItem')} ${label} ${index + 1}`}
                className="grid size-7 shrink-0 place-items-center rounded-lg text-slate-400 transition hover:bg-slate-200/70 hover:text-slate-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                <XIcon className="size-3.5" />
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
