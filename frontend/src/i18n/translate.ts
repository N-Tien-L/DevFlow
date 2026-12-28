import { formatMessage, readStoredLocale, type MessageKey, type MessageParams } from './I18nProvider';

/** For messages built outside React (API clients, validators); follows the locale the user picked. */
export function translate(key: MessageKey, params?: MessageParams): string {
  return formatMessage(readStoredLocale(), key, params);
}
