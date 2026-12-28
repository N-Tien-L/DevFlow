import { useContext } from 'react';
import { createPortal } from 'react-dom';
import { BoardProgressSlot } from './boardProgressSlot';
import { useI18n } from '../../i18n/I18nProvider';
import { BarChartIcon } from '../common/Icons';

interface Props {
  metrics: { doneCount: number; totalLoaded: number; percent: number };
  expanded: boolean;
  onToggle(): void;
}

export function BoardProgress({ metrics, expanded, onToggle }: Props) {
  const { t } = useI18n();
  const slot = useContext(BoardProgressSlot);
  if (!slot) return null;
  return createPortal(
    <button type="button" onClick={onToggle} aria-expanded={expanded}
      className="mb-5 block w-full overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-canvas)] text-left hover:border-[var(--df-brand)]">
      <svg viewBox="0 0 200 70" aria-hidden="true" className="w-full bg-[var(--df-tint)] text-[var(--df-brand)]" fill="currentColor">
        <circle cx="145" cy="28" r="17" opacity=".8" />
        <path d="M0 42 26 24 47 37 83 12 123 42 166 30 200 48V70H0Z" opacity=".3" />
        <path d="M0 35 38 46 70 29 106 42 123 38 151 48 200 23V70H0Z" opacity=".55" />
        <path d="M0 49 28 44 59 53 91 43 145 56 178 43 200 46V70H0Z" opacity=".8" />
      </svg>
      <span className="block p-3 text-xs text-[var(--df-ink-secondary)]">
        <span className="mb-1 flex items-center justify-between text-sm font-bold text-[var(--df-ink)]">{t('boardProgress.title')} <BarChartIcon /></span>
        {t('boardProgress.summary', { done: metrics.doneCount, total: metrics.totalLoaded })}
        <span className="mt-3 block h-1 overflow-hidden rounded-full bg-[var(--df-border)]">
          <span className="block h-full bg-[var(--df-brand)]" style={{ width: `${metrics.percent}%` }} />
        </span>
      </span>
    </button>, slot,
  );
}
