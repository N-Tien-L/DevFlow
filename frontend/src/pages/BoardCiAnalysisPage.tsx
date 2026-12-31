import { InlineCode } from '../components/common/InlineCode';
import { useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { Link, Navigate, useParams, useSearchParams } from 'react-router-dom';
import clsx from 'clsx';
import { getBoard } from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { CiAnalysisSettingsForm } from '../components/ciAnalysis/CiAnalysisSettingsForm';
import { useCiAnalysisSettings } from '../components/ciAnalysis/useCiAnalysisSettings';
import { NAMED_TASKS, useFailureGroups, type GroupState } from '../components/ciAnalysis/useFailureGroups';
import { AlertCircleIcon, ChevronRightIcon, LockIcon, RefreshIcon, SettingsIcon, XIcon } from '../components/common/Icons';
import { EmptyStatePanel, LoadingSpinner } from '../components/common/UiPrimitives';
import { useBoardShell } from '../components/layout/useBoardShell';
import { WorkspaceListContext } from '../components/layout/workspaceList';
import { isDenied, useLoaded } from '../hooks/useLoaded';
import { currentLocale, useI18n, type MessageKey } from '../i18n/I18nProvider';
import type { CiAnalysisStateItem } from '../types/ai';
import type { CiFailureGroup } from '../types/gitci';
import { formatRelativeTime } from '../utils/formatRelativeTime';

export default function BoardCiAnalysisPage() {
  const { boardId = '' } = useParams();
  const [searchParams] = useSearchParams();
  const taskId = searchParams.get('task');
  // The old address of a detail page leads to the task.
  if (taskId) return <Navigate replace to={taskHref(boardId, taskId)} />;
  return <CiFailures key={boardId} boardId={boardId} />;
}

const taskHref = (boardId: string, taskId: string) => `/boards/${boardId}?task=${encodeURIComponent(taskId)}&tab=ai`;

const FILTERS: [GroupState, MessageKey, MessageKey][] = [
  ['FAILING', 'ciFailures.failing', 'ciFailures.emptyFailing'],
  ['FIXED', 'ciFailures.fixed', 'ciFailures.emptyFixed'],
];

function CiFailures({ boardId }: { boardId: string }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const listWorkspaces = useContext(WorkspaceListContext);
  const [searchParams, setSearchParams] = useSearchParams();
  const filter: GroupState = searchParams.get('state') === 'fixed' ? 'FIXED' : 'FAILING';

  const loadBoard = useCallback((signal: AbortSignal) => getBoard(request, boardId, signal), [boardId, request]);
  const board = useLoaded(loadBoard, true);
  useBoardShell(request, board.data);
  const workspaceId = board.data?.workspaceId ?? '';
  const loadRole = useCallback(async (signal: AbortSignal) => {
    const role = (await listWorkspaces(request, signal)).find((workspace) => workspace.id === workspaceId)?.role;
    return role === 'OWNER' || role === 'ADMIN';
  }, [listWorkspaces, request, workspaceId]);
  const canManage = useLoaded(loadRole, workspaceId !== '').data === true;
  const groups = useFailureGroups(workspaceId, boardId);
  const list = groups.lists[filter];
  const denied = isDenied(board.error) || isDenied(list.error);

  if (denied || !board.data) {
    return (
      <main className="mx-auto w-full max-w-5xl px-3 py-5 sm:px-6 sm:py-7">
        {denied || board.error ? (
          <EmptyStatePanel
            icon={denied ? <LockIcon className="size-6" /> : <AlertCircleIcon className="size-6" />}
            title={t(denied ? 'ciFailures.noAccessTitle' : 'ciFailures.boardFailedTitle')}
            description={t(denied ? 'ciFailures.noAccess' : 'ciFailures.boardFailed')}
            actions={denied
              ? <Link to="/boards" className="df-tool df-tool-primary">{t('ciFailures.toBoards')}</Link>
              : <button type="button" className="df-tool df-tool-primary" onClick={board.reload}>{t('common.retry')}</button>}
          />
        ) : <Loading text={t('ciFailures.loading')} />}
      </main>
    );
  }

  const count = (state: GroupState) => {
    const { loaded, items, hasMore } = groups.lists[state];
    return loaded ? ` (${items.length}${hasMore ? '+' : ''})` : '';
  };
  const select = (state: GroupState) => setSearchParams(state === 'FIXED' ? { state: 'fixed' } : {}, { replace: true });

  return (
    <main className="mx-auto w-full min-w-0 max-w-5xl px-3 py-5 text-[var(--df-ink)] sm:px-6 sm:py-7 lg:pb-20">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-bold">{t('subnav.ci-analysis')}</h1>
        <div className="flex flex-wrap items-center gap-2">
          <button type="button" className="df-tool" aria-label={t('ciFailures.refresh')} title={t('ciFailures.refresh')} onClick={groups.reload}>
            <RefreshIcon className="size-3.5" />
          </button>
          <AnalysisSetting workspaceId={workspaceId} />
        </div>
      </div>

      <div className="mt-5 flex gap-5 border-b border-[var(--df-border)]">
        {FILTERS.map(([state, label]) => (
          <button key={state} type="button" aria-pressed={filter === state} onClick={() => select(state)}
            className={clsx(
              '-mb-px min-h-10 border-b-2 text-sm font-semibold focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11',
              filter === state ? 'border-[var(--df-brand)] text-[var(--df-ink)]' : 'border-transparent text-[var(--df-ink-muted)]',
            )}>
            {t(label)}{count(state)}
          </button>
        ))}
      </div>

      <div className="mt-5 space-y-3">
        {groups.statesFailed && (
          <p role="alert" className="flex flex-wrap items-center gap-2 text-sm text-rose-700">
            {t('ciFailures.statesFailed')}
            <button type="button" className="df-tool" onClick={groups.retryStates}>{t('common.retry')}</button>
          </p>
        )}
        {list.error != null && (
          <p role="alert" className="flex flex-wrap items-center gap-2 text-sm text-rose-700">
            {t('ciFailures.loadFailed')}
            <button type="button" className="df-tool" onClick={() => void groups.load(filter, list.loaded && list.hasMore ? list.page + 1 : 0)}>
              {t('common.retry')}
            </button>
          </p>
        )}
        {!list.loaded && list.loading && <Loading text={t('ciFailures.loading')} />}
        {list.loaded && list.repositoryCount === 0 ? (
          <p className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 text-sm">
            {t('ciFailures.noRepository')}{' '}
            {canManage && (
              <Link className="font-semibold text-[var(--df-brand)] underline" to={`/workspaces/${workspaceId}/repositories`}>
                {t('ciFailures.connectRepository')}
              </Link>
            )}
          </p>
        ) : list.loaded && list.items.length === 0 ? (
          <p className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 text-sm">
            {t(FILTERS.find(([state]) => state === filter)![2])}
          </p>
        ) : list.items.length > 0 && (
          <ul aria-live="polite" className="divide-y divide-[var(--df-border)] overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]">
            {list.items.map((item) => (
              <FailureRow key={item.failureId} item={item} boardId={boardId} keys={groups.keys} readKeys={groups.readKeys} ai={groups.states.get(item.pipelineId)} />
            ))}
          </ul>
        )}
        {list.hasMore && list.error == null && (
          <button type="button" className="df-tool" disabled={list.loading} onClick={() => void groups.load(filter, list.page + 1)}>
            {list.loading && <LoadingSpinner className="size-3.5" />}{t('ciFailures.loadMore')}
          </button>
        )}
      </div>
    </main>
  );
}

function Loading({ text }: { text: string }) {
  return (
    <p role="status" className="flex items-center justify-center gap-2 py-10 text-sm text-[var(--df-ink-muted)]">
      <LoadingSpinner className="size-4 text-[var(--df-brand)]" />{text}
    </p>
  );
}

/** `undefined` while the states are read, `null` when they cannot be. */
function stateOf(item: CiFailureGroup, ai: CiAnalysisStateItem | null | undefined): [MessageKey, string] | null {
  if (item.hasTeamFix || ai?.state === 'TEAM_FIX') return ['ciFailures.teamFix', 'bg-emerald-50 text-emerald-700'];
  if (ai === undefined) return null;
  if (ai === null) return ['ciFailures.unknown', 'bg-[var(--df-surface-subtle)] text-[var(--df-ink-muted)]'];
  if (ai.state === 'READY') return ['ciFailures.analysed', 'bg-[var(--df-tint)] text-[var(--df-on-tint)]'];
  return ['ciFailures.summaryOnly', 'bg-[var(--df-surface-subtle)] text-[var(--df-ink-secondary)]'];
}

const rowClass = 'flex w-full flex-wrap items-center gap-x-4 gap-y-2 px-4 py-4 text-left hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-[var(--df-brand)] sm:flex-nowrap sm:px-5';

function FailureRow({ item, boardId, keys, readKeys, ai }: {
  item: CiFailureGroup;
  boardId: string;
  keys: ReadonlyMap<string, string>;
  readKeys(taskIds: string[]): Promise<void>;
  ai: CiAnalysisStateItem | null | undefined;
}) {
  const { t } = useI18n();
  const [expanded, setExpanded] = useState(false);
  const locale = currentLocale();
  const ago = formatRelativeTime(item.latestAt, new Date(), locale === 'en' ? 'en' : 'vi');
  const state = stateOf(item, ai);
  const names = item.taskIds.map((id) => keys.get(id) ?? t('ciFailures.task'));
  const hidden = names.length - NAMED_TASKS;
  const affected = names.slice(0, NAMED_TASKS).join(', ');
  const single = item.taskIds.length === 1 ? item.taskIds[0] : null;

  const content = (
    <>
      <span className="block w-full min-w-0 space-y-0.5 sm:w-auto sm:flex-1">
        <span className="block font-bold wrap-anywhere">{item.label}</span>
        <span className="block font-mono text-xs wrap-anywhere text-[var(--df-ink-muted)]">
          {item.repositoryName}{item.branch ? ` · ${item.branch}` : ''}
        </span>
        <span className="block text-sm text-[var(--df-ink-secondary)]">
          {names.length ? t(hidden > 0 ? 'ciFailures.affectsMore' : 'ciFailures.affects', { tasks: affected, count: hidden }) : t('ciFailures.noTask')}
        </span>
      </span>
      <span className="block shrink-0 sm:w-44">
        {state && <span className={clsx('inline-block rounded-md px-2 py-0.5 text-xs font-semibold', state[1])}>{t(state[0])}</span>}
        <span className="mt-1 block text-xs text-[var(--df-ink-muted)]">
          {t('ciFailures.times', { count: item.count, when: ago.charAt(0).toLocaleLowerCase(locale) + ago.slice(1) })}
        </span>
      </span>
      <ChevronRightIcon className={clsx('ml-auto size-4 shrink-0 text-[var(--df-ink-muted)] transition-transform', expanded && 'rotate-90')} />
    </>
  );

  let extra: ReactNode = null;
  if (expanded) {
    extra = (
      <div className="space-y-2 border-t border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-4 py-3 text-sm sm:px-5">
        {item.taskIds.length > 1 ? (
          <>
            <p className="font-semibold">{t('ciFailures.chooseTask')}</p>
            <ul className="flex flex-wrap gap-2">
              {item.taskIds.map((id, index) => (
                <li key={id}><Link className="df-tool" to={taskHref(boardId, id)}>{names[index]}</Link></li>
              ))}
            </ul>
          </>
        ) : (
          <>
            <p className="whitespace-pre-wrap break-words"><InlineCode text={ai?.summaryMarkdown ?? t('ciFailures.noSummary')} /></p>
            {item.runUrl && (
              <a className="inline-block font-semibold text-[var(--df-brand)] underline" href={item.runUrl} target="_blank" rel="noopener noreferrer">
                {t('ciFailures.openRun')}
              </a>
            )}
          </>
        )}
      </div>
    );
  }

  return (
    <li>
      {single
        ? <Link className={rowClass} to={taskHref(boardId, single)}>{content}</Link>
        : <button type="button" className={rowClass} aria-expanded={expanded} onClick={() => { if (!expanded) void readKeys(item.taskIds); setExpanded(!expanded); }}>{content}</button>}
      {extra}
    </li>
  );
}

/** Whether failures are analysed by themselves. Owners and admins open the settings from here. */
function AnalysisSetting({ workspaceId }: { workspaceId: string }) {
  const { t } = useI18n();
  const settings = useCiAnalysisSettings(workspaceId);
  const [open, setOpen] = useState(false);
  const dialogRef = useRef<HTMLDialogElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const data = settings.data;

  useEffect(() => {
    const dialog = dialogRef.current;
    if (open && dialog && !dialog.open) {
      if (dialog.showModal) dialog.showModal();
      else dialog.setAttribute('open', '');
    }
  }, [open]);

  const close = () => {
    setOpen(false);
    requestAnimationFrame(() => triggerRef.current?.focus());
  };

  if (!data) {
    return settings.error ? (
      <button type="button" className="df-tool" onClick={settings.reload}><RefreshIcon className="size-3.5" />{t('ciSettings.loadFailed')}</button>
    ) : null;
  }
  const label = t(data.available && data.enabled ? 'ciFailures.autoOn' : 'ciFailures.autoOff');
  if (!data.canEdit) return <p className="text-sm font-semibold text-[var(--df-ink-secondary)]">{label}</p>;
  return (
    <>
      <button ref={triggerRef} type="button" className="df-tool !min-h-9 !px-3 !text-sm font-semibold" aria-haspopup="dialog" onClick={() => setOpen(true)}>
        <SettingsIcon className="size-4" />{label}
      </button>
      {open && (
        <dialog ref={dialogRef} aria-labelledby="ci-settings-title" onCancel={(event) => { event.preventDefault(); close(); }}
          className="devflow-dialog m-auto w-[min(420px,calc(100vw-24px))] rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 text-[var(--df-ink)] shadow-xl">
          <div className="mb-4 flex items-center justify-between gap-3">
            <h2 id="ci-settings-title" className="text-lg font-bold">{t('ciSettings.title')}</h2>
            <button type="button" className="df-tool" aria-label={t('common.close')} onClick={close}><XIcon className="size-4" /></button>
          </div>
          <CiAnalysisSettingsForm workspaceId={workspaceId} settings={data}
            onSaved={(next) => settings.setState({ data: next, error: null, loading: false })} />
        </dialog>
      )}
    </>
  );
}
