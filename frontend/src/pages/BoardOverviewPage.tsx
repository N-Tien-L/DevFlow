import clsx from 'clsx';
import { useRef, useState } from 'react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { useAuth } from '../auth/AuthProvider';
import { AlertCircleIcon, ArchiveIcon, WifiOffIcon } from '../components/common/Icons';
import { EmptyStatePanel } from '../components/common/UiPrimitives';
import { useBoardShell } from '../components/layout/useBoardShell';
import {
  ActivityCard, AssignmentsCard, CiFailureBar, LoadError, MyWorkCard, OUTLINE_BUTTON, ProgressCard, TeamWorkCard, type CardState,
} from '../components/overview/OverviewCards';
import type { OverviewFilter } from '../components/overview/overviewData';
import { useOverview, type Resource } from '../components/overview/useOverview';
import { useI18n, type MessageKey } from '../i18n/I18nProvider';
import { ApiError } from '../types/board';

const WRAPPER = 'mx-auto w-full min-w-0 max-w-7xl px-3 py-5 text-[var(--df-ink)] sm:px-6 lg:pb-20';

function cardState(errorText: MessageKey, ...parts: Resource<unknown>[]): CardState {
  const failed = parts.filter((part) => part.error);
  return {
    errorText,
    loading: parts.some((part) => part.loading),
    error: failed[0]?.error ?? null,
    onRetry: () => failed.forEach((part) => part.reload()),
  };
}

export default function BoardOverviewPage() {
  const { boardId = '' } = useParams();
  return <Overview key={boardId} boardId={boardId} />;
}

