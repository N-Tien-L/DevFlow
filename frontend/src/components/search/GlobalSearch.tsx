import { useI18n, type Locale } from '../../i18n/I18nProvider';
import { translate } from '../../i18n/translate';
import { dateLocale } from '../../utils/translate';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import clsx from 'clsx';
import { listWorkspaces, searchWorkspaceTasks } from '../../api/boardApi';
import { ApiError, type WorkspaceSummary, type WorkspaceTaskSearchItem, type WorkspaceTaskSearchPageResponse } from '../../types/board';
import { retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { readWorkspacePreference, writeWorkspacePreference } from '../../board/workspacePreference';
import { LoadingSpinner, PriorityBadge, StatusCategoryBadge } from '../common/UiPrimitives';
import { AlertCircleIcon, ChevronDownIcon, RefreshIcon, SearchIcon, XIcon } from '../common/Icons';

const MIN_QUERY_LENGTH = 3;
const DEBOUNCE_MS = 250;

function searchErrorMessage(reason: unknown): string {
  if (reason instanceof ApiError) {
    if (reason.status === 429) {
      const retry = retryAfterSeconds(reason);
      return retry ? translate('search.tooFastSeconds', { count: retry }) : translate('search.tooFast');
    }
    if (reason.status === 401) return translate('search.signedOut');
    if (reason.status === 404) return translate('search.workspaceGone');
    if (reason.status === 503) return translate('search.unavailable');
  }
  return translate('search.failed');
}

function formatDueDate(value: string | null, locale: Locale): string {
  if (!value) return translate('search.noDueDate');
  return new Date(value).toLocaleDateString(dateLocale(locale));
}

export function GlobalSearch({ floating = false }: { floating?: boolean } = {}) {
  const { t, locale } = useI18n();
  const { request, user } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const [open, setOpen] = useState(false);
  const [workspaces, setWorkspaces] = useState<WorkspaceSummary[] | null>(null);
  const [workspaceId, setWorkspaceId] = useState('');
  const [query, setQuery] = useState('');
  const [debouncedQuery, setDebouncedQuery] = useState('');
  const [page, setPage] = useState(0);
  const [result, setResult] = useState<WorkspaceTaskSearchPageResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [workspaceError, setWorkspaceError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [activeIndex, setActiveIndex] = useState(-1);
  const [retryToken, setRetryToken] = useState(0);

  const triggerRef = useRef<HTMLButtonElement | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const returnFocusRef = useRef<HTMLElement | null>(null);
  const generationRef = useRef(0);
  const controllerRef = useRef<AbortController | null>(null);

  const trimmedQuery = query.trim();
  const canSearch = trimmedQuery.length >= MIN_QUERY_LENGTH;
  const items = useMemo(() => result?.items ?? [], [result]);

  const openSearch = useCallback(() => {
    if (open) return;
    const active = document.activeElement;
    returnFocusRef.current = active instanceof HTMLElement ? active : triggerRef.current;
    setOpen(true);
  }, [open]);

  const closeSearch = useCallback((restoreFocus = true) => {
    controllerRef.current?.abort();
    controllerRef.current = null;
    generationRef.current += 1;
    setOpen(false);
    setLoading(false);
    const target = returnFocusRef.current;
    returnFocusRef.current = null;
    if (!restoreFocus) return;
    window.requestAnimationFrame(() => {
      if (target?.isConnected && target !== document.body) target.focus();
      else triggerRef.current?.focus();
    });
  }, []);

  useEffect(() => {
    if (!user) return undefined;
    const onKeyDown = (event: KeyboardEvent) => {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
        event.preventDefault();
        if (document.querySelector('dialog[open], [role="dialog"][aria-modal="true"]:not([inert])')) return;
        openSearch();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [openSearch, user]);

  useEffect(() => {
    if (!open) return undefined;
    const handleEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        closeSearch();
      }
    };
    document.addEventListener('keydown', handleEscape);
    return () => document.removeEventListener('keydown', handleEscape);
  }, [closeSearch, open]);

  useEffect(() => {
    if (!open) return;
    const frame = window.requestAnimationFrame(() => inputRef.current?.focus());
    return () => window.cancelAnimationFrame(frame);
  }, [open]);

  useEffect(() => {
    if (!open || workspaces !== null) return undefined;
    const controller = new AbortController();
    setWorkspaceError(null);
    void listWorkspaces(request, controller.signal).then((list) => {
      if (controller.signal.aborted) return;
      setWorkspaces(list);
      const requested = new URLSearchParams(location.search).get('workspace');
      const preferred = [requested, readWorkspacePreference(user?.id)]
        .find((candidate): candidate is string => Boolean(candidate) && list.some((workspace) => workspace.id === candidate));
      setWorkspaceId(preferred ?? list[0]?.id ?? '');
    }).catch((reason: unknown) => {
      if (!controller.signal.aborted) setWorkspaceError(searchErrorMessage(reason));
    });
    return () => controller.abort();
  }, [location.search, open, request, retryToken, user?.id, workspaces]);

  useEffect(() => {
    if (!open) return;
    if (!canSearch) {
      setDebouncedQuery('');
      setResult(null);
      setError(null);
      setLoading(false);
      setActiveIndex(-1);
      return undefined;
    }
    const timer = window.setTimeout(() => setDebouncedQuery(trimmedQuery), DEBOUNCE_MS);
    return () => window.clearTimeout(timer);
  }, [canSearch, open, trimmedQuery]);

  useEffect(() => {
    if (!open || !workspaceId || debouncedQuery !== trimmedQuery || debouncedQuery.length < MIN_QUERY_LENGTH) return undefined;
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    const generation = ++generationRef.current;
    setLoading(true);
    setError(null);
    void searchWorkspaceTasks(request, workspaceId, debouncedQuery, page, 20, controller.signal)
      .then((response) => {
        if (controller.signal.aborted || generation !== generationRef.current) return;
        setResult(response);
        setActiveIndex(response.items.length > 0 ? 0 : -1);
        setLoading(false);
      })
      .catch((reason: unknown) => {
        if (controller.signal.aborted || generation !== generationRef.current) return;
        setResult(null);
        setActiveIndex(-1);
        setLoading(false);
        setError(searchErrorMessage(reason));
      });
    return () => controller.abort();
  }, [debouncedQuery, open, page, request, retryToken, trimmedQuery, workspaceId]);

  const selectWorkspace = (nextWorkspaceId: string) => {
    setWorkspaceId(nextWorkspaceId);
    writeWorkspacePreference(user?.id, nextWorkspaceId);
    setPage(0);
    setResult(null);
    setError(null);
    setActiveIndex(-1);
  };

  const openResult = (item: WorkspaceTaskSearchItem) => {
    closeSearch(false);
    navigate(`/boards/${item.boardId}?task=${encodeURIComponent(item.taskId)}`);
  };

  const handleInputKeyDown = (event: React.KeyboardEvent<HTMLInputElement>) => {
    if (event.nativeEvent.isComposing || loading) return;
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      if (items.length > 0) setActiveIndex((index) => Math.min(items.length - 1, index + 1));
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      if (items.length > 0) setActiveIndex((index) => Math.max(0, index - 1));
    } else if (event.key === 'Enter') {
      if (activeIndex >= 0 && items[activeIndex]) {
        event.preventDefault();
        openResult(items[activeIndex]);
      }
    }
  };

  useEffect(() => {
    if (open && activeIndex >= 0) {
      document.getElementById(`global-search-result-${activeIndex}`)?.scrollIntoView?.({ block: 'nearest' });
    }
  }, [activeIndex, open]);

  function handleDialogKeyDown(event: React.KeyboardEvent<HTMLDivElement>) {
    if (event.key !== 'Tab') return;
    const controls = event.currentTarget.querySelectorAll<HTMLElement>(
      'input, button:enabled:not([tabindex="-1"]), select:enabled',
    );
    const first = controls[0];
    const last = controls[controls.length - 1];
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  }

  if (!user) return null;

  const activeWorkspace = workspaces?.find((workspace) => workspace.id === workspaceId) ?? null;
  const hasPreviousPage = page > 0;
  const hasNextPage = Boolean(result && page + 1 < result.totalPages);

  return (
    <>
      {!open && (
        <button
          ref={triggerRef}
          type="button"
          onClick={openSearch}
          aria-keyshortcuts="Control+K Meta+K"
          title={`${t('shell.searchWorkspace')} (Ctrl K)`}
          className={floating ? 'fixed bottom-4 left-4 z-40 flex items-center gap-2 rounded-xl bg-[var(--df-surface)] p-3 shadow-md' : 'df-search'}
        >
          <SearchIcon className="size-5 md:size-4" />
          <span className="sr-only md:not-sr-only">{t('shell.search')}</span>{" "}
          <kbd className="hidden rounded border border-slate-200 bg-slate-50 px-1.5 py-0.5 font-mono-code text-[10px] text-slate-500 md:inline">
            Ctrl K
          </kbd>
        </button>
      )}

      {open && (
        <div
          className="fixed inset-0 z-50 flex items-start justify-center bg-slate-950/45 px-3 py-3 sm:py-[min(8dvh,4rem)]"
          role="presentation"
          onMouseDown={(event) => { if (event.target === event.currentTarget) closeSearch(); }}
        >
          <div
            role="dialog"
            onKeyDown={handleDialogKeyDown}
            aria-modal="true"
            aria-label={t('shell.searchWorkspace')}
            className="flex max-h-[min(calc(100dvh-1.5rem),720px)] w-full max-w-2xl flex-col overflow-hidden rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] shadow-2xl shadow-slate-950/25 sm:max-h-[min(84dvh,720px)]"
          >
            <div className="flex items-center gap-2 border-b border-slate-100 px-3 py-2.5">
              <SearchIcon className="size-4 shrink-0 text-slate-400" />
              <input
                ref={inputRef}
                type="search"
                role="combobox"
                aria-expanded={items.length > 0 && !loading}
                aria-autocomplete="list"
                value={query}
                onChange={(event) => {
                  setQuery(event.target.value);
                  if (event.target.value.trim() === trimmedQuery) return;
                  controllerRef.current?.abort();
                  controllerRef.current = null;
                  generationRef.current += 1;
                  setResult(null);
                  setLoading(false);
                  setPage(0);
                  setError(null);
                  setActiveIndex(-1);
                }}
                onKeyDown={handleInputKeyDown}
                placeholder={t('search.placeholder')}
                aria-label={t('search.query')}
                aria-controls={items.length > 0 && !loading ? "global-search-results" : undefined}
                aria-activedescendant={!loading && activeIndex >= 0 ? `global-search-result-${activeIndex}` : undefined}
                className="min-h-10 min-w-0 flex-1 bg-transparent text-base text-slate-900 outline-none placeholder:text-slate-400"
                autoComplete="off"
                spellCheck={false}
              />
              <button
                type="button"
                onClick={() => closeSearch()}
                aria-label={t('search.close')}
                className="grid size-9 shrink-0 place-items-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-slate-800 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                <XIcon className="size-4" />
              </button>
            </div>

            <div className="flex flex-wrap items-center gap-2 border-b border-slate-100 bg-slate-50/70 px-3 py-2 text-xs">
              <label className="sr-only" htmlFor="global-search-workspace">Workspace</label>
              <div className="relative flex min-w-0 items-center">
                <select
                  id="global-search-workspace"
                  value={workspaceId}
                  onChange={(event) => selectWorkspace(event.target.value)}
                  disabled={!workspaces || workspaces.length === 0}
                  className="min-h-8 min-w-0 max-w-56 appearance-none rounded-lg border border-slate-200 bg-white py-1 pl-2.5 pr-7 text-xs font-semibold text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:opacity-60"
                >
                  {workspaces === null && <option value="">{t('search.loadingWorkspaces')}</option>}
                  {workspaces?.length === 0 && <option value="">{t('search.noWorkspace')}</option>}
                  {workspaces?.map((workspace) => (
                    <option key={workspace.id} value={workspace.id}>{workspace.name}</option>
                  ))}
                </select>
                <ChevronDownIcon className="pointer-events-none absolute right-2 size-3.5 text-slate-500" />
              </div>
              {activeWorkspace && <span className="hidden text-slate-500 sm:inline">{t('search.scope')}</span>}
            </div>

            <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain p-2">
              {workspaces?.length === 0 && (
                <p className="px-3 py-8 text-center text-sm text-[var(--df-ink-muted)]" role="status">
                  {t('search.needWorkspace')}
                </p>
              )}
              {!canSearch && !workspaceError && workspaces?.length !== 0 && (
                <p className="px-3 py-8 text-center text-sm text-slate-500">
                  {t('search.minLength', { count: MIN_QUERY_LENGTH })}
                </p>
              )}
              {canSearch && !workspaceError && workspaces?.length !== 0 && (loading || !workspaceId || debouncedQuery !== trimmedQuery) && (
                <div className="flex items-center justify-center gap-2 px-3 py-10 text-sm text-slate-500" role="status">
                  <LoadingSpinner className="size-4 text-indigo-600" />
                  <span>{t('search.searching')}</span>
                </div>
              )}
              {(workspaceError || (canSearch && !loading && error)) && (
                <div className="m-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-3 text-sm text-rose-800" role="alert">
                  <div className="flex items-start gap-2">
                    <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                    <span className="min-w-0">{workspaceError ?? error}</span>
                  </div>
                  <button
                    type="button"
                    onClick={() => setRetryToken((token) => token + 1)}
                    className="mt-2 inline-flex items-center gap-1.5 rounded-lg bg-white px-2.5 py-1.5 text-xs font-semibold text-rose-700 ring-1 ring-inset ring-rose-200 transition hover:bg-rose-100/70 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
                  >
                    <RefreshIcon className="size-3.5" />
                    <span>{t('common.retry')}</span>
                  </button>
                </div>
              )}
              {canSearch && !loading && !error && result && items.length === 0 && (
                <p className="px-3 py-10 text-center text-sm text-slate-500">
                  {t('search.noMatch', { query: trimmedQuery })}
                </p>
              )}
              {canSearch && !loading && !error && items.length > 0 && (
                <ul id="global-search-results" role="listbox" aria-label={t('search.results')} className="space-y-1">
                  {items.map((item, index) => (
                    <li key={item.taskId} role="presentation">
                      <button
                        id={`global-search-result-${index}`}
                        type="button"
                        role="option"
                        tabIndex={-1}
                        aria-selected={index === activeIndex}
                        onMouseEnter={() => setActiveIndex(index)}
                        onClick={() => openResult(item)}
                        className={clsx(
                          'grid w-full min-w-0 grid-cols-[auto_minmax(0,1fr)] items-start gap-x-3 gap-y-1.5 rounded-lg px-3 py-2.5 text-left sm:grid-cols-[auto_minmax(0,1fr)_auto] transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                          index === activeIndex ? 'bg-indigo-50 ring-1 ring-inset ring-indigo-200/80' : 'hover:bg-slate-50',
                        )}
                      >
                        <span className="font-mono-code mt-0.5 shrink-0 rounded bg-slate-100 px-1.5 py-0.5 text-[11px] font-semibold text-slate-600">
                          {item.taskKey}
                        </span>
                        <span className="min-w-0 flex-1">
                          <span className="block text-sm font-semibold text-slate-900 [overflow-wrap:anywhere]">{item.title}</span>
                          <span className="mt-1 flex flex-wrap items-center gap-1.5 text-[11px] text-slate-500">
                            <span className="truncate">{item.boardName}</span>
                            <span aria-hidden="true">·</span>
                            <span>{formatDueDate(item.dueDate, locale)}</span>
                          </span>
                        </span>
                        <span className="col-span-2 flex flex-wrap items-center gap-1.5 sm:col-span-1 sm:justify-end">
                          <StatusCategoryBadge category={item.status} />
                          <PriorityBadge priority={item.priority} />
                        </span>
                      </button>
                    </li>
                  ))}
                </ul>
              )}
            </div>

            {result && result.totalElements > 0 && (
              <div className="flex items-center justify-between gap-2 border-t border-slate-100 bg-slate-50/70 px-3 py-2 text-xs text-slate-600">
                <span>
                  {t('search.pageSummary', { count: result.totalElements, page: result.page + 1, pages: Math.max(1, result.totalPages) })}
                </span>
                <div className="flex items-center gap-1.5">
                  <button
                    type="button"
                    onClick={() => setPage((value) => Math.max(0, value - 1))}
                    disabled={!hasPreviousPage || loading}
                    className="min-h-8 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-slate-700 transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                  >
                    {t('search.previous')}
                  </button>
                  <button
                    type="button"
                    onClick={() => setPage((value) => value + 1)}
                    disabled={!hasNextPage || loading}
                    className="min-h-8 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-slate-700 transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                  >
                    {t('search.next')}
                  </button>
                </div>
              </div>
            )}
          </div>
        </div>
      )}
    </>
  );
}
