import { useState, type FormEvent } from 'react';
import { saveCiAnalysisSettings } from '../../api/aiApi';
import { useAuth } from '../../auth/AuthProvider';
import { useI18n } from '../../i18n/I18nProvider';
import type { CiAnalysisSettings } from '../../types/ai';

/** Automatic analysis of a workspace. Owners and admins change it; others read it. */
export function CiAnalysisSettingsForm({ workspaceId, settings, onSaved }: {
  workspaceId: string;
  settings: CiAnalysisSettings;
  onSaved(settings: CiAnalysisSettings): void;
}) {
  const { t } = useI18n();
  const { request } = useAuth();
  const [enabled, setEnabled] = useState(settings.enabled);
  const [limit, setLimit] = useState(String(settings.dailyLimit));
  const [language, setLanguage] = useState(settings.language);
  const [state, setState] = useState<'idle' | 'saving' | 'saved' | 'failed'>('idle');
  const value = Number(limit);
  const valid = Number.isInteger(value) && value >= 1 && value <= 500;
  const readOnly = !settings.canEdit;

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (!valid || readOnly || state === 'saving') return;
    setState('saving');
    try {
      onSaved(await saveCiAnalysisSettings(request, workspaceId, { enabled, dailyLimit: value, language }));
      setState('saved');
    } catch {
      setState('failed');
    }
  };
  const touched = () => setState('idle');

  return (
    <form noValidate onSubmit={(event) => void submit(event)} className="space-y-4 text-sm">
      {!settings.available && <p className="rounded-lg bg-[var(--df-surface-subtle)] px-3 py-2">{t('ciSettings.unavailable')}</p>}
      <label className="flex items-center gap-2.5 font-semibold">
        <input type="checkbox" className="size-4 accent-[var(--df-brand)]" checked={enabled} disabled={readOnly}
          onChange={(event) => { setEnabled(event.target.checked); touched(); }} />
        {t('ciSettings.enabled')}
      </label>
      <label className="block font-semibold">
        {t('ciSettings.limit')}
        <input type="number" min={1} max={500} inputMode="numeric" value={limit} disabled={readOnly} aria-invalid={!valid || undefined}
          onChange={(event) => { setLimit(event.target.value); touched(); }} className="df-field mt-1 w-full !py-2 font-normal" />
      </label>
      {!valid && <p role="alert" className="text-rose-700">{t('ciSettings.limitRange')}</p>}
      <label className="block font-semibold">
        {t('ciSettings.language')}
        <select value={language} disabled={readOnly} onChange={(event) => { setLanguage(event.target.value === 'en' ? 'en' : 'vi'); touched(); }}
          className="df-field mt-1 w-full !py-2 font-normal">
          <option value="vi" lang="vi">Tiếng Việt</option>
          <option value="en" lang="en">English</option>
        </select>
      </label>
      <p className="text-[var(--df-ink-muted)]">{t('ciSettings.usedToday', { used: settings.usedToday, limit: settings.dailyLimit })}</p>
      {!readOnly && (
        <button type="submit" className="df-tool df-tool-primary !min-h-9 !px-3.5 font-semibold" disabled={!valid || state === 'saving'}>
          {t('ciSettings.save')}
        </button>
      )}
      <div aria-live="polite">
        {state === 'saved' && <p className="text-emerald-700">{t('ciSettings.saved')}</p>}
        {state === 'failed' && <p role="alert" className="text-rose-700">{t('ciSettings.saveFailed')}</p>}
      </div>
    </form>
  );
}
