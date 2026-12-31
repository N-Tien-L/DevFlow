import { useEffect, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { useI18n } from '../../i18n/I18nProvider';

export const BUTTON_CLASS = 'min-h-9 max-[700px]:min-h-11 rounded-[9px] border border-[var(--df-border)] bg-[var(--df-surface)] px-[13px] py-1.5 text-left text-[13px] font-semibold hover:bg-[var(--df-surface-subtle)]';
export const HEADING_CLASS = 'mb-1.5 mt-5 text-sm font-bold tracking-normal first:mt-0';
export const CONCLUSION_CLASS = 'mb-2.5 text-base font-bold leading-[1.4] [overflow-wrap:anywhere]';
export const MUTED_CLASS = 'mb-2.5 text-xs leading-normal text-[var(--df-ink-muted)]';

/** Link to a task on its board. On that board already, the chosen view stays. */
export function useTaskHref() {
  const { pathname, search } = useLocation();
  return (boardId: string, taskId: string) => {
    const params = new URLSearchParams(pathname === `/boards/${boardId}` ? search : '');
    params.delete('tab');
    params.set('task', taskId);
    return `/boards/${boardId}?${params}`;
  };
}

/** Time left until `until` (epoch milliseconds) as m:ss; `onDone` runs when it is over. */
export function Countdown({ until, onDone }: { until: number; onDone?: () => void }) {
  const [now, setNow] = useState(() => Date.now());
  const seconds = Math.max(0, Math.ceil((until - now) / 1000));

  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 500);
    return () => window.clearInterval(timer);
  }, []);
  useEffect(() => {
    if (seconds === 0) onDone?.();
  }, [seconds, onDone]);

  // Not announced: a live region would read every second.
  return <span aria-live="off" className="tabular-nums">{Math.floor(seconds / 60)}:{String(seconds % 60).padStart(2, '0')}</span>;
}

export function GitUnknown({ known }: { known: boolean }) {
  const { t } = useI18n();
  return known ? null : <p className={MUTED_CLASS}>{t('ask.gitUnknown')}</p>;
}
