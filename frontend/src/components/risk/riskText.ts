import type { MessageKey, MessageParams } from '../../i18n/I18nProvider';
import type { RiskLabel, RiskReason, RiskSeverity } from '../../types/risk';

type Translate = (key: MessageKey, params?: MessageParams) => string;

const SEVERITY_KEY: Record<RiskSeverity, MessageKey> = {
  HIGH: 'risk.severity.HIGH',
  MEDIUM: 'risk.severity.MEDIUM',
  LOW: 'risk.severity.LOW',
};

const REASON_KEY: Record<RiskReason['code'], MessageKey> = {
  OVERDUE: 'risk.reason.OVERDUE',
  NOT_STARTED: 'risk.reason.NOT_STARTED',
  NOT_FINISHED: 'risk.reason.NOT_FINISHED',
  SLOW_PACE: 'risk.reason.SLOW_PACE',
  LARGE: 'risk.reason.LARGE',
  URGENT: 'risk.reason.URGENT',
  BLOCKED: 'risk.reason.BLOCKED',
  CI_FAILED: 'risk.reason.CI_FAILED',
};

function amount(t: Translate, hours: number): string {
  if (hours < 1) return t('risk.hours.lt1');
  if (hours === 1) return t('risk.hours.one');
  return t('risk.hours.many', { hours });
}

/** One phrase for each reason, without the codes that this version does not know. */
export function riskReasonsText(t: Translate, reasons: readonly RiskReason[] | null | undefined): string {
  return (reasons ?? []).filter((reason) => Object.hasOwn(REASON_KEY, reason.code))
    .map((reason) => riskReasonText(t, reason)).join(', ');
}

export function riskReasonText(t: Translate, reason: RiskReason): string {
  return t(REASON_KEY[reason.code], { amount: amount(t, reason.hours) });
}

export function riskLabelText(t: Translate, label: Pick<RiskLabel, 'severity' | 'reasons'>): string {
  return `${t(SEVERITY_KEY[label.severity])}: ${label.reasons.map((reason) => riskReasonText(t, reason)).join(', ')}`;
}
