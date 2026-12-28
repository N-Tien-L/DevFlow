import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import clsx from 'clsx';
import { listBoards } from '../../api/boardApi';
import { useAuth } from '../../auth/AuthProvider';
import { useMenu } from '../../hooks/useMenu';
import { useI18n } from '../../i18n/I18nProvider';
import { ArchiveIcon, CheckIcon, ChevronDownIcon, KanbanIcon, PlusIcon, SparklesIcon } from '../common/Icons';
import type { BoardSummary } from '../../types/board';
import { openBoardOf, type PageAccount } from './shellSlots';

const itemClass = 'flex min-h-11 w-full items-center gap-2.5 rounded-lg px-2.5 text-left text-sm font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)] focus-visible:-outline-offset-2 lg:min-h-10';

/** The boards of the workspace. Mounted while the menu is open, so further pages are read again each time. */
function BoardLinks({ page, onSelect }: { page: PageAccount; onSelect(): void }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const [more, setMore] = useState<BoardSummary[]>([]);
  const [pages, setPages] = useState<{ loaded: number; total?: number }>({ loaded: 1 });
  const [status, setStatus] = useState<'idle' | 'loading' | 'failed'>('idle');
  const listRef = useRef<HTMLDivElement>(null);
  const controller = useRef<AbortController | null>(null);
  const focusFrom = useRef<number | null>(null);
  useEffect(() => () => controller.current?.abort(), []);

  // Until a further page has answered, the first one tells, and it can arrive while the menu is open.
  const totalPages = pages.total ?? page.boardPages ?? 1;
  const active = openBoardOf(page);
  const boards = [...new Map([...page.boards, ...(active ? [active] : []), ...more].map((board) => [board.id, board])).values()];

  // The button that was pressed may be gone, so the focus goes on to the first board it brought.
  useEffect(() => {
    if (focusFrom.current === null) return;
    const links = listRef.current?.querySelectorAll<HTMLElement>('a') ?? [];
    links[Math.min(focusFrom.current, links.length - 1)]?.focus();
    focusFrom.current = null;
  }, [more]);

  const loadMore = async () => {
    if (status === 'loading') return;
    const { signal } = controller.current = new AbortController();
    setStatus('loading');
    try {
      const next = await listBoards(request, page.workspaceId, pages.loaded, signal);
      if (signal.aborted) return;
      focusFrom.current = boards.length;
      setMore((items) => [...items, ...next.items]);
      setPages({ loaded: pages.loaded + 1, total: next.totalPages });
      setStatus('idle');
    } catch {
      if (!signal.aborted) setStatus('failed');
    }
  };

  return (
    <div ref={listRef}>
      {boards.map((board) => (
        <Link key={board.id} role="menuitem" to={`/boards/${board.id}`} onClick={onSelect} className={itemClass}>
          <span className="min-w-0 flex-1 truncate">{board.name}</span>
          {board.archived && (
            <>
              <ArchiveIcon className="shrink-0 text-[var(--df-ink-muted)]" />
              <span className="sr-only">{t('common.archivedShort')}</span>
            </>
          )}
          {board.id === page.boardId && (
            <>
              <CheckIcon className="shrink-0 text-[var(--df-brand)]" />
              <span className="sr-only">{t('shell.currentBoard')}</span>
            </>
          )}
        </Link>
      ))}
      {status === 'failed' && <p role="alert" className="px-2.5 py-2 text-xs text-rose-700">{t('shell.loadMoreBoardsFailed')}</p>}
      {pages.loaded < totalPages && (
        <button type="button" role="menuitem" aria-disabled={status === 'loading'} onClick={() => void loadMore()} className={itemClass}>
          <ChevronDownIcon className="size-4 shrink-0" />
          <span className="min-w-0 flex-1 truncate">{t(status === 'loading' ? 'common.loading' : 'shell.loadMoreBoards')}</span>
        </button>
      )}
    </div>
  );
}

/** The open board in the sidebar, with a menu to move to another one or to create one. */
export function BoardMenu({ page, onAction }: {
  page: PageAccount;
  /** Runs an action that opens a dialog, after the surrounding drawer has closed. */
  onAction?(run: () => void): void;
}) {
  const { t } = useI18n();
  const menu = useMenu();
  const active = openBoardOf(page);
  const run = (action: () => void) => () => {
    menu.close();
    // The dialog returns the focus to the element that had it when it opened.
    menu.triggerRef.current?.focus();
    if (onAction) onAction(action);
    else action();
  };
  return (
    <div className="relative" onKeyDown={menu.onKeyDown}>
      <button
        ref={menu.triggerRef}
        type="button"
        onClick={menu.toggle}
        aria-haspopup="menu"
        aria-expanded={menu.open}
        data-testid="board-menu"
        className="flex min-h-11 w-full items-center gap-2.5 rounded-lg px-2.5 text-left text-sm hover:bg-[var(--df-surface-subtle)] lg:min-h-10"
      >
        <KanbanIcon className="shrink-0 text-[var(--df-brand)]" />
        <span className="sr-only">{t('topbar.board')}</span>
        <strong className="min-w-0 flex-1 truncate font-bold text-[var(--df-ink)]">{active?.name ?? t('topbar.selectBoard')}</strong>
        <ChevronDownIcon className={clsx('size-3.5 shrink-0 text-[var(--df-ink-muted)]', menu.open && 'rotate-180')} />
      </button>
      {menu.open && (
        <div
          ref={menu.menuRef}
          role="menu"
          aria-label={t('topbar.selectBoard')}
          className="devflow-scroll absolute inset-x-0 top-full z-10 mt-1.5 max-h-72 overflow-y-auto rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-1 shadow-xl shadow-slate-900/12"
        >
          <BoardLinks page={page} onSelect={menu.close} />
          {(page.onCreateBoard || page.onCreateBoardWithAi) && <div className={clsx(page.boards.length > 0 && 'mt-1 border-t border-[var(--df-border)] pt-1')}>
            {page.onCreateBoard && (
              <button type="button" role="menuitem" onClick={run(page.onCreateBoard)} className={itemClass}>
                <PlusIcon className="size-4 shrink-0" />
                <span className="min-w-0 flex-1 truncate">{t('topbar.createBoardMenu')}</span>
              </button>
            )}
            {page.onCreateBoardWithAi && (
              <button type="button" role="menuitem" onClick={run(page.onCreateBoardWithAi)} className={itemClass}>
                <SparklesIcon className="size-4 shrink-0 text-[var(--df-brand)]" />
                <span className="min-w-0 flex-1 truncate">{t('topbar.createBoardWithAiMenu')}</span>
              </button>
            )}
          </div>}
        </div>
      )}
    </div>
  );
}
