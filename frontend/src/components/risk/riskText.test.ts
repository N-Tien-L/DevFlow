import { describe, expect, it } from 'vitest';
import { formatMessage, type MessageKey, type MessageParams } from '../../i18n/I18nProvider';
import type { RiskReason, RiskReasonCode } from '../../types/risk';
import { riskLabelText, riskReasonText } from './riskText';

const translate = (locale: 'vi' | 'en') => (key: MessageKey, params?: MessageParams) => formatMessage(locale, key, params);

/** The hours each sample carries, so that every sentence uses its own amount. */
const HOURS: Record<RiskReasonCode, number> = {
  OVERDUE: 3,
  NOT_STARTED: 20,
  NOT_FINISHED: 2,
  SLOW_PACE: 80,
  LARGE: 55,
  URGENT: 55,
  BLOCKED: 55,
  CI_FAILED: 55,
};

const VIETNAMESE: Record<RiskReasonCode, string> = {
  OVERDUE: 'quá hạn 3 giờ',
  NOT_STARTED: 'còn 20 giờ và chưa bắt đầu',
  NOT_FINISHED: 'còn 2 giờ và chưa xong',
  SLOW_PACE: 'còn 80 giờ và nhịp làm chưa theo kịp',
  LARGE: 'việc lớn',
  URGENT: 'ưu tiên khẩn cấp',
  BLOCKED: 'đang bị chặn',
  CI_FAILED: 'CI đang lỗi',
};

const ENGLISH: Record<RiskReasonCode, string> = {
  OVERDUE: 'overdue by 3 hours',
  NOT_STARTED: 'due in 20 hours and not started',
  NOT_FINISHED: 'due in 2 hours and not finished',
  SLOW_PACE: 'due in 80 hours and the pace is behind',
  LARGE: 'large task',
  URGENT: 'urgent priority',
  BLOCKED: 'blocked by another task',
  CI_FAILED: 'CI is failing',
};

function reason(code: RiskReasonCode, hours = HOURS[code]): RiskReason {
  return { code, hours };
}

describe('riskText', () => {
  it('writes every reason code in Vietnamese and English', () => {
    for (const code of Object.keys(VIETNAMESE) as RiskReasonCode[]) {
      expect(riskReasonText(translate('vi'), reason(code))).toBe(VIETNAMESE[code]);
      expect(riskReasonText(translate('en'), reason(code))).toBe(ENGLISH[code]);
    }
  });

  it('handles less than an hour, one hour and many hours in both languages', () => {
    expect(riskReasonText(translate('vi'), reason('OVERDUE', 0))).toBe('quá hạn dưới 1 giờ');
    expect(riskReasonText(translate('en'), reason('OVERDUE', 0))).toBe('overdue by less than 1 hour');
    expect(riskReasonText(translate('vi'), reason('NOT_FINISHED', 1))).toBe('còn 1 giờ và chưa xong');
    expect(riskReasonText(translate('en'), reason('NOT_FINISHED', 1))).toBe('due in 1 hour and not finished');
    expect(riskReasonText(translate('vi'), reason('NOT_FINISHED', 5))).toBe('còn 5 giờ và chưa xong');
    expect(riskReasonText(translate('en'), reason('NOT_FINISHED', 5))).toBe('due in 5 hours and not finished');
  });

  it('joins the severity and the reasons, the time reason first', () => {
    const reasons = [reason('OVERDUE'), reason('LARGE'), reason('CI_FAILED')];
    expect(riskLabelText(translate('vi'), { severity: 'HIGH', reasons }))
      .toBe('Nguy cơ cao: quá hạn 3 giờ, việc lớn, CI đang lỗi');
    expect(riskLabelText(translate('en'), { severity: 'MEDIUM', reasons: [reason('NOT_FINISHED'), reason('URGENT')] }))
      .toBe('Medium risk: due in 2 hours and not finished, urgent priority');
    expect(riskLabelText(translate('en'), { severity: 'LOW', reasons: [reason('SLOW_PACE')] }))
      .toBe('Low risk: due in 80 hours and the pace is behind');
  });
});
