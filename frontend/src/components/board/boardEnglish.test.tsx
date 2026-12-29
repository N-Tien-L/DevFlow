// @vitest-environment jsdom
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { I18nProvider } from '../../i18n/I18nProvider';
import type { TaskDetail } from '../../types/board';
import { TaskDetailModal } from './TaskDetailModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;


const task = {
  id: 'task-1', workspaceId: 'ws-1', boardId: 'board-1', columnId: 'col-1', title: 'Release notes',
  description: null, priority: 'MEDIUM', assigneeId: null, assigneeIds: [], dueDate: null, startDate: null,
  position: 0, version: 1, archived: false, createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
} as unknown as TaskDetail;

describe('board screens in English', () => {
  let root: Root;
  let container: HTMLDivElement;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'dev@devflow.vn', fullName: 'Dev', avatarUrl: null },
      sessionGeneration: 1,
      request: vi.fn(async (path: string) => path === '/api/v1/tasks/task-1'
        ? task
        : { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 }),
    } as unknown as ReturnType<typeof authModule.useAuth>);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.restoreAllMocks();
  });

  const render = async (node: ReactNode) => {
    await act(async () => root.render(<I18nProvider initialLocale="en">{node}</I18nProvider>));
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 20)));
  };

  it('renders the task details in English', async () => {
    await render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);

    for (const text of ['Description', 'Edit title', 'Configure', 'Acceptance criteria', 'Dependencies', 'Drag files here', 'Git and CI',
      'Suggested CI fix', 'This task has no change history yet.']) {
      expect(document.body.textContent).toContain(text);
    }
    expect(document.body.querySelector('[aria-label="Close task details"]')).not.toBeNull();
  });
});
