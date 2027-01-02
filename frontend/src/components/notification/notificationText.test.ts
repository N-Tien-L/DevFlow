import { describe, expect, it } from 'vitest';
import { formatMessage, type Locale, type MessageKey, type MessageParams } from '../../i18n/I18nProvider';
import type { NotificationDetails } from '../../types/notification';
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

  const risk = (details: NotificationDetails | null) =>
    ({ type: 'risk.deadline_flagged', title: 'Deadline at risk', content: 'Your task has a deadline risk. Open the task to review it.', details });

  it('names the reasons of a deadline alert in the language of the reader', () => {
    const alert = risk({ reasons: [{ code: 'NOT_FINISHED', hours: 20 }, { code: 'BLOCKED', hours: 20 }] });
    expect(notificationText(alert, vi)).toEqual({
      title: 'Nguy cơ trễ hạn', content: 'Còn 20 giờ và chưa xong, đang bị chặn. Mở công việc để xem chi tiết.',
    });
    expect(notificationText(alert, en).content)
      .toBe('Due in 20 hours and not finished, blocked by another task. Open the task to review it.');
  });

  it('keeps the general sentence of a deadline alert without reasons that it knows', () => {
    const general = notificationText(risk(null), vi).content;
    expect(general).toBe('Công việc của bạn có nguy cơ trễ hạn. Mở công việc để xem chi tiết.');
    expect(notificationText(risk({ reasons: [] }), vi).content).toBe(general);
    expect(notificationText(risk({ reasons: [{ code: 'SOMEDAY' as never, hours: 1 }] }), vi).content).toBe(general);
  });

  it('counts and names the tasks of a collected deadline alert', () => {
    const task = (key: string) => ({ id: key, workspaceId: 'w', key, title: 'Private', reasons: [] });
    const alert = (total: number, ...keys: string[]) => ({
      type: 'risk.deadline_digest', title: 'Deadlines at risk', content: '3 of your tasks have a deadline risk.',
      details: { tasks: keys.map(task), total },
    });
    expect(notificationText(alert(1, 'T-012'), vi)).toEqual({ title: '1 công việc có nguy cơ trễ hạn', content: 'T-012' });
    expect(notificationText(alert(5, 'T-012', 'T-014'), vi))
      .toEqual({ title: '5 công việc có nguy cơ trễ hạn', content: 'T-012, T-014 và 3 việc khác' });
    expect(notificationText(alert(2, 'T-012', 'T-014'), en))
      .toEqual({ title: '2 tasks may miss their deadlines', content: 'T-012, T-014' });
    expect(notificationText({ ...alert(3), details: null }, en).content).toBe('3 of your tasks have a deadline risk.');
  });

  it('falls back to the server text for an unknown type', () => {
    expect(notificationText({ type: 'system', title: 'Maintenance', content: 'Tonight' }, vi))
      .toEqual({ title: 'Maintenance', content: 'Tonight' });
    expect(notificationText({ type: 'constructor', title: 'A', content: 'B' }, vi)).toEqual({ title: 'A', content: 'B' });
  });
});
