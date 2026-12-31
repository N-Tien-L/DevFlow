import { useEffect, useRef, useState, type ReactNode } from 'react';
import clsx from 'clsx';
import { deleteCiTeamFix, dismissCiFixPrompt, fetchCiTeamFix } from '../../../api/gitciApi';
import { problemCode } from '../../../api/problemDetail';
import { useAuth } from '../../../auth/AuthProvider';
import { useI18n, currentLocale } from '../../../i18n/I18nProvider';
import type { MessageKey } from '../../../i18n/messages.vi';
import { useAssistantStore } from '../../../stores/assistantStore';
import type { AssistantAction, CiAnalysis } from '../../../types/ai';
import type { TaskDetail, TaskListItem, WorkspaceMember } from '../../../types/board';
import type { CiFix, TaskCiStatus } from '../../../types/gitci';
import { formatRelativeTime } from '../../../utils/formatRelativeTime';
import { AlertCircleIcon, AlertTriangleIcon, CheckIcon, HistoryIcon, RefreshIcon, SparklesIcon } from '../../common/Icons';
import { InlineCode } from '../../common/InlineCode';
import { LoadingSpinner } from '../../common/UiPrimitives';
import { buildMcpCommand, copyText, formatRemediationMarkdown } from '../aiFixCommand';
import { menuItemClass, MoreMenu } from './MoreMenu';
import { useCiAnalysis } from './useCiAnalysis';
import type { TaskCiStatusState } from './useTaskCiStatus';

const primary = 'df-tool df-tool-primary !min-h-9 !px-3.5 !text-sm font-semibold';
const secondary = 'df-tool !min-h-9 !px-3.5 !text-sm font-semibold';
const quiet = 'min-h-9 rounded-md px-3 text-sm font-semibold text-[var(--df-ink-muted)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-50 pointer-coarse:min-h-11';
const note = 'text-xs text-[var(--df-ink-muted)]';
const mono = 'font-mono text-sm wrap-anywhere text-[var(--df-ink-secondary)]';

const SKIP_REASONS: Record<string, MessageKey> = {
  NO_TASK: 'taskAi.skippedNoTask',
  SUPERSEDED: 'taskAi.skippedSuperseded',
  OFF: 'taskAi.skippedOff',
  LIMIT: 'taskAi.skippedLimit',
};

const CONFIDENCE: Record<string, MessageKey> = { LOW: 'taskAiFix.low', MEDIUM: 'taskAiFix.medium', HIGH: 'taskAiFix.high' };

interface Props {
  task: TaskDetail;
  ci: TaskCiStatusState;
  canEdit: boolean;
  refreshVersion: number;
  membersById: ReadonlyMap<string, WorkspaceMember>;
  boardTasks: Array<Pick<TaskListItem, 'id' | 'taskKey'>>;
  onSelectTask?(taskId: string): void;
}

/** What failed, why, and what to do. Reading it never calls the model. */
export function TaskAiTab(props: Props) {
  const { t } = useI18n();
  const { task, ci } = props;
  const openWithContext = useAssistantStore((state) => state.openWithContext);
  const discuss = (initialAction?: AssistantAction) => openWithContext({
    taskId: task.id, taskKey: task.taskKey, title: task.title, workspaceId: task.workspaceId, projectId: task.boardId,
    ...(initialAction ? { initialAction } : {}),
  });

  const retryStatus = ci.failed && (
    <Problem text={t('taskAi.ciUnavailable')} retry={ci.reload} retryLabel={t('common.reload')} />
  );
  if (!ci.data) {
    return retryStatus || <Waiting text={t('taskAi.loading')} />;
  }
  return (
    <div className="space-y-3">
      {retryStatus}
      {ci.data.state === 'NONE' ? (
        <>
          <p className="text-sm text-[var(--df-ink-secondary)]">{t('taskAi.noFailure')}</p>
          <button type="button" className={primary} onClick={() => discuss()}>
            <SparklesIcon className="size-4" />{t('taskAi.discuss')}
          </button>
        </>
      ) : <Failure {...props} status={ci.data} discuss={discuss} />}
    </div>
  );
}

function Waiting({ text }: { text: string }) {
  return (
    <p role="status" className="flex items-center gap-2 text-sm text-[var(--df-ink-secondary)]">
      <LoadingSpinner className="size-4" />{text}
    </p>
  );
}

function Problem({ text, retry, retryLabel }: { text: string; retry?(): void; retryLabel?: string }) {
  return (
    <div role="alert" className="flex flex-wrap items-center gap-2 text-sm text-rose-700">
      <AlertCircleIcon className="size-4 shrink-0" />
      <span>{text}</span>
      {retry && <button type="button" className="df-tool" onClick={retry}><RefreshIcon className="size-3.5" />{retryLabel}</button>}
    </div>
  );
}

