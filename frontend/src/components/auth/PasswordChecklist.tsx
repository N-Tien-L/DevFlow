import clsx from 'clsx';
import { PASSWORD_MAX_BYTES, PASSWORD_MAX_LENGTH, passwordRules } from '../../auth/validation';
import { CheckIcon } from '../common/Icons';
import { useI18n } from '../../i18n/I18nProvider';

/** Live new-password rules, shared by registration and password reset. */
export function PasswordChecklist({ password }: { password: string }) {
  const { t } = useI18n();
  const rules = passwordRules(password);
  const baseItems: [boolean, string][] = [
    [rules.length, t('passwordRule.length', { PASSWORD_MAX_LENGTH })],
    [rules.uppercase, t('passwordRule.upper')],
    [rules.lowercase, t('passwordRule.lower')],
    [rules.digit, t('passwordRule.digit')],
  ];
  const items: [boolean, string][] = [...baseItems];
  // Only surfaces when it matters: a password of accented letters can fit the character limit but not the bytes.
  if (!rules.withinByteLimit) items.push([false, t('passwordRule.bytes', { PASSWORD_MAX_BYTES })]);

  return (
    <ul
      aria-label={t('passwordRule.heading')}
      className="grid grid-cols-1 gap-x-2 gap-y-1.5 rounded-lg bg-[color-mix(in_srgb,var(--df-surface-subtle)_60%,transparent)] px-3 py-2.5 text-xs min-[360px]:grid-cols-2"
    >
      {items.map(([met, label]) => (
        <li key={label} className={clsx('flex items-start gap-1.5', met && 'font-medium text-[var(--success)]')}>
          {met
            ? <CheckIcon className="mt-0.5 size-3 shrink-0" />
            : <span aria-hidden="true" className="mt-0.5 size-3 shrink-0 rounded-full border-2 border-current" />}
          <span>{label}<span className="sr-only">{met ? t('passwordRule.met') : t('passwordRule.unmet')}</span></span>
        </li>
      ))}
    </ul>
  );
}
