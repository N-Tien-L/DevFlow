import clsx from 'clsx';
import { useI18n } from '../../i18n/I18nProvider';
import type { RiskLabel, RiskSeverity } from '../../types/risk';
import { AlertTriangleIcon } from '../common/Icons';
import { riskLabelText } from './riskText';

const SEVERITY_STYLE: Record<RiskSeverity, string> = {
  HIGH: 'border-rose-200 bg-rose-50 text-rose-900 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-200',
  MEDIUM: 'border-amber-200 bg-amber-50 text-amber-900 dark:border-amber-500/40 dark:bg-amber-500/10 dark:text-amber-200',
  LOW: 'border-sky-200 bg-sky-50 text-sky-900 dark:border-sky-500/40 dark:bg-sky-500/10 dark:text-sky-200',
};

/** Text and an icon, never colour alone. The whole sentence is the screen reader name. */
export function RiskLabelBadge({
  label,
  testId = 'task-risk-label',
  className,
}: {
  label: RiskLabel;
  testId?: string;
  className?: string;
}) {
  const { t } = useI18n();
  const text = riskLabelText(t, label);
  return (
    <span
      data-testid={testId}
      data-severity={label.severity}
      role="img"
      aria-label={text}
      title={text}
      className={clsx(
        'inline-flex min-w-0 max-w-full items-start gap-1.5 rounded-md border px-2 py-1 text-[11px] font-semibold leading-4',
        SEVERITY_STYLE[label.severity],
        className,
      )}
    >
      <AlertTriangleIcon className="mt-px size-3.5 shrink-0" aria-hidden="true" />
      <span className="min-w-0 [overflow-wrap:anywhere]">{text}</span>
    </span>
  );
}