function Failure({ task, status, canEdit, refreshVersion, membersById, boardTasks, onSelectTask, ci, discuss }:
  Props & { status: TaskCiStatus; discuss(initialAction?: AssistantAction): void }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const fixed = status.state === 'FIXED';
  const ciKey = `${status.state}:${status.pipelineId}:${refreshVersion}`;
  const { analysis, error, asking, askError, waitSeconds, stalled, reload, ask } = useCiAnalysis(task.id, true, ciKey);
  // The two are read one after the other, so a new failure can come in between.
  const changed = Boolean(analysis?.pipelineId && status.pipelineId && analysis.pipelineId !== status.pipelineId);
  const [reviewing, setReviewing] = useState(false);
  const [dismissed, setDismissed] = useState<string | null>(null);
  const [dismissing, setDismissing] = useState(false);
  const [dismissFailed, setDismissFailed] = useState(false);
  const [wrong, setWrong] = useState(false);
  const [copied, setCopied] = useState(false);
  const [manual, setManual] = useState<string | null>(null);

  // A fix saved in the assistant, which stays open beside the task, ends the question.
  const savedFixes = useAssistantStore((state) => state.savedFixes);
  const seenFixes = useRef(savedFixes);
  useEffect(() => {
    if (seenFixes.current !== savedFixes) { ci.reload(); reload(); }
    seenFixes.current = savedFixes;
  }, [savedFixes, ci, reload]);

  const locale = currentLocale();
  // It stands in the middle of a sentence.
  const ago = (value: string | null) => {
    const text = formatRelativeTime(value, new Date(), locale === 'en' ? 'en' : 'vi');
    return text.charAt(0).toLocaleLowerCase(locale) + text.slice(1);
  };
  const fixedRun = status.fixedRunUrl?.match(/\/actions\/runs\/(\d+)/)?.[1];
  const askDisabled = !canEdit || asking || waitSeconds > 0;
  const askLabel = waitSeconds > 0 ? t('aiBoardDraft.tryAgainInSeconds', { remaining: waitSeconds }) : null;

  const copy = async (text: string) => {
    setCopied(false);
    setManual(null);
    const result = await copyText(text);
    if (result.status === 'copied') setCopied(true);
    else setManual(result.text);
  };

  const dismiss = async () => {
    if (!status.failureId || dismissing) return;
    setDismissing(true);
    setDismissFailed(false);
    try {
      await dismissCiFixPrompt(request, task.workspaceId, status.failureId);
      setDismissed(status.failureId);
      ci.reload();
    } catch {
      setDismissFailed(true);
    } finally {
      setDismissing(false);
    }
  };

  const content = analysis?.analysis ?? null;
  const menu = (
    <MoreMenu label={t('taskAi.moreActions')} testId="task-ai-menu">
      {(close) => (
        <>
          <button type="button" className={menuItemClass} disabled={askDisabled}
            onClick={() => { close(); void ask(); }}>{askLabel ?? t('taskAi.analyseAgain')}</button>
          {content && (
            <button type="button" className={menuItemClass}
              onClick={() => { close(); void copy(formatRemediationMarkdown({ ...content, workspaceId: task.workspaceId, taskId: task.id, pipelineId: analysis!.pipelineId ?? '', providerRunId: null, runAttempt: null }, t)); }}>
              {t('taskAi.copySuggestion')}
            </button>
          )}
          <button type="button" className={menuItemClass}
            onClick={() => { close(); void copy(buildMcpCommand(task.workspaceId, task.id)); }}>{t('taskAi.sendElsewhere')}</button>
        </>
      )}
    </MoreMenu>
  );

  const body: ReactNode = analysis && changed ? (
    <Problem text={t('taskAi.failureChanged')} retry={() => { ci.reload(); reload(); }} retryLabel={t('common.reload')} />
  ) : !analysis ? (
    error ? <Problem text={t('taskAi.analysisUnavailable')} retry={reload} retryLabel={t('common.reload')} />
      : <Waiting text={t('taskAi.loading')} />
  ) : (
    <AnalysisBody workspaceId={task.workspaceId} canEdit={canEdit} analysis={analysis} status={status} membersById={membersById} boardTasks={boardTasks}
      currentTaskId={task.id} onSelectTask={onSelectTask} ago={ago} />
  );

  const state = analysis?.state;
  const pending = state === 'WAITING' || state === 'RUNNING';
  const canAsk = state === 'NONE' || state === 'SKIPPED' || state === 'FAILED';

  return (
    <>
      {fixed ? (
        <p className="flex flex-wrap items-center gap-x-2 gap-y-1">
          <span className="inline-flex items-center gap-1.5 font-semibold text-emerald-700"><CheckIcon className="size-4" />{t('taskAi.recovered')}</span>
          <span className="text-sm text-[var(--df-ink-muted)]">
            {status.fixedRunUrl ? (
              <a href={status.fixedRunUrl} target="_blank" rel="noopener noreferrer" className="hover:underline">
                {fixedRun ? t('taskAi.greenAtRun', { run: fixedRun }) : t('taskAi.green')}
              </a>
            ) : t('taskAi.green')}
            {status.fixedAt && `, ${ago(status.fixedAt)}`}
          </span>
        </p>
      ) : (
        <p className="flex flex-wrap items-center gap-x-2 gap-y-1">
          <span className="inline-flex items-center gap-1.5 text-sm font-semibold text-rose-700"><AlertTriangleIcon className="size-4" />{t('taskAi.failing')}</span>
          <span className="text-sm text-[var(--df-ink-muted)]">
            {status.runId && (status.runUrl
              ? <a href={status.runUrl} target="_blank" rel="noopener noreferrer" className="hover:underline">{t('taskAi.run', { run: status.runId })}</a>
              : t('taskAi.run', { run: status.runId }))}
            {status.failedAt && `${status.runId ? ', ' : ''}${ago(status.failedAt)}`}
          </span>
        </p>
      )}

      {fixed && status.askToSave && dismissed !== status.failureId && (
        <section aria-labelledby="task-ai-save-title" className="space-y-2 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
          <h3 id="task-ai-save-title" className="text-base font-semibold">{t('taskAi.saveQuestion')}</h3>
          <p className="text-sm text-[var(--df-ink-muted)]">{t('taskAi.saveHint')}</p>
          {dismissFailed && <Problem text={t('taskAi.skipFailed')} />}
          <div className="flex flex-wrap items-center gap-2 pt-1">
            <button type="button" className={primary} disabled={!canEdit} onClick={() => discuss('DRAFT_FIX')}>{t('taskAi.saveFix')}</button>
            <button type="button" className={quiet} disabled={!canEdit || dismissing} onClick={() => void dismiss()}>{t('taskAi.skip')}</button>
          </div>
        </section>
      )}

      {fixed && (
        <button type="button" className={secondary} aria-expanded={reviewing} onClick={() => setReviewing((value) => !value)}>
          <HistoryIcon className="size-4" />{t(reviewing ? 'taskAi.hideAnalysis' : 'taskAi.showAnalysis')}
        </button>
      )}

      <div hidden={fixed && !reviewing} className="space-y-3">
        {body}
        {pending && (stalled
          ? <Problem text={t('taskAi.stillWorking')} retry={reload} retryLabel={t('common.reload')} />
          : <Waiting text={t('taskAi.analysing')} />)}
        {analysis && error && <Problem text={t('taskAi.analysisUnavailable')} retry={reload} retryLabel={t('common.reload')} />}
        {analysis?.lastAttemptFailed && !pending && <Problem text={t('taskAi.lastAttemptFailed')} />}
        {askError != null && (
          <Problem text={t(problemCode(askError) === 'AI_RATE_LIMITED' ? 'taskAi.rateLimited' : 'taskAi.askFailed')} />
        )}

        {!fixed && analysis && !changed && (
          <div className="flex flex-wrap items-center gap-2 pt-1">
            <button type="button" className={primary} onClick={() => discuss()}>
              <SparklesIcon className="size-4" />{t('taskAi.discuss')}
            </button>
            {state === 'TEAM_FIX' && (
              <button type="button" className={secondary} disabled={askDisabled} onClick={() => void ask()}>
                <RefreshIcon className="size-4" />{askLabel ?? t('taskAi.newAnalysis')}
              </button>
            )}
            {canAsk && (
              <button type="button" className={secondary} disabled={askDisabled} onClick={() => void ask()}>
                <RefreshIcon className="size-4" />{askLabel ?? t(state === 'FAILED' ? 'taskAi.tryAgain' : 'taskAi.analyse')}
              </button>
            )}
            {content && <button type="button" className={quiet} onClick={() => setWrong(true)}>{t('taskAi.notRight')}</button>}
            <span className="ml-auto">{menu}</span>
          </div>
        )}
        {fixed && !changed && <div className="flex justify-end">{menu}</div>}
        {wrong && <p role="status" className="text-sm text-[var(--df-ink-secondary)]">{t('taskAi.notRightHint')}</p>}
        {copied && <p role="status" className={note}>{t('taskAi.copied')}</p>}
        {manual !== null && (
          <label className="block text-xs text-[var(--df-ink-secondary)]">
            {t('taskAi.copyByHand')}
            <textarea readOnly data-testid="task-ai-manual-copy" rows={Math.min(8, manual.split('\n').length + 1)} value={manual}
              onFocus={(event) => event.target.select()} className="df-field mt-1 w-full !py-2 font-mono text-xs" />
          </label>
        )}
      </div>
    </>
  );
}

