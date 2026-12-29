import { useCallback, useEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import { reportAiAnswerOutcome, requestAiChecklist, requestSuggestedFix } from '../../api/aiApi';
import { createTaskChecklistItem } from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import type { AiAnswerOutcome, AiChecklistProposal, SuggestedFix, SuggestedFixConfidence } from '../../types/ai';
import { AI_CHECKLIST_MAX_ITEMS } from '../../types/ai';
import { ApiError } from '../../types/board';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  CheckCircleIcon,
  CheckSquareIcon,
  RefreshIcon,
  SparklesIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { buildMcpCommand, copyText, formatRemediationMarkdown } from './aiFixCommand';
import type { FailedCiState } from './TaskGitActivitySection';
import { currentLocale, useI18n } from '../../i18n/I18nProvider';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';
import type { MessageKey } from '../../i18n/messages.vi';
import { taskPanelClass, taskPanelHeadingClass } from './taskPanel';

/** Successful fixes for this page session: the server charges the AI quota for every request. */
const suggestedFixCache = new Map<string, SuggestedFix>();

/** What the person chose for a cached fix, by its answer ID, so that a reopened task still shows it. */
const chosenOutcomes = new Map<string, AiAnswerOutcome>();

const OUTCOME_CHOICES: { value: AiAnswerOutcome; label: MessageKey }[] = [
  { value: 'ACCEPTED', label: 'taskAiFix.outcomeAccepted' },
  { value: 'CHANGED', label: 'taskAiFix.outcomeChanged' },
  { value: 'REJECTED', label: 'taskAiFix.outcomeRejected' },
];

export function clearSuggestedFixCache() {
  chosenOutcomes.clear();
  suggestedFixCache.clear();
}

export interface TaskAiFixSectionProps {
  workspaceId: string;
  taskId: string;
  /** Mirrors the modal's editable state: an archived or read-only card may still read, never persist. */
  canEdit: boolean;
  /** The fix is requested automatically only for a task with a linked failed run. */
  failedCi: FailedCiState;
  onChecklistChanged?(): void;
}

/** Empty-state reasons for a `404 CI_SUMMARY_NOT_FOUND`, decided from the server's fixed detail text. */
type EmptyReason = 'no-link' | 'processing' | 'summarizing' | 'terminal';

const CONFIDENCE_META: Record<SuggestedFixConfidence, { label: MessageKey; className: string }> = {
  LOW: { label: 'taskAiFix.low', className: 'bg-slate-100 text-slate-700 ring-slate-200' },
  MEDIUM: { label: 'taskAiFix.medium', className: 'bg-amber-50 text-amber-800 ring-amber-200' },
  HIGH: { label: 'taskAiFix.high', className: 'bg-emerald-50 text-emerald-800 ring-emerald-200' },
};

const CHECKLIST_LIMIT_MESSAGE: MessageKey = 'taskAiFix.theTaskHasReachedThe';

/**
 * Classifies the fixed detail strings the O2 summary read returns with `CI_SUMMARY_NOT_FOUND`
 * (`TaskCiSummaryResolver`, backend). Fixed text, never user data, so matching on it is safe.
 */
function classifyEmpty(detail: string): EmptyReason {
  const text = detail.toLowerCase();
  if (text.includes('terminal state')) return 'terminal';
  if (text.includes('currently being summarized')) return 'summarizing';
  if (text.includes('still being processed') || text.includes('retry shortly')) return 'processing';
  if (text.includes('no linked ci failure') || text.includes('not backfilled') || text.includes('v39')) return 'no-link';
  return 'no-link';
}

function emptyMessage(reason: EmptyReason, t: Translate): { title: string; body: string; retryable: boolean } {
  switch (reason) {
    case 'processing':
      return {
        title: t('taskAiFix.theCiFailureLogIs'),
        body: t('taskAiFix.devflowIsDownloadingAndProcessing'),
        retryable: true,
      };
    case 'summarizing':
      return {
        title: t('taskAiFix.summarisingTheCiFailureLog'),
        body: t('taskAiFix.theLogIsReadyAnd'),
        retryable: true,
      };
    case 'terminal':
      return {
        title: t('taskAiFix.thisRunWillNotHave'),
        body: t('taskAiFix.theCiFailureLogOf'),
        retryable: false,
      };
    case 'no-link':
    default:
      return {
        title: t('taskAiFix.noLinkedCiFailure'),
        body: t('taskAiFix.thisTaskHasNoFailed'),
        retryable: false,
      };
  }
}

function mapError(reason: unknown, t: Translate): { message: string; retryable: boolean } {
  if (reason instanceof ApiError) {
    if (reason.status === 0) {
      return {
        message: t('taskAiFix.theRequestTimedOutOr'),
        retryable: true,
      };
    }
    switch (problemCode(reason)) {
      case 'AI_RATE_LIMITED': {
        const wait = retryAfterSeconds(reason) ?? 10;
        return { message: t('aiBoardDraft.youHaveUsedUpYour', { wait }), retryable: true };
      }
      case 'AI_OUTPUT_INVALID':
        return { message: t('taskAiFix.theAiReturnedAnUnusable'), retryable: true };
      case 'AI_PROVIDER_UNAVAILABLE':
        return { message: t('taskAiFix.theAiServiceIsTemporarily'), retryable: true };
      case 'MEMBERSHIP_CHECK_UNAVAILABLE':
      case 'PROJECT_DATA_UNAVAILABLE':
      case 'CI_DATA_UNAVAILABLE':
        return { message: t('taskAiFix.devflowCouldNotReadThe'), retryable: true };
      case 'TASK_NOT_FOUND':
        return { message: t('taskAiFix.taskNotFoundItMay'), retryable: false };
      case 'TASK_ARCHIVED':
        return { message: t('taskAiFix.theTaskIsArchivedSo'), retryable: false };
      case 'WORKSPACE_ACCESS_DENIED':
        return { message: t('taskAiFix.youNoLongerHaveAccess'), retryable: false };
      default:
        return { message: t('taskAiFix.couldNotLoadTheSuggested'), retryable: true };
    }
  }
  return { message: t('taskAiFix.couldNotLoadTheSuggested'), retryable: true };
}

function isAbort(reason: unknown): boolean {
  return (reason instanceof DOMException && reason.name === 'AbortError') ||
    (reason instanceof Error && reason.name === 'AbortError');
}

/**
 * AI remediation and checklist panel for the task detail modal (T-060). Every remediation field is untrusted model
 * output and is rendered strictly as plain text through React children: no raw HTML injection, no HTML parser,
 * no auto-apply.
 */
export function TaskAiFixSection({ workspaceId, taskId, canEdit, failedCi, onChecklistChanged }: TaskAiFixSectionProps) {
  const { sessionGeneration, user } = useAuth();
  // A different person or task must never see the previous response; keying the subtree resets it wholesale.
  return (
    <ScopedTaskAiFix
      key={JSON.stringify([sessionGeneration, user?.id, workspaceId, taskId])}
      workspaceId={workspaceId}
      taskId={taskId}
      canEdit={canEdit}
      failedCi={failedCi}
      onChecklistChanged={onChecklistChanged}
    />
  );
}

function ScopedTaskAiFix({ workspaceId, taskId, canEdit, failedCi, onChecklistChanged }: TaskAiFixSectionProps) {
  const t = useStableT();
  const { request, sessionGeneration, user } = useAuth();
  const runKey = failedCi.status === 'ready' ? failedCi.runKey : null;
  const cacheKey = runKey === null ? null : JSON.stringify([sessionGeneration, user?.id, workspaceId, taskId, runKey]);
  const noFailedRun = failedCi.status === 'ready' && runKey === null;
  const [fix, setFix] = useState<SuggestedFix | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<{ message: string; retryable: boolean } | null>(null);
  const [empty, setEmpty] = useState<EmptyReason | null>(null);

  const [mcpCopyState, setMcpCopyState] = useState<'idle' | 'copied' | 'manual' | 'failed'>('idle');
  const [manualText, setManualText] = useState<string | null>(null);
  const [markdownState, setMarkdownState] = useState<'idle' | 'copied' | 'manual' | 'failed'>('idle');
  const [manualMarkdown, setManualMarkdown] = useState<string | null>(null);

  const [proposal, setProposal] = useState<AiChecklistProposal | null>(null);
  const [proposalItems, setProposalItems] = useState<{ id: number; text: string; selected: boolean }[]>([]);
  const [proposalLoading, setProposalLoading] = useState(false);
  const [proposalError, setProposalError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [confirmResult, setConfirmResult] = useState<{ created: number; failures: { text: string; message: string }[] } | null>(null);

  /** Items of the current proposal that Board stored exactly as proposed, over all confirmations. */
  const storedAsProposedRef = useRef(0);
  const sequenceRef = useRef(0);
  const controllerRef = useRef<AbortController | null>(null);
  const aliveRef = useRef(true);

  const load = useCallback(async () => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    const seq = ++sequenceRef.current;
    setLoading(true);
    setError(null);
    setEmpty(null);
    setFix(null);
    try {
      const data = await requestSuggestedFix(request, taskId, { signal: controller.signal, language: currentLocale() });
      if (controller.signal.aborted || seq !== sequenceRef.current) return;
      if (cacheKey) suggestedFixCache.set(cacheKey, data);
      setFix(data);
    } catch (reason) {
      if (controller.signal.aborted || seq !== sequenceRef.current || isAbort(reason)) return;
      if (problemCode(reason) === 'CI_SUMMARY_NOT_FOUND') {
        // The empty state must not claim the panel failed: it is a legitimate, explained outcome.
        setEmpty(classifyEmpty(reason instanceof ApiError ? reason.problem?.detail ?? '' : ''));
        return;
      }
      setError(mapError(reason, t));
    } finally {
      if (controllerRef.current === controller) controllerRef.current = null;
      if (!controller.signal.aborted && seq === sequenceRef.current) setLoading(false);
    }
  }, [cacheKey, request, taskId, t]);

  useEffect(() => {
    aliveRef.current = true;
    return () => {
      aliveRef.current = false;
      controllerRef.current?.abort();
      controllerRef.current = null;
    };
  }, []);

  // Only a change of the failed runs asks again; a new `request` identity must not spend quota.
  useEffect(() => {
    if (!cacheKey) return;
    const cached = suggestedFixCache.get(cacheKey);
    if (!cached) {
      void load();
      return;
    }
    setFix(cached);
    setEmpty(null);
    setError(null);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [cacheKey]);

  const generateProposal = useCallback(async () => {
    setProposalLoading(true);
    setProposalError(null);
    setConfirmResult(null);
    try {
      const data = await requestAiChecklist(request, taskId, { language: currentLocale() });
      if (!aliveRef.current) return;
      storedAsProposedRef.current = 0;
      setProposal(data);
      setProposalItems(data.items.map((text, index) => ({ id: index + 1, text, selected: true })));
    } catch (reason) {
      if (!aliveRef.current || isAbort(reason)) return;
      setProposalError(mapError(reason, t).message);
    } finally {
      if (aliveRef.current) setProposalLoading(false);
    }
  }, [request, taskId, t]);

  const confirmProposal = useCallback(async () => {
    const selected = proposalItems.filter((item) => item.selected && item.text.trim().length > 0);
    if (selected.length === 0) {
      setProposalError(t('taskAiFix.selectAtLeastOneItem'));
      return;
    }
    setConfirming(true);
    setProposalError(null);
    setConfirmResult(null);
    const failures: { text: string; message: string }[] = [];
    let created = 0;
    // Also after the panel was closed: what Board stored until then is stored.
    const reportStored = () => {
      if (created === 0 || !proposal?.answerId) return;
      const complete = storedAsProposedRef.current === proposal.items.length;
      // The items are stored whatever happens to the report, so a failed one needs no notice.
      reportAiAnswerOutcome(request, workspaceId, proposal.answerId, complete ? 'ACCEPTED' : 'CHANGED').catch(() => {});
    };
    for (const item of selected) {
      try {
        await createTaskChecklistItem(request, taskId, item.text);
        created += 1;
        if (item.text.trim() === proposal?.items[item.id - 1]?.trim()) storedAsProposedRef.current += 1;
        if (!aliveRef.current) return reportStored();
        // Drop each created item immediately, so a later failure leaves only what still needs action.
        setProposalItems((current) => current.filter((candidate) => candidate !== item));
      } catch (reason) {
        if (!aliveRef.current) return reportStored();
        failures.push({ text: item.text, message: checklistFailureMessage(reason, t) });
      }
    }
    setConfirmResult({ created, failures });
    setConfirming(false);
    // Refresh the real checklist as soon as anything was written, even when later items failed.
    if (created > 0) onChecklistChanged?.();
    reportStored();
  }, [onChecklistChanged, proposal, proposalItems, request, taskId, t, workspaceId]);

  const copyMcpCommand = useCallback(async () => {
    const result = await copyText(buildMcpCommand(workspaceId, taskId));
    if (result.status === 'copied') {
      setMcpCopyState('copied');
      setManualText(null);
      return;
    }
    setMcpCopyState('manual');
    setManualText(result.text);
  }, [taskId, workspaceId]);

  const copyMarkdown = useCallback(async () => {
    if (!fix) return;
    const result = await copyText(formatRemediationMarkdown(fix, t));
    if (result.status === 'copied') {
      setMarkdownState('copied');
      setManualMarkdown(null);
      return;
    }
    setMarkdownState('manual');
    setManualMarkdown(result.text);
  }, [fix, t]);

  const retry = () => {
    void load();
  };

  const idle = !loading && !fix && !empty && !error;
  const pending = loading || (idle && failedCi.status === 'loading');
  const shownEmpty = empty ?? (idle && noFailedRun ? 'no-link' : null);
  const emptyState = shownEmpty ? emptyMessage(shownEmpty, t) : null;
  // A linked failed run exists for the remediation and for a processing/terminal attempt; "no link" has no handoff.
  const hasFailedRun = Boolean(fix) || (empty !== null && empty !== 'no-link');

  return (
    <section
      className={`space-y-3 ${taskPanelClass}`}
      aria-label={t('taskAiFix.aiSuggestedCiFix')}
      data-testid="task-ai-fix-section"
    >
      <div className="flex items-center justify-between gap-2">
        <h3 className={`inline-flex items-center gap-2 ${taskPanelHeadingClass}`}>
          <SparklesIcon className="size-4 text-[var(--df-brand)]" />
          <span>{t('taskAiFix.suggestedCiFix')}</span>
        </h3>
        <button
          type="button"
          disabled={loading || failedCi.status === 'loading' || noFailedRun}
          onClick={retry}
          aria-label={t('taskAiFix.reloadSuggestedFix')}
          className="inline-flex size-7 items-center justify-center rounded-lg text-slate-500 transition hover:bg-white hover:text-indigo-600 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
        >
          <RefreshIcon className={clsx('size-3.5', loading && 'animate-spin motion-reduce:animate-none')} />
        </button>
      </div>

      {/* Fixed-height remediation area: the skeleton occupies the same box the result will use (no layout jump). */}
      <div className="min-h-24 space-y-2" data-testid="ai-fix-remediation">
        {pending && (
          <div className="flex items-center gap-2 text-xs text-slate-500" role="status">
            <LoadingSpinner className="size-3.5 text-indigo-600" />
            <span>{t('taskAiFix.analysingTheCiFailure')}</span>
          </div>
        )}

        {!loading && error && (
          <div className="rounded-xl border border-rose-200 bg-rose-50/90 p-2.5 text-xs text-rose-800" role="alert">
            <div className="flex items-start gap-2">
              <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
              <div className="min-w-0 flex-1">
                <p>{error.message}</p>
                {error.retryable && (
                  <button
                    type="button"
                    onClick={retry}
                    className="mt-1.5 font-semibold text-rose-700 underline hover:text-rose-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
                  >
                    {t('common.retry')}
                  </button>
                )}
              </div>
            </div>
          </div>
        )}

        {!loading && emptyState && (
          <div className="rounded-xl border border-slate-200 bg-white/80 p-2.5 text-xs text-slate-600">
            <p className="font-semibold text-slate-700">{emptyState.title}</p>
            <p className="mt-1 leading-5">{emptyState.body}</p>
            {emptyState.retryable && (
              <button
                type="button"
                onClick={retry}
                className="mt-1.5 font-semibold text-indigo-700 underline hover:text-indigo-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                {t('common.retry')}
              </button>
            )}
          </div>
        )}

        {!loading && fix && <RemediationBody fix={fix} />}
        {!loading && fix?.answerId && (
          <OutcomeChoice key={fix.answerId} workspaceId={workspaceId} answerId={fix.answerId} />
        )}

        {idle && failedCi.status === 'unavailable' && (
          <div className="rounded-xl border border-slate-200 bg-white/80 p-2.5 text-xs text-slate-600">
            <p className="leading-5">{t('taskAiFix.gitCiDataCouldNot')}</p>
            <button
              type="button"
              onClick={retry}
              className="mt-1.5 font-semibold text-indigo-700 underline hover:text-indigo-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              {t('taskAiFix.getASuggestedFix')}
            </button>
          </div>
        )}
      </div>

      {/* Primary copy control (D6): a handoff convenience, never required and never shown without a failed run. */}
      {hasFailedRun && !error && (
        <div className="space-y-1.5 border-t border-[var(--df-border)] pt-2.5">
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() => void copyMcpCommand()}
              className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 text-xs font-semibold text-[var(--df-brand)] transition hover:bg-[var(--df-surface-subtle)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)]"
            >
              {t('taskAiFix.copyMcpCommand')}
            </button>
            {mcpCopyState === 'copied' && (
              <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-[var(--success)]" role="status">
                <CheckCircleIcon className="size-3.5" />
                {t('taskAiFix.mcpCommandCopied')}
              </span>
            )}
          </div>
          <p className="text-[11px] leading-4 text-slate-500">
            {t('taskAiFix.aQuickHandoffPasteThis')}{' '}<span className="font-mono-code">getMyTasks</span>{t('taskAiFix.soThisStepIsOptional')}
          </p>
          <p className="text-[11px] leading-4 text-slate-500">
            {t('taskAiFix.command')}{' '}
            <code className="font-mono-code break-all rounded bg-white px-1 py-0.5 text-slate-700">
              {buildMcpCommand(workspaceId, taskId)}
            </code>
          </p>
          {(mcpCopyState === 'manual' || mcpCopyState === 'failed') && manualText && (
            <div className="space-y-1">
              <p className="text-[11px] font-semibold text-amber-800">
                {t('taskAiFix.theBrowserDoesNotAllow')}
              </p>
              <textarea
                readOnly
                aria-label={t('taskAiFix.mcpCommandToCopyManually')}
                value={manualText}
                rows={2}
                onFocus={(event) => event.currentTarget.select()}
                className="w-full resize-none rounded-lg border border-amber-200 bg-amber-50 px-2 py-1.5 font-mono-code text-[11px] text-amber-950"
              />
            </div>
          )}
        </div>
      )}

      {fix && (
        <div className="space-y-1.5 border-t border-[var(--df-border)] pt-2.5">
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() => void copyMarkdown()}
              className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 text-xs font-semibold text-[var(--df-brand)] transition hover:bg-[var(--df-surface-subtle)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)]"
            >
              {t('taskAiFix.copySuggestionMarkdown')}
            </button>
            {markdownState === 'copied' && (
              <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-[var(--success)]" role="status">
                <CheckCircleIcon className="size-3.5" />
                {t('taskAiFix.suggestionCopied')}
              </span>
            )}
          </div>
          <p className="text-[11px] leading-4 text-slate-500">
            {t('taskAiFix.theCopyIsPlainText')}
          </p>
          {markdownState === 'manual' && manualMarkdown && (
            <div className="space-y-1">
              <p className="text-[11px] font-semibold text-amber-800">
                {t('taskAiFix.theBrowserDoesNotAllow2')}
              </p>
              <textarea
                readOnly
                aria-label={t('taskAiFix.suggestedFixToCopyManually')}
                value={manualMarkdown}
                rows={6}
                onFocus={(event) => event.currentTarget.select()}
                className="w-full resize-y rounded-lg border border-amber-200 bg-amber-50 px-2 py-1.5 font-mono-code text-[11px] text-amber-950"
              />
            </div>
          )}
        </div>
      )}

      <div className="space-y-2 border-t border-slate-200/80 pt-2.5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h4 className="inline-flex items-center gap-1.5 text-xs font-semibold text-[var(--df-ink)]">
            <CheckSquareIcon className="size-3.5 text-slate-400" />
            <span>{t('taskAiFix.suggestedChecklist')}</span>
          </h4>
          <button
            type="button"
            disabled={!canEdit || proposalLoading || confirming}
            onClick={() => void generateProposal()}
            title={!canEdit ? t('taskAiFix.theTaskIsReadOnly') : undefined}
            className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-indigo-200 bg-indigo-50 px-2.5 text-xs font-semibold text-indigo-800 transition hover:border-indigo-300 hover:bg-indigo-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
          >
            {proposalLoading ? <LoadingSpinner className="size-3.5" /> : <SparklesIcon className="size-3.5" />}
            {t('taskAiFix.createAiChecklist')}
          </button>
        </div>
        {!canEdit && (
          <p className="text-[11px] leading-4 text-slate-500">
            {t('taskAiFix.theTaskIsReadOnly2')}
          </p>
        )}

        {proposalError && (
          <div className="rounded-xl border border-rose-200 bg-rose-50/90 p-2.5 text-xs text-rose-800" role="alert">
            <div className="flex items-start gap-2">
              <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
              <p className="min-w-0 flex-1">{proposalError}</p>
            </div>
          </div>
        )}

        {proposal && proposalItems.length > 0 && (
          <div className="space-y-2">
            <p className="text-[11px] leading-4 text-slate-500">
              {t('taskAiFix.aiOnlySuggestsSelectAnd')}
            </p>
            <ul className="space-y-1.5">
              {proposalItems.map((item, index) => (
                <li key={item.id} className="flex items-start gap-2 rounded-xl bg-white p-2 ring-1 ring-inset ring-slate-200/80">
                  <input
                    type="checkbox"
                    checked={item.selected}
                    disabled={confirming}
                    aria-label={t('taskAiFix.selectItem', { value: index + 1 })}
                    onChange={() => setProposalItems((current) =>
                      current.map((candidate) => candidate === item ? { ...candidate, selected: !candidate.selected } : candidate))}
                    className="mt-0.5 size-4 shrink-0 rounded border-slate-300 text-indigo-600 focus-visible:ring-2 focus-visible:ring-indigo-500"
                  />
                  <input
                    type="text"
                    value={item.text}
                    disabled={confirming}
                    maxLength={255}
                    aria-label={t('taskAiFix.contentOfItem', { value: index + 1 })}
                    onChange={(event) => setProposalItems((current) =>
                      current.map((candidate) => candidate === item ? { ...candidate, text: event.target.value } : candidate))}
                    className="min-w-0 flex-1 rounded-lg border border-slate-200 px-2 py-1 text-xs text-slate-800 focus:border-indigo-400 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                  />
                </li>
              ))}
            </ul>
            <button
              type="button"
              disabled={!canEdit || confirming}
              onClick={() => void confirmProposal()}
              className="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-indigo-600 px-3 text-xs font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-1 disabled:opacity-45"
            >
              {confirming ? <LoadingSpinner className="size-3.5 text-white" /> : <CheckCircleIcon className="size-3.5" />}
              {t('taskAiFix.confirmChecklistCreation')}
            </button>
          </div>
        )}

        {confirmResult && (
          <div
            className={clsx(
              'space-y-1 rounded-xl border p-2.5 text-xs',
              confirmResult.failures.length > 0
                ? 'border-amber-200 bg-amber-50/90 text-amber-950'
                : 'border-emerald-200 bg-emerald-50/90 text-emerald-900',
            )}
            role="status"
          >
            <p className="inline-flex items-center gap-1.5 font-semibold">
              {confirmResult.failures.length > 0
                ? <AlertTriangleIcon className="size-3.5 shrink-0" />
                : <CheckCircleIcon className="size-3.5 shrink-0" />}
              {t('taskAiFix.createdItems', { created: confirmResult.created })}
            </p>
            {confirmResult.failures.length > 0 && (
              <>
                <p>{t('taskAiFix.couldNotCreateItemsThey', { count: confirmResult.failures.length })}</p>
                <ul className="space-y-1">
                  {confirmResult.failures.map((failure, index) => (
                    <li key={`${index}-${failure.text}`} className="leading-5">
                      <span className="font-semibold">{failure.text}</span> — {failure.message}
                    </li>
                  ))}
                </ul>
              </>
            )}
            {confirmResult.failures.length > 0 && <button
              type="button"
              onClick={() => setConfirmResult(null)}
              className="font-semibold underline hover:text-amber-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
            >
              {t('taskAiFix.hideNotice')}
            </button>}
          </div>
        )}

        {!proposal && !proposalLoading && (
          <p className="text-[11px] leading-4 text-slate-500">
            {t('taskAiFix.aiSuggestsUpToItems', { aiChecklistMaxItems: AI_CHECKLIST_MAX_ITEMS })}
          </p>
        )}
      </div>
    </section>
  );
}

