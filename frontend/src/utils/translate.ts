import { formatMessage, type Locale, type MessageKey, type MessageParams } from '../i18n/I18nProvider';

export type Translate = (key: MessageKey, params?: MessageParams) => string;

/** Default for helpers called outside a component tree; Vietnamese is the application default. */
export const viT: Translate = (key, params) => formatMessage('vi', key, params);

export function dateLocale(locale: Locale): string {
  return locale === 'en' ? 'en-US' : 'vi-VN';
}