function AnalysisBody({ workspaceId, canEdit, analysis, status, membersById, boardTasks, currentTaskId, onSelectTask, ago }: {
  workspaceId: string;
  canEdit: boolean;
  analysis: CiAnalysis;
  status: TaskCiStatus;
  membersById: ReadonlyMap<string, WorkspaceMember>;
  boardTasks: Array<Pick<TaskListItem, 'id' | 'taskKey'>>;
  currentTaskId: string;
  onSelectTask?(taskId: string): void;
  ago(value: string | null): string;
}) {
  const { t } = useI18n();
  const label = status.label && <p className={mono}>{status.label}</p>;
  const summary = analysis.summaryMarkdown && (
    <p className="whitespace-pre-wrap break-words text-sm leading-6 text-[var(--df-ink-secondary)]"><InlineCode text={analysis.summaryMarkdown} /></p>
  );

  if (analysis.state === 'TEAM_FIX') {
    return (
      <>
        <div className="space-y-1">
          <h3 className="text-lg font-semibold">{t('taskAi.teamFixedBefore')}</h3>
          {label}
        </div>
        <TeamFix workspaceId={workspaceId} canEdit={canEdit} failureId={analysis.failureId ?? status.failureId} membersById={membersById} boardTasks={boardTasks}
          currentTaskId={currentTaskId} onSelectTask={onSelectTask} ago={ago} />
        <p className={note}>{t('taskAi.teamFixNote')}</p>
      </>
    );
  }

  const content = analysis.analysis;
  if (!content) {
    return (
      <>
        {label}
        {summary}
        {analysis.state === 'NONE' && <p className="text-sm text-[var(--df-ink-secondary)]">{t('taskAi.noAnalysis')}</p>}
        {analysis.state === 'SKIPPED' && (
          <p className="text-sm text-[var(--df-ink-secondary)]">{t(SKIP_REASONS[analysis.reason ?? ''] ?? 'taskAi.skippedOther')}</p>
        )}
        {analysis.state === 'FAILED' && <Problem text={t('taskAi.analysisFailed')} />}
      </>
    );
  }

  return (
    <>
      <div className="space-y-2">
        {status.label && <h3 className="break-words text-lg font-semibold">{status.label}</h3>}
        <p className="whitespace-pre-wrap break-words text-sm leading-6"><InlineCode text={content.summary} /></p>
      </div>
      {content.steps.length > 0 && (
        <div className="space-y-1">
          <p className="text-xs font-semibold text-[var(--df-ink-muted)]">{t('taskAi.suggestedSteps')}</p>
          <ol className="list-decimal space-y-1 pl-5 text-sm leading-6">
            {content.steps.map((step, index) => <li key={index} className="break-words"><InlineCode text={step} /></li>)}
          </ol>
        </div>
      )}
      {content.diff && (
        <details>
          <summary className="text-sm font-semibold">{t('taskAi.suggestedPatch')}</summary>
          <pre className="mt-1 max-w-full overflow-x-auto rounded-lg bg-[var(--df-surface-subtle)] p-3 font-mono text-xs">{content.diff}</pre>
        </details>
      )}
      {content.caveats.length > 0 && (
        <ul className={clsx(note, 'list-disc space-y-0.5 pl-4')}>
          {content.caveats.map((caveat, index) => <li key={index} className="break-words"><InlineCode text={caveat} /></li>)}
        </ul>
      )}
      <p className={note}>
        {t('taskAi.basedOn')} {t('taskAi.confidence', { level: t(CONFIDENCE[content.confidence]) })}
        {analysis.shared && ` ${t('taskAi.shared')}`}
      </p>
    </>
  );
}

