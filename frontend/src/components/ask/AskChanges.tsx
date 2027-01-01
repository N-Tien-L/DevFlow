import { Link } from 'react-router-dom';
import { useI18n } from '../../i18n/I18nProvider';
import type { ProjectChange } from '../../types/ask';
import { changeText, formatWhen } from './askFormat';
import { useTaskHref } from './askShared';

/** Changes as rows that open the task. */
export function AskChanges({ items, onNavigate }: { items: readonly ProjectChange[]; onNavigate?: () => void }) {
  const { t, locale } = useI18n();
  const href = useTaskHref();
  return (
    <>
      {items.map((change) => (
        <Link
          key={`${change.taskId}-${change.kind}-${change.at}`}
          to={href(change.boardId, change.taskId)}
          onClick={onNavigate}
          className="-mx-2.5 grid min-h-9 max-[700px]:min-h-11 w-[calc(100%+20px)] grid-cols-[1fr_auto] items-start gap-x-3 gap-y-0.5 rounded-[9px] px-2.5 py-[7px] hover:bg-[var(--df-surface-subtle)]"
        >
          <span className="min-w-0 [overflow-wrap:anywhere]">{changeText(t, change)}</span>
          <time dateTime={change.at} className="whitespace-nowrap text-xs leading-normal text-[var(--df-ink-muted)]">{formatWhen(t, change.at, locale)}</time>
        </Link>
      ))}
    </>
  );
}