/** The person says what became of the suggestion. It is their report, not a proof that the fix worked. */
function OutcomeChoice({ workspaceId, answerId }: { workspaceId: string; answerId: string }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const [chosen, setChosen] = useState(() => chosenOutcomes.get(answerId) ?? null);
  const [saving, setSaving] = useState<AiAnswerOutcome | null>(null);
  const [failed, setFailed] = useState<{ outcome: AiAnswerOutcome; message: string; retryable: boolean } | null>(null);

  const report = async (outcome: AiAnswerOutcome) => {
    if (saving || outcome === chosen) return;
    setSaving(outcome);
    setFailed(null);
    try {
      await reportAiAnswerOutcome(request, workspaceId, answerId, outcome);
      chosenOutcomes.set(answerId, outcome);
      setChosen(outcome);
    } catch (reason) {
      const code = problemCode(reason);
      const closed = code === 'AI_ANSWER_NOT_FOUND' || code === 'WORKSPACE_ACCESS_DENIED';
      setFailed({
        outcome,
        retryable: !closed,
        message: closed ? t('taskAiFix.outcomeClosed')
          : code === 'AI_RATE_LIMITED' ? t('taskAiFix.outcomeTooMany', { wait: retryAfterSeconds(reason) ?? 10 })
            : t('taskAiFix.outcomeFailed'),
      });
    } finally {
      setSaving(null);
    }
  };

  return (
    <div className="space-y-1.5 pt-1" data-testid="ai-fix-outcome">
      <p id={`ai-outcome-${answerId}`} className="text-xs text-[var(--df-ink-muted)]">{t('taskAiFix.outcomeQuestion')}</p>
      <div role="group" aria-labelledby={`ai-outcome-${answerId}`} className="flex flex-wrap gap-1.5">
        {OUTCOME_CHOICES.map(({ value, label }) => (
          <button
            key={value}
            type="button"
            aria-pressed={chosen === value}
            // Not `disabled`: that would drop the keyboard focus while the choice is being saved.
            aria-disabled={saving !== null}
            onClick={() => void report(value)}
            className={clsx('df-tool', chosen === value && 'bg-[var(--df-tint)]! text-[var(--df-on-tint)]!')}
          >
            {saving === value ? <LoadingSpinner className="size-3.5" />
              : chosen === value && <CheckCircleIcon className="size-3.5" />}
            {t(label)}
          </button>
        ))}
      </div>
      <p role="status" className="text-xs text-[var(--df-ink-muted)] empty:hidden">
        {chosen && !saving && !failed ? t('taskAiFix.outcomeSaved') : ''}
      </p>
      {failed && (
        <p role="alert" className="text-xs text-[var(--destructive)]">
          {failed.message}{' '}
          {failed.retryable && (
            <button
              type="button"
              onClick={() => void report(failed.outcome)}
              className="font-semibold underline focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)]"
            >
              {t('common.retry')}
            </button>
          )}
        </p>
      )}
    </div>
  );
}

