import { describe, expect, it } from 'vitest';
import { formatMessage, type Locale, type MessageKey, type MessageParams } from '../../i18n/I18nProvider';
import { notificationText } from './notificationText';

const translator = (locale: Locale) => (key: MessageKey, params?: MessageParams) => formatMessage(locale, key, params);
const vi = translator('vi');
const en = translator('en');

// What NotificationEventListeners (monolith) and NotificationSplitConsumer (split stack) store.
const SERVER_TEXT: [type: string, title: string, content: string][] = [
  ['task.created', 'Task assigned', 'A task has been assigned to you.'],
  ['task.assigned', 'Task assigned', 'A task has been assigned to you.'],
  ['TASK_ASSIGNED', 'Task assigned', 'You were assigned to a task.'],
  ['task.status_changed', 'Task status changed', 'The status of your task has changed.'],
  ['task.status_changed', 'Task status changed', 'A linked task moved to a new column.'],
  ['task.commented', 'New task comment', 'A new comment was added to T-7: please review'],
  ['task.comment_mentioned', 'Comment mention', 'You were mentioned in a comment on T-7: please review'],
  ['task.watcher_subscribed', 'Added as task watcher', 'You were added as a watcher on a task. You will receive updates when it changes.'],
  ['git.pr_opened', 'Pull request opened', 'A pull request linked to your task has been opened.'],
  ['git.pr_merged', 'Pull request merged', 'A pull request linked to your task was merged.'],
  ['ci.task_failed', 'CI failure', 'A CI pipeline linked to your task failed.'],
  ['ci.task_failed', 'CI pipeline failed', 'A CI run failed for a commit linked to your task.'],
  ['ci.task_failed', 'CI failure: team fix available', 'Your team has a fix for a CI failure linked to your task. Open the task to review it.'],
  ['ci.failure_summarized', 'CI failure analyzed', 'A CI failure linked to your task has been analyzed. Open the task to review it.'],
  ['risk.deadline_flagged', 'Deadline at risk', 'Your task has a deadline risk. Open the task to review it.'],
];

describe('notificationText', () => {
  it.each(SERVER_TEXT)('renders %s (%s / %s) in Vietnamese', (type, title, content) => {
    const text = notificationText({ type, title, content }, vi);
    expect(text.title).not.toBe(title);
    expect(text.content).not.toContain(content);
    expect(text.title + text.content).toMatch(/[À-ỹ]/);
    expect(text.title + text.content).not.toContain('{');
  });

  it('keeps the task key and the excerpt of a comment as data', () => {
    const content = 'You were mentioned in a comment on T-7: see {taskKey}: line one\nline two';
    expect(notificationText({ type: 'task.comment_mentioned', title: 'Comment mention', content }, vi).content)
      .toBe('Bạn được nhắc tên trong một bình luận ở T-7: see {taskKey}: line one\nline two');
    expect(notificationText({ type: 'task.commented', title: 'x', content: 'A new comment was added to T-7: ok' }, en))
      .toEqual({ title: 'New comment', content: 'New comment on T-7: ok' });
  });

  it('keeps the analysis that the split stack stores in a CI alert', () => {
    expect(notificationText({ type: 'ci.task_failed', title: 'CI pipeline failed', content: 'Test X timed out.' }, vi))
      .toEqual({ title: 'CI thất bại', content: 'Test X timed out.' });
  });

  it('says how the analysis of a failure ended', () => {
    const text = (title: string, content = 'Test X timed out.') => notificationText({ type: 'ci.task_failed', title, content }, vi);
    expect(text('CI failure analyzed')).toEqual({ title: 'Đã phân tích lỗi CI', content: 'Test X timed out.' });
    expect(text('CI failure: team fix available')).toEqual({ title: 'Team từng sửa lỗi CI này', content: 'Test X timed out.' });
    expect(text('CI pipeline failed').title).toBe('CI thất bại');
    expect(text('CI failure: team fix available', 'Your team has a fix for a CI failure linked to your task. Open the task to review it.').content)
      .toContain('đã có cách sửa của team');
  });

  it('falls back to the server text for an unknown type', () => {
    expect(notificationText({ type: 'system', title: 'Maintenance', content: 'Tonight' }, vi))
      .toEqual({ title: 'Maintenance', content: 'Tonight' });
    expect(notificationText({ type: 'constructor', title: 'A', content: 'B' }, vi)).toEqual({ title: 'A', content: 'B' });
  });
});
