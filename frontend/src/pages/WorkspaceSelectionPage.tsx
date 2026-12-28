import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { listWorkspaces } from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { authErrorMessage } from '../auth/authErrorMessage';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SecondaryButton, linkClass, primaryButtonClass } from '../components/auth/FormControls';
import {
  ArrowRightIcon,
  BuildingIcon,
  PlusIcon,
  RefreshIcon,
  SearchIcon,
} from '../components/common/Icons';
import { Avatar, EmptyStatePanel, RoleBadge } from '../components/common/UiPrimitives';
import type { WorkspaceSummary } from '../types/board';
import { isFeatureAvailable } from '../config/features';
import { translate } from '../i18n/translate';
import { useI18n } from '../i18n/I18nProvider';

const chipClass =
  'inline-flex min-h-8 items-center rounded-md border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-2 text-xs font-medium text-[var(--df-ink-muted)] hover:border-[var(--df-ink-muted)] hover:text-[var(--df-ink)]';

type State =
  | { kind: 'loading' }
  | { kind: 'error'; message: string }
  | { kind: 'ready'; workspaces: WorkspaceSummary[] };

function workspaceBoardsPath(workspaceId: string) {
  return `/boards?workspace=${encodeURIComponent(workspaceId)}`;
}

export default function WorkspaceSelectionPage() {
  const { t } = useI18n();
  const { request } = useAuth();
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
      section="workspaces"
      title={t('wsSelect.title')}
      badge={state.kind === 'ready' && state.workspaces.length > 0 && (
        <span className="rounded-full border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-2.5 py-0.5 text-xs font-semibold tabular-nums text-[var(--df-ink-muted)]">
          {state.workspaces.length}
        </span>
      )}
      description={t('wsSelect.subtitle')}
      action={(
        <Link to="/workspaces/new" className={primaryButtonClass}>
          <PlusIcon className="size-4" />
          <span>{t('wsCreate.submit')}</span>
        </Link>
      )}
    >
      {state.kind === 'loading' && (
        <div role="status" aria-label={t('wsSelect.loading')}>
          <ul className="grid grid-cols-1 gap-3.5 md:grid-cols-2" aria-hidden="true">
            {[0, 1, 2, 3].map((item) => (
              <li key={item} className="h-[88px] animate-pulse rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] motion-reduce:animate-none" />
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
          icon={<BuildingIcon className="size-5" />}
          title={t('wsSelect.emptyTitle')}
          description={t('wsSelect.emptyBody')}
          actions={(
            <Link
              to="/workspaces/new"
              className={primaryButtonClass}
            >
              <PlusIcon className="size-4" />
              <span>{t('wsSelect.createFirst')}</span>
            </Link>
          )}
        />
      )}

      {state.kind === 'ready' && state.workspaces.length > 0 && (
        <div className="space-y-4">
          {state.workspaces.length > 1 && (
            <label className="relative block">
              <span className="sr-only">{t('wsSelect.searchLabel')}</span>
              <SearchIcon className="pointer-events-none absolute left-3.5 top-1/2 size-4 -translate-y-1/2 text-[var(--df-ink-muted)]" />
              <input
                type="search"
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                placeholder={t('wsSelect.searchPlaceholder')}
                className="min-h-11 w-full rounded-lg border border-[var(--df-input)] bg-[var(--df-surface)] py-2 pl-10 pr-4 text-base text-[var(--df-ink)] placeholder:text-[var(--df-ink-muted)] hover:border-[var(--df-ink-muted)] sm:text-sm"
              />
            </label>
          )}

          {filteredWorkspaces.length === 0 ? (
            <div className="rounded-2xl border border-dashed border-[var(--df-input)] bg-[var(--df-surface)] px-4 py-10 text-center text-sm text-[var(--df-ink-muted)]">
              <p className="[overflow-wrap:anywhere]">{t('wsSelect.noMatch', { value: query.trim() })}</p>
              <button type="button" onClick={() => setQuery('')} className={`${linkClass} mt-2 inline-block text-xs`}>
                {t('board.filters.clearSearch')}
              </button>
            </div>
          ) : (
            <ul className="grid grid-cols-1 gap-3.5 md:grid-cols-2">
              {filteredWorkspaces.map((workspace) => (
                <li key={workspace.id} className="min-w-0">
                  <div className="flex h-full flex-col rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] shadow-[0_1px_2px_rgba(35,30,25,0.05)] transition hover:border-[color-mix(in_srgb,var(--df-brand)_45%,transparent)] hover:shadow-[0_6px_18px_rgba(35,30,25,0.08)]">
                    <Link
                      to={workspaceBoardsPath(workspace.id)}
                      className="group flex min-w-0 flex-1 items-start gap-3.5 rounded-t-2xl p-4 focus-visible:-outline-offset-2 sm:p-5"
                    >
                      <Avatar seed={workspace.id} name={workspace.name} size="lg" className="rounded-xl" />
                      <span className="min-w-0 flex-1">
                        <span className="block text-base leading-snug font-semibold text-[var(--df-ink)] [overflow-wrap:anywhere]">
                          {workspace.name}
                        </span>
                        <span className="mt-1 flex flex-wrap items-center gap-1.5">
                          <span className="font-mono-code max-w-full truncate text-xs text-[var(--df-ink-muted)]">
                            {workspace.slug}
                          </span>
                          <RoleBadge role={workspace.role} />
                        </span>
                      </span>
                      <span aria-hidden="true" className="grid size-8 shrink-0 place-items-center rounded-lg text-[var(--df-ink-muted)] transition group-hover:bg-[var(--df-tint)] group-hover:text-[var(--df-on-tint)]">
                        <ArrowRightIcon className="size-4" />
                      </span>
                    </Link>
                    <div className="mx-4 border-t border-[var(--df-border)] py-2.5 sm:mx-5">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <Link to={`/workspaces/${workspace.id}/members`} className={chipClass}>
                          {t('wsSelect.members')}
                        </Link>
                        <Link to={`/workspaces/${workspace.id}/repositories`} className={chipClass}>
                          {t('shell.repositories')}
                        </Link>
                        {(workspace.role === 'OWNER' || workspace.role === 'ADMIN') && (
                          <>
                            <Link to={`/workspaces/${workspace.id}/settings`} className={chipClass}>
                              {t('workspaceSettings.title')}
                            </Link>
                            {isFeatureAvailable('auditLog') && (
                              <Link to={`/workspaces/${workspace.id}/audit-logs`} className={chipClass}>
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
