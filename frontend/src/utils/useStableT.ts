import { useCallback, useRef } from 'react';
import { useI18n } from '../i18n/I18nProvider';
import type { Translate } from './translate';

/** A `t` with a stable identity, so switching language does not re-run effects that fetch or reset drafts. */
export function useStableT(): Translate {
  const { t } = useI18n();
  const latest = useRef(t);
  latest.current = t;
  return useCallback((key, params) => latest.current(key, params), []);
}
