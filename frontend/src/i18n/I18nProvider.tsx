import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { messagesEn } from './messages.en';
import { messagesVi, type MessageKey } from './messages.vi';
import type { Locale, MessageParams } from './types';

export const LOCALE_STORAGE_KEY = 'devflow.locale';
export const DEFAULT_LOCALE: Locale = 'vi';

const CATALOGS: Record<Locale, Record<MessageKey, string>> = {
  vi: messagesVi,
  en: messagesEn,
};

function isLocale(value: unknown): value is Locale {
  return value === 'vi' || value === 'en';
}

/** Locale of the mounted provider, for text built outside React. */
let activeLocale: Locale | undefined;

export function currentLocale(): Locale {
  return activeLocale ?? readStoredLocale();
}

export function readStoredLocale(): Locale {
  try {
    const stored = window.localStorage.getItem(LOCALE_STORAGE_KEY);
    return isLocale(stored) ? stored : DEFAULT_LOCALE;
  } catch {
    return DEFAULT_LOCALE;
  }
}

function writeStoredLocale(locale: Locale): void {
  try {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, locale);
  } catch {
    // Ignore storage errors (private browsing, blocked storage, quota exceeded).
  }
}

export function formatMessage(locale: Locale, key: MessageKey, params?: MessageParams): string {
  const catalog = CATALOGS[locale] ?? CATALOGS[DEFAULT_LOCALE];
  const template = catalog[key] ?? CATALOGS[DEFAULT_LOCALE][key];
  if (!params) {
    return template;
  }
  return template.replace(/\{([a-zA-Z0-9_]+)\}/g, (match, name: string) => {
    if (Object.prototype.hasOwnProperty.call(params, name)) {
      return String(params[name]);
    }
    return match;
  });
}

export interface I18nContextValue {
  locale: Locale;
  setLocale(next: Locale): void;
  toggleLocale(): void;
  t(key: MessageKey, params?: MessageParams): string;
}

/** Safe fallback so isolated component unit tests rendered without <I18nProvider> default cleanly to 'vi'. */
const DEFAULT_CONTEXT: I18nContextValue = {
  locale: DEFAULT_LOCALE,
  setLocale: () => undefined,
  toggleLocale: () => undefined,
  t: (key, params) => formatMessage(DEFAULT_LOCALE, key, params),
};

const I18nContext = createContext<I18nContextValue>(DEFAULT_CONTEXT);

export function I18nProvider({ children, initialLocale }: { children: ReactNode; initialLocale?: Locale }) {
  const [locale, setLocaleState] = useState<Locale>(() => (
    isLocale(initialLocale) ? initialLocale : readStoredLocale()
  ));

  useEffect(() => {
    activeLocale = locale;
    return () => {
      activeLocale = undefined;
    };
  }, [locale]);

  useEffect(() => {
    if (typeof document !== 'undefined' && document.documentElement) {
      document.documentElement.lang = locale;
    }
  }, [locale]);

  const setLocale = useCallback((next: Locale) => {
    if (!isLocale(next)) return;
    activeLocale = next;
    setLocaleState(next);
    writeStoredLocale(next);
  }, []);

  const toggleLocale = useCallback(() => {
    setLocale(locale === 'vi' ? 'en' : 'vi');
  }, [locale, setLocale]);

  const t = useCallback(
    (key: MessageKey, params?: MessageParams) => formatMessage(locale, key, params),
    [locale],
  );

  const value = useMemo<I18nContextValue>(
    () => ({ locale, setLocale, toggleLocale, t }),
    [locale, setLocale, toggleLocale, t],
  );

  return <I18nContext.Provider value={value}>{children}</I18nContext.Provider>;
}

export function useI18n(): I18nContextValue {
  return useContext(I18nContext);
}

export type { Locale, MessageKey, MessageParams };
