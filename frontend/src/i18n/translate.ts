import { formatMessage, currentLocale, type MessageKey, type MessageParams } from './I18nProvider';

/** For messages built outside React (API clients, validators); follows the locale on screen. */
export function translate(key: MessageKey, params?: MessageParams): string {
  return formatMessage(currentLocale(), key, params);
}