function RemediationBody({ fix }: { fix: SuggestedFix }) {
  const { t } = useI18n();
  const confidence = CONFIDENCE_META[fix.confidence];
  const hasDiff = fix.diff !== null && fix.diff.trim().length > 0;

  return (
    <div className="space-y-2.5 text-xs">
      <div className="flex flex-wrap items-center gap-1.5">
        <span className={clsx('rounded px-1.5 py-0.5 text-[10px] font-bold ring-1 ring-inset', confidence.className)}>
          {t('taskAiFix.confidence', { label: t(confidence.label) })}
        </span>
        {fix.runAttempt !== null && (
          <span className="text-[11px] text-[var(--df-ink-muted)]">{t('taskAiFix.attempt', { runAttempt: fix.runAttempt })}</span>
        )}
      </div>

      {/* Model output, rendered as text only: React escapes every child, and no HTML parser is involved. */}
      <p className="whitespace-pre-wrap break-words leading-5 text-slate-700">{fix.summary}</p>

      {hasDiff && (
        <div className="space-y-1">
          <p className="font-semibold text-slate-700">{t('taskAiFix.suggestedPatch')}</p>
          <pre className="max-h-64 overflow-auto rounded-xl bg-slate-900/95 p-2.5 text-[11px] leading-4 text-slate-100">
            <code className="font-mono-code whitespace-pre">{fix.diff}</code>
          </pre>
          <p className="text-[11px] text-[var(--df-ink-muted)]">
            {t('taskAiFix.thePatchIsForReference')}
          </p>
        </div>
      )}

      <div className="space-y-1">
        <p className="font-semibold text-slate-700">{t('taskAiFix.steps')}</p>
        <ol className="list-decimal space-y-1 pl-4 leading-5 text-slate-700">
          {fix.steps.map((step, index) => (
            <li key={`${index}-${step}`} className="break-words">{step}</li>
          ))}
        </ol>
      </div>

      {fix.caveats.length > 0 && (
        <div className="space-y-1">
          <p className="font-semibold text-slate-700">{t('taskAiFix.caveats')}</p>
          <ul className="list-disc space-y-1 pl-4 leading-5 text-slate-600">
            {fix.caveats.map((caveat, index) => (
              <li key={`${index}-${caveat}`} className="break-words">{caveat}</li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}

function checklistFailureMessage(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'CHECKLIST_LIMIT_REACHED') return t(CHECKLIST_LIMIT_MESSAGE);
  if (code === 'TASK_ARCHIVED' || code === 'BOARD_ARCHIVED') {
    return t('taskAiFix.theTaskOrBoardIs');
  }
  if (code === 'CHECKLIST_TITLE_REQUIRED' || code === 'CHECKLIST_TITLE_TOO_LONG' || code === 'VALIDATION_FAILED') {
    return t('taskAiFix.checklistItemsMustBe1');
  }
  if (code === 'RATE_LIMIT_EXCEEDED') {
    return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  return t('taskAiFix.couldNotCreateThisChecklist');
}
