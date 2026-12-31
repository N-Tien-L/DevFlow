import type { AnswerList, FilterField, ProjectChange, ProjectFilter } from '../../types/ask';
import type { Locale, MessageKey } from '../../i18n/I18nProvider';
import { dateLocale, type Translate } from '../../utils/translate';

export type Choices = AnswerList['choices'];

/** Order of the condition chips. */
export const FIELD_ORDER: readonly FilterField[] = [
  'assignee', 'status', 'priority', 'due', 'sprint', 'code', 'blocked', 'completed', 'label', 'text',
];

const FIXED_VALUES: Partial<Record<FilterField, readonly string[]>> = {
  status: ['OPEN', 'TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'],
  priority: ['URGENT', 'HIGH_UP', 'MEDIUM', 'LOW'],
  due: ['OVERDUE', 'TODAY', 'SOON', 'THIS_WEEK', 'NONE'],
  code: ['CI_FAILED', 'PR_OPEN'],
  blocked: ['YES'],
  completed: ['LAST_7_DAYS'],
};

export function valueLabel(t: Translate, field: FilterField, value: string, choices: Choices): string {
  switch (field) {
    case 'assignee':
      if (value === 'none') return t('ask.value.unassigned');
      return choices.people.find((person) => person.id === value)?.name ?? t('ask.value.someone');
    case 'sprint': {
      if (value === 'none') return t('ask.value.noSprint');
      const sprint = choices.sprints.find((item) => item.id === value);
      if (!sprint) return t('ask.value.oneSprint');
      return sprint.current ? t('ask.value.currentSprint', { name: sprint.name }) : sprint.name;
    }
    case 'label':
      return t('ask.value.label', { name: value });
    case 'text':
      return t('ask.value.text', { text: value });
    case 'status':
      return t(value === 'OPEN' ? 'ask.value.OPEN' : `ask.status.${value}` as MessageKey);
    default:
      return t(`ask.value.${value}` as MessageKey);
  }
}

/** What the menu of a condition offers. Free text has no options; it can only be removed. */
export function fieldOptions(t: Translate, field: FilterField, choices: Choices): { value: string; label: string }[] {
  const values = field === 'assignee' ? [...choices.people.map((person) => person.id), 'none']
    : field === 'sprint' ? [...choices.sprints.map((sprint) => sprint.id), 'none']
      : field === 'label' ? choices.labels
        : FIXED_VALUES[field] ?? [];
  // A label is listed by its name alone; the chip says that it is a label.
  return values.map((value) => ({ value, label: field === 'label' ? value : valueLabel(t, field, value, choices) }));
}

export function filterEntries(filter: ProjectFilter): [FilterField, string][] {
  return FIELD_ORDER.flatMap((field) => {
    const value = filter[field];
    return value === undefined ? [] : [[field, value] as [FilterField, string]];
  });
}

export function filterSummary(t: Translate, filter: ProjectFilter, choices: Choices): string {
  return filterEntries(filter).map(([field, value]) => valueLabel(t, field, value, choices)).join(', ');
}

/**
 * Day and month, "03/01", which is how both languages write it (ICU gives Vietnamese a hyphen). A time is read in
 * the reader's zone; a plain date (`2027-01-03`) is not shifted by it.
 */
export function formatDay(value: string): string {
  const plain = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  const date = plain ? new Date(Number(plain[1]), Number(plain[2]) - 1, Number(plain[3])) : new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  return `${String(date.getDate()).padStart(2, '0')}/${String(date.getMonth() + 1).padStart(2, '0')}`;
}

/** "Yesterday, 16:40" for today and yesterday, otherwise the date. */
export function formatWhen(t: Translate, value: string, locale: Locale, now: Date = new Date()): string {
  const at = new Date(value);
  if (Number.isNaN(at.getTime())) return '';
  const time = at.toLocaleTimeString(dateLocale(locale), { hour: '2-digit', minute: '2-digit' });
  const yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1);
  if (at.toDateString() === now.toDateString()) return t('ask.time.today', { time });
  if (at.toDateString() === yesterday.toDateString()) return t('ask.time.yesterday', { time });
  return formatDay(value);
}

export function changeText(t: Translate, change: ProjectChange): string {
  const task = change.key ?? `“${change.title}”`;
  if (change.kind === 'MOVED') {
    return change.status
      ? t('ask.change.MOVED', { task, status: t(`ask.status.${change.status}`).toLocaleLowerCase() })
      : t('ask.change.MOVED_UNKNOWN', { task });
  }
  if (change.kind === 'BLOCKED' || change.kind === 'CI_FAILED') {
    return change.detail
      ? t(`ask.change.${change.kind}`, { task, detail: change.detail })
      : t(`ask.change.${change.kind}_UNKNOWN`, { task });
  }
  return t(`ask.change.${change.kind}`, { task });
}