function TeamFix({ workspaceId, canEdit, failureId, membersById, boardTasks, currentTaskId, onSelectTask, ago }: {
  workspaceId: string;
  canEdit: boolean;
  failureId: string | null;
  membersById: ReadonlyMap<string, WorkspaceMember>;
  boardTasks: Array<Pick<TaskListItem, 'id' | 'taskKey'>>;
  currentTaskId: string;
  onSelectTask?(taskId: string): void;
  ago(value: string | null): string;
}) {
  const { t } = useI18n();
  const { request, user } = useAuth();
  const [fix, setFix] = useState<CiFix | null>(null);
  const [failed, setFailed] = useState(false);
  const [gone, setGone] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [confirming, setConfirming] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [deleteError, setDeleteError] = useState<MessageKey | null>(null);

  useEffect(() => {
    if (!failureId) { setFailed(true); return undefined; }
    const controller = new AbortController();
    setFailed(false);
    fetchCiTeamFix(request, workspaceId, failureId, controller.signal).then((state) => {
      if (controller.signal.aborted) return;
      setFix(state.fix);
      setGone(!state.fix);
    }).catch(() => { if (!controller.signal.aborted) setFailed(true); });
    return () => controller.abort();
  }, [attempt, failureId, request, workspaceId]);

  if (failed) return <Problem text={t('taskAi.fixUnavailable')} retry={() => setAttempt((value) => value + 1)} retryLabel={t('common.reload')} />;
  if (gone) return <p role="status" className="text-sm text-[var(--df-ink-secondary)]">{t('taskAi.fixDeleted')}</p>;
  if (!fix) return <Waiting text={t('taskAi.loading')} />;

  const remove = async () => {
    if (deleting) return;
    setDeleting(true);
    setDeleteError(null);
    try {
      await deleteCiTeamFix(request, workspaceId, fix.failureId, fix.version);
      setGone(true);
    } catch (reason) {
      const changed = problemCode(reason) === 'CI_RESOLUTION_CHANGED';
      setDeleteError(changed ? 'taskAi.fixChanged' : 'taskAi.deleteFixFailed');
      setConfirming(false);
      if (changed) setAttempt((value) => value + 1);
    } finally {
      setDeleting(false);
    }
  };

  const author = fix.confirmedBy
    ? membersById.get(fix.confirmedBy)?.fullName
      ?? (fix.confirmedBy === user?.id ? user.fullName : t('boardList.member', { value: fix.confirmedBy.slice(0, 8) }))
    : t('taskAi.formerMember');
  const source = fix.source.taskId && fix.source.taskId !== currentTaskId ? fix.source.taskId : null;
  const sourceKey = boardTasks.find((task) => task.id === source)?.taskKey;

  return (
    <div className="space-y-2 rounded-xl bg-emerald-50 p-4">
      <p className="whitespace-pre-wrap break-words text-sm leading-6"><InlineCode text={fix.summary} /></p>
      {fix.cause && <p className="whitespace-pre-wrap break-words text-xs text-[var(--df-ink-secondary)]">{t('taskAi.cause', { cause: fix.cause })}</p>}
      {fix.reference && <p className="break-words text-xs text-[var(--df-ink-secondary)]">{t('taskAi.reference', { reference: fix.reference })}</p>}
      <p className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs font-semibold text-emerald-700">
        <span className="inline-flex items-center gap-1">
          {fix.verified && <CheckIcon className="size-3.5" />}
          {t(fix.verified ? 'taskAi.verified' : 'taskAi.notVerified')}
        </span>
        <span>{t('taskAi.savedBy', { name: author, when: ago(fix.confirmedAt) })}</span>
        {source && (onSelectTask ? (
          <button type="button" className="underline" onClick={() => onSelectTask(source)}>
            {sourceKey ? t('taskAi.fromTask', { key: sourceKey }) : t('taskAi.fromAnotherTask')}
          </button>
        ) : <span>{sourceKey ? t('taskAi.fromTask', { key: sourceKey }) : t('taskAi.fromAnotherTask')}</span>)}
      </p>
      {deleteError && <Problem text={t(deleteError)} />}
      {fix.canDelete && canEdit && (confirming ? (
        <div className="flex flex-wrap items-center gap-2 text-sm">
          <span>{t('taskAi.deleteFixQuestion')}</span>
          <button type="button" className="df-tool" autoFocus disabled={deleting} onClick={() => setConfirming(false)}>{t('common.cancel')}</button>
          <button type="button" className="df-tool font-semibold text-rose-700" disabled={deleting} onClick={() => void remove()}>{t('taskAi.deleteFix')}</button>
        </div>
      ) : (
        <button type="button" className="text-xs font-semibold text-[var(--df-ink-muted)] underline" onClick={() => setConfirming(true)}>{t('taskAi.deleteFix')}</button>
      ))}
    </div>
  );
}
