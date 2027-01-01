import type { MessageKey } from '../../i18n/I18nProvider';
import type { FilterField, ProjectAnswer, ProjectExplanation, ProjectQuestionRequest } from '../../types/ask';

export interface AskError {
  key: MessageKey;
  /** For a rate limit: when asking works again, epoch milliseconds. */
  until?: number;
}

export type Explanation =
  | { state: 'loading' | 'stopped' | 'failed' }
  | { state: 'limited'; until: number }
  | ({ state: 'done' } & ProjectExplanation);

/** One question and what came of it. */
export interface Turn {
  id: number;
  question: string;
  /** What was last sent for it; a changed condition replaces the answer in place. */
  request: ProjectQuestionRequest;
  busy: boolean;
  answer?: ProjectAnswer;
  /** Conditions to mark as changed. */
  changed: FilterField[];
  error?: AskError;
  /** For an UNKNOWN answer without AI turns: when they are back. */
  aiBackAt?: number;
  explanation?: Explanation;
}
