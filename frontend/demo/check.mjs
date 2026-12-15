import test from 'node:test';
import assert from 'node:assert/strict';
import { createDemo } from './fixtures.mjs';

test('secondary views receive shaped data and unknown requests fail explicitly', () => {
  const api = createDemo();
  const get = (path) => api('GET', path, {});
  assert.equal(get('notifications/preferences').channels.ASSIGNMENT.inApp, true);
  assert.ok(get('boards/b-1/tasks/archived').items.length);
  assert.ok(get('boards/b-1/schedule').tasks.length);
  assert.ok(get('gitci/workspaces/w-1/repositories').repositories.length);
  assert.equal(get('unknown'), undefined);
  assert.equal(api('POST', 'auth/login', {}), undefined);
});

test('creating and moving a task updates schedule, search and progress for this demo only', () => {
  const api = createDemo();
  const before = api('GET', 'boards/b-1/progress', {});
  const task = api('POST', 'columns/c-1/tasks', {}, { title: 'Demo test' });
  api('PATCH', 'tasks/' + task.id + '/move', {}, { columnId: 'c-4', position: 0 });
  assert.equal(api('GET', 'boards/b-1/progress', {}).doneTasks, before.doneTasks + 1);
  assert.equal(api('GET', 'workspaces/w-1/tasks/search', { q: 'demo test' }).items[0].status, 'DONE');
  assert.ok(api('GET', 'boards/b-1/schedule', {}).tasks.some((item) => item.id === task.id));
  assert.equal(createDemo()('GET', 'tasks/' + task.id, {}), undefined);
});

test('template checklists and label edits update the task summary', () => {
  const api = createDemo();
  const t = api('POST', 'columns/c-1/tasks/from-template', {}, { templateId: 'tpl-1', title: 'Test' });
  const path = 'tasks/' + t.id;
  const items = api('GET', path + '/checklist-items', {});
  assert.equal(items.length, 2);
  api('PATCH', path + '/checklist-items/' + items[0].id, {}, { completed: true });
  api('PUT', path + '/labels/l-1', {});
  const updated = api('GET', path, {});
  assert.equal(updated.checklistCompleted, 1);
  assert.equal(updated.labels[0].name, 'Thanh toán');
});