function Overview({ boardId }: { boardId: string }) {
  const { t, locale } = useI18n();
  const { user, request, sessionGeneration } = useAuth();
  const { board, backlog, sprints, activity, members, tasks, git, online } = useOverview(request, boardId, sessionGeneration);
  const [search, setSearch] = useSearchParams();
  const lead = search.get('view') === 'lead';
  const [filter, setFilter] = useState<OverviewFilter>(null);
  const work = useRef<HTMLDivElement>(null);

  const denied = board.error instanceof ApiError && (board.error.status === 403 || board.error.status === 404);
  useBoardShell(request, denied ? null : board.data);

  if (denied) {
    return (
      <main className={WRAPPER}>
        <EmptyStatePanel
          icon={<AlertCircleIcon className="size-6" />}
          title={t('overview.noAccess')}
          description={t('overview.noAccessHint')}
          actions={<Link to="/boards" className={OUTLINE_BUTTON}>{t('overview.toBoards')}</Link>}
        />
      </main>
    );
  }

  const sprint = sprints.data?.find((item) => item.status === 'ACTIVE') ?? null;
  // The progress, the people and the team list count the same tasks, so their numbers agree.
  const scopeTasks = sprint ? sprint.tasks : tasks;
  const scopeState = sprint || !sprints.data
    ? cardState('overview.errSprint', sprints)
    : cardState('overview.errTasks', backlog, sprints);
  const boardState = cardState('overview.errTasks', backlog, sprints);

  const switchView = (next: boolean) => {
    setFilter(null);
    setSearch(next ? { view: 'lead' } : {}, { replace: true });
  };
  const choose = (next: NonNullable<OverviewFilter>) => {
    setFilter((current) => (JSON.stringify(current) === JSON.stringify(next) ? null : next));
    requestAnimationFrame(() => {
      const element = work.current;
      if (!element) return;
      const { top } = element.getBoundingClientRect();
      if (top < 0 || top > window.innerHeight * 0.75) element.scrollIntoView({ block: 'start' });
      element.focus({ preventScroll: true });
    });
  };

  const myWork = <MyWorkCard boardId={boardId} tasks={tasks} userId={user?.id ?? ''} state={boardState} />;
  const progress = <ProgressCard boardId={boardId} sprint={sprint} tasks={scopeTasks} filter={filter} onChoose={choose} state={scopeState} />;
  const people = (
    <AssignmentsCard
      tasks={scopeTasks}
      sprint={sprint !== null}
      members={members.data}
      membersError={members.loading ? null : members.error}
      onRetryMembers={members.reload}
      filter={filter}
      onChoose={choose}
      state={scopeState}
    />
  );
  const events = (
    <ActivityCard boardId={boardId} items={activity.data?.items ?? null} members={members.data} state={cardState('overview.errActivity', activity)} />
  );
  // Without the tasks there is nothing to ask the CI status for, and no bar would read as "nothing failed".
  const ciUnknown = tasks ? Boolean(git.error) && !git.loading : Boolean(boardState.error) && !boardState.loading;
  const ci = ciUnknown
    ? <LoadError card="CI" message={t('overview.errCi')} error={null} onRetry={tasks ? git.reload : boardState.onRetry} />
    : tasks && <CiFailureBar boardId={boardId} tasks={tasks} summaries={git.summaries} />;
  const list = (
    <div ref={work} tabIndex={-1} className="min-w-0 rounded-xl focus-visible:outline-2 focus-visible:outline-[var(--df-brand)]">
      {!lead && !filter ? myWork : (
        <TeamWorkCard
          boardId={boardId}
          tasks={scopeTasks}
          sprint={sprint !== null}
          members={members.data}
          filter={filter}
          onClear={() => setFilter(null)}
          state={scopeState}
        />
      )}
    </div>
  );

  return (
    <main className={WRAPPER}>
      <Link to="/my-tasks" className={clsx(OUTLINE_BUTTON, 'mb-3')}>{t('overview.openMyTasks')}</Link>
      <div className="@container min-w-0 space-y-4">
        <header className="flex flex-wrap items-center justify-between gap-3">
          <div className="min-w-0">
            <p className="flex flex-wrap items-center gap-x-1 text-xs font-medium text-[var(--df-ink-muted)]">
              <span className="wrap-anywhere">
                {[board.data?.name, sprint?.name, new Date().toLocaleDateString(locale, { day: '2-digit', month: '2-digit', year: 'numeric' })].filter(Boolean).join(' · ')}
              </span>
              {board.data?.archived && (
                <span className="ml-1 inline-flex items-center gap-1 rounded-md bg-[var(--df-surface-subtle)] px-1.5 py-0.5 font-semibold">
                  <ArchiveIcon className="size-3" />{t('common.archivedReadOnly')}
                </span>
              )}
            </p>
            <h1 className="mt-1 text-2xl font-bold tracking-tight">{t('overview.title')}</h1>
          </div>
          <div role="group" aria-label={t('overview.viewLabel')} className="flex rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-1">
            {[false, true].map((value) => (
              <button
                key={String(value)}
                type="button"
                aria-pressed={lead === value}
                onClick={() => { if (lead !== value) switchView(value); }}
                className={clsx(
                  'min-h-7 rounded-md border px-2.5 text-[13px] font-medium focus-visible:outline-2 focus-visible:outline-[var(--df-brand)]',
                  lead === value ? 'border-[var(--df-border)] bg-[var(--df-surface)] shadow-xs' : 'border-transparent hover:bg-[var(--df-surface)]',
                )}
              >
                {t(value ? 'overview.lead' : 'overview.developer')}
              </button>
            ))}
          </div>
        </header>
        {!online && (
          <p role="status" className="flex items-center gap-2 rounded-lg border border-dashed border-[var(--df-input)] px-3 py-2 text-sm text-[var(--df-ink-muted)]">
            <WifiOffIcon className="size-4 shrink-0" />{t('overview.offline')}
          </p>
        )}
        {Boolean(board.error) && !board.loading && (
          <LoadError card={t('subnav.overview')} message={t('overview.errBoard')} error={board.error} stale={board.data !== null} onRetry={board.reload} />
        )}
        {lead ? progress : ci}
        <div className="grid min-w-0 items-start gap-4 @min-[46rem]:grid-cols-[minmax(0,1.35fr)_minmax(0,1fr)]">
          <div className="grid min-w-0 gap-4">
            {lead && ci}
            {list}
            {lead ? (
              <details className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 shadow-xs">
                <summary className="cursor-pointer text-sm font-semibold">{t('overview.myWork')}</summary>
                <div className="mt-3">{myWork}</div>
              </details>
            ) : <div className="hidden @min-[46rem]:block">{events}</div>}
          </div>
          <div className="grid min-w-0 gap-4">
            {lead ? people : progress}
            <div className={lead ? undefined : '@min-[46rem]:hidden'}>{events}</div>
            {!lead && people}
          </div>
        </div>
      </div>
    </main>
  );
}
