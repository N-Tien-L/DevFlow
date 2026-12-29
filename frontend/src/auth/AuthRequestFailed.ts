import { ApiError } from '../types/board';
import type { MessageKey } from '../i18n/I18nProvider';
import { translate } from '../i18n/translate';

/** No answer from the auth API. Keeps the message key, so the text can follow a language change. */
export class AuthRequestFailed extends ApiError {
  readonly messageKey: MessageKey;

  constructor(messageKey: MessageKey) {
    super(translate(messageKey), 0);
    this.messageKey = messageKey;
  }
}
