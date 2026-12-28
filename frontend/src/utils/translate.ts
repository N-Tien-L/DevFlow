import type { Locale, MessageKey, MessageParams } from '../i18n/I18nProvider';

export type Translate = (key: MessageKey, params?: MessageParams) => string;

export function dateLocale(locale: Locale): string {
  return locale === 'en' ? 'en-US' : 'vi-VN';
}
