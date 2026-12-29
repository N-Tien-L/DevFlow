import { useI18n } from '../../i18n/I18nProvider';

/** One button that names the other language, so it stays usable whichever language is on screen. */
export function LocaleToggle() {
  const { locale, setLocale, t } = useI18n();
  const next = locale === 'vi' ? 'en' : 'vi';
  const code = next === 'en' ? t('i18n.en') : t('i18n.vi');
  const label = next === 'en' ? t('i18n.switchToEn') : t('i18n.switchToVi');
  return (
    <button
      type="button"
      data-testid={`locale-btn-${next}`}
      className="df-icon-button text-xs font-extrabold"
      aria-label={`${code} · ${label}`}
      title={label}
      onClick={() => setLocale(next)}
    >
      {code}
    </button>
  );
}
