import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { listWorkspaces } from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { authErrorMessage } from '../auth/authErrorMessage';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SecondaryButton, linkClass } from '../components/auth/FormControls';
import {
  ArrowRightIcon,
  LayoutGridIcon,
  PlusIcon,
  RefreshIcon,
  SearchIcon,
} from '../components/common/Icons';
import { Avatar, EmptyStatePanel, RoleBadge } from '../components/common/UiPrimitives';
import type { WorkspaceSummary } from '../types/board';
import { isFeatureAvailable } from '../config/features';
import { translate } from '../i18n/translate';
import { useI18n } from '../i18n/I18nProvider';

type State =
  | { kind: 'loading' }
  | { kind: 'error'; message: string }
  | { kind: 'ready'; workspaces: WorkspaceSummary[] };

function workspaceBoardsPath(workspaceId: string) {
  return `/boards?workspace=${encodeURIComponent(workspaceId)}`;
}

export default function WorkspaceSelectionPage() {
  const { t } = useI18n();
  const { request, user } = useAuth();
  const [state, setState] = useState<State>({ kind: 'loading' });
  const [attempt, setAttempt] = useState(0);
  const [query, setQuery] = useState('');

  useEffect(() => {
    let active = true;
    listWorkspaces(request).then((workspaces) => {
      if (active) {
        setState({
          kind: 'ready',
          workspaces: [...workspaces].sort((left, right) => left.name.localeCompare(right.name, 'vi')),
        });
      }
    }).catch((reason: unknown) => {
      if (active) setState({ kind: 'error', message: authErrorMessage(reason, translate('wsSelect.loadFailed')) });
    });
    return () => { active = false; };
  }, [attempt, request]);

  const retry = useCallback(() => {
    setState({ kind: 'loading' });
    setAttempt((value) => value + 1);
  }, []);

  const filteredWorkspaces = useMemo(() => {
    if (state.kind !== 'ready') return [];
    const normalized = query.trim().toLocaleLowerCase();
    if (!normalized) return state.workspaces;
    return state.workspaces.filter((ws) =>
      ws.name.toLocaleLowerCase().includes(normalized) ||
      ws.slug.toLocaleLowerCase().includes(normalized),
    );
  }, [query, state]);

  return (
    <SettingsPage
      title={t('wsSelect.title')}
      description={user ? (
        <div className="mt-1 inline-flex max-w-full items-center gap-2 rounded-full border border-slate-200/80 bg-slate-50 px-2.5 py-1 text-xs text-slate-600 dark:border-slate-800 dark:bg-slate-950/70 dark:text-slate-300">
          <Avatar seed={user.id} name={user.fullName || user.email} avatarUrl={user.avatarUrl} size="xs" />
          <span className="truncate font-medium text-slate-800 dark:text-slate-100">{user.fullName || user.email}</span>
          {user.fullName && <span className="hidden truncate text-slate-500 sm:inline">· {user.email}</span>}
        </div>
      ) : undefined}
      action={(
        <Link
          to="/workspaces/new"
          className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-indigo-600 px-3.5 py-2 text-xs font-semibold text-white shadow-xs shadow-indigo-600/20 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 sm:text-sm"
        >
          <PlusIcon className="size-4" />
          <span>{t('wsCreate.submit')}</span>
        </Link>
      )}
    >
      {state.kind === 'loading' && (
        <div role="status" aria-label={t('wsSelect.loading')}>
          <ul className="grid grid-cols-1 gap-3 md:grid-cols-2 2xl:grid-cols-3" aria-hidden="true">
            {[0, 1, 2, 3].map((item) => (
              <li key={item} className="h-[88px] animate-pulse rounded-2xl border border-slate-200/80 bg-slate-100/80 motion-reduce:animate-none dark:border-slate-800 dark:bg-slate-800/70" />
            ))}
          </ul>
        </div>
      )}

      {state.kind === 'error' && (
        <div className="space-y-4">
          <FormAlert tone="error">{state.message}</FormAlert>
          <SecondaryButton onClick={retry}>
            <RefreshIcon className="size-4" />
            <span>{t('common.reload')}</span>
          </SecondaryButton>
        </div>
      )}

      {state.kind === 'ready' && state.workspaces.length === 0 && (
        <EmptyStatePanel
          icon={<LayoutGridIcon className="size-6" />}
          title={t('wsSelect.emptyTitle')}
          description={t('wsSelect.emptyBody')}
          actions={(
            <Link
              to="/workspaces/new"
              className="inline-flex min-h-11 items-center gap-2 rounded-xl bg-indigo-600 px-5 py-2.5 text-sm font-semibold text-white shadow-sm shadow-indigo-600/25 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30"
            >
              <PlusIcon className="size-4" />
              <span>{t('wsSelect.createFirst')}</span>
            </Link>
          )}
        />
      )}

      {state.kind === 'ready' && state.workspaces.length > 0 && (
        <div className="space-y-4">
          {state.workspaces.length >= 4 && (
            <label className="relative block">
              <span className="sr-only">{t('wsSelect.searchLabel')}</span>
              <SearchIcon className="pointer-events-none absolute left-3.5 top-1/2 size-4 -translate-y-1/2 text-slate-400" />
              <input
                type="search"
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                placeholder={t('wsSelect.searchPlaceholder')}
                className="min-h-11 w-full rounded-xl border border-slate-200 bg-slate-50/80 py-2.5 pl-10 pr-4 text-base text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-indigo-500 focus:bg-white focus:ring-4 focus:ring-indigo-500/15 sm:text-sm dark:border-slate-800 dark:bg-slate-950 dark:text-slate-100"
              />
            </label>
          )}

          {filteredWorkspaces.length === 0 ? (
            <div className="rounded-2xl border border-dashed border-slate-300 bg-slate-50/70 px-4 py-8 text-center text-sm text-slate-600 dark:border-slate-700 dark:bg-slate-950/60 dark:text-slate-400">
              <p className="[overflow-wrap:anywhere]">{t('wsSelect.noMatch', { value: query.trim() })}</p>
              <button type="button" onClick={() => setQuery('')} className={`${linkClass} mt-2 inline-block text-xs`}>
                {t('board.filters.clearSearch')}
              </button>
            </div>
          ) : (
            <ul className="grid grid-cols-1 gap-3 md:grid-cols-2 2xl:grid-cols-3">
              {filteredWorkspaces.map((workspace) => (
                <li key={workspace.id} className="min-w-0">
                  <div className="h-full rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] transition hover:border-indigo-400">
                    <Link
                      to={workspaceBoardsPath(workspace.id)}
                      className="group flex min-w-0 items-center gap-3.5 rounded-t-xl p-4 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-inset"
                    >
                      <Avatar seed={workspace.id} name={workspace.name} size="lg" className="rounded-xl" />
                      <span className="min-w-0 flex-1">
                        <span className="block truncate text-sm font-bold text-slate-950 group-hover:text-indigo-700 dark:text-white dark:group-hover:text-indigo-300">
                          {workspace.name}
                        </span>
                        <span className="mt-1 flex flex-wrap items-center gap-1.5">
                          <span className="font-mono-code max-w-full truncate rounded bg-slate-100 px-1.5 py-0.5 text-[11px] text-slate-600 dark:bg-slate-800 dark:text-slate-300">
                            {workspace.slug}
                          </span>
                          <RoleBadge role={workspace.role} />
                        </span>
                      </span>
                      <ArrowRightIcon className="size-4 shrink-0 text-slate-400 transition group-hover:translate-x-0.5 group-hover:text-indigo-600 motion-reduce:group-hover:translate-x-0 dark:text-slate-500 dark:group-hover:text-indigo-400" />
                    </Link>
                    <div className="flex flex-wrap items-center justify-between gap-x-3 border-t border-[var(--df-border)] px-4 py-2">
                      <div className="flex flex-wrap items-center gap-x-3">
                        <Link to={`/workspaces/${workspace.id}/members`} className={`${linkClass} inline-flex min-h-8 items-center text-xs`}>
                          {t('wsSelect.members')}
                        </Link>
                        <Link to={`/workspaces/${workspace.id}/repositories`} className={`${linkClass} inline-flex min-h-8 items-center text-xs`}>
                          {t('shell.repositories')}
                        </Link>
                        {(workspace.role === 'OWNER' || workspace.role === 'ADMIN') && (
                          <>
                            <Link to={`/workspaces/${workspace.id}/settings`} className={`${linkClass} inline-flex min-h-8 items-center text-xs`}>
                              {t('workspaceSettings.title')}
                            </Link>
                            {isFeatureAvailable('auditLog') && (
                              <Link to={`/workspaces/${workspace.id}/audit-logs`} className={`${linkClass} inline-flex min-h-8 items-center text-xs`}>
                                {t('workspaceSettings.navAudit')}
                              </Link>
                            )}
                          </>
                        )}
                      </div>
                    </div>
                  </div>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </SettingsPage>
  );
}
