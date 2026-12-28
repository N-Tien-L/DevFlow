import { Link } from 'react-router-dom';
import clsx from 'clsx';
import { useMenu } from '../../hooks/useMenu';
import { useI18n } from '../../i18n/I18nProvider';
import { ArchiveIcon, CheckIcon, ChevronDownIcon, KanbanIcon, PlusIcon, SparklesIcon } from '../common/Icons';
import type { PageAccount } from './shellSlots';

const itemClass = 'flex min-h-11 w-full items-center gap-2.5 rounded-lg px-2.5 text-left text-sm font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)] focus-visible:-outline-offset-2 lg:min-h-10';

/** The open board in the sidebar, with a menu to move to another one or to create one. */
export function BoardMenu({ page, onAction }: {
  page: PageAccount;
  /** Runs an action that opens a dialog, after the surrounding drawer has closed. */
  onAction?(run: () => void): void;
}) {
  const { t } = useI18n();
  const menu = useMenu();
  const active = page.boards.find((board) => board.id === page.boardId);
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
          {page.boards.map((board) => (
            <Link key={board.id} role="menuitem" to={`/boards/${board.id}`} onClick={menu.close} className={itemClass}>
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
