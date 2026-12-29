// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { I18nProvider, LOCALE_STORAGE_KEY } from '../../i18n/I18nProvider';
import type { WorkspaceMember } from '../../types/board';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function makeMembers(count: number): Map<string, WorkspaceMember> {
  const map = new Map<string, WorkspaceMember>();
  for (let i = 1; i <= count; i += 1) {
    map.set(`user-${i}`, {
      userId: `user-${i}`,
      fullName: `Member ${i}`,
      role: 'MEMBER',
      avatarUrl: null,
    });
  }
  return map;
}

describe('AssigneeAvatarStack', () => {
  let container: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => {
      root.unmount();
    });
    container.remove();
    window.localStorage.removeItem(LOCALE_STORAGE_KEY);
  });

  it('renders localized unassigned indicator in vi and en, and hides when hideEmpty=true', () => {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, 'vi');
    act(() => {
      root.render(
        <I18nProvider>
          <AssigneeAvatarStack assigneeIds={[]} />
        </I18nProvider>,
      );
    });
    expect(container.querySelector('[data-testid="assignee-empty"]')?.textContent).toContain('Chưa giao');

    act(() => {
      root.unmount();
    });
    root = createRoot(container);
    window.localStorage.setItem(LOCALE_STORAGE_KEY, 'en');
    act(() => {
      root.render(
        <I18nProvider>
          <AssigneeAvatarStack assigneeIds={[]} />
        </I18nProvider>,
      );
    });
    expect(container.querySelector('[data-testid="assignee-empty"]')?.textContent).toContain('Unassigned');

    act(() => {
      root.render(
        <I18nProvider>
          <AssigneeAvatarStack assigneeIds={[]} hideEmpty />
        </I18nProvider>,
      );
    });
    expect(container.firstChild).toBeNull();
  });

  it('renders up to 3 avatars and +N overflow with theme-aware surface ring for 4..10 assignees', () => {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, 'en');
    const membersById = makeMembers(10);
    const ids = Array.from({ length: 10 }, (_, i) => `user-${i + 1}`);

    act(() => {
      root.render(
        <I18nProvider>
          <AssigneeAvatarStack
            assigneeIds={ids}
            membersById={membersById}
            currentUserId="user-1"
          />
        </I18nProvider>,
      );
    });

    const stack = container.querySelector('[data-testid="assignee-avatar-stack"]');
    expect(stack?.getAttribute('aria-label')).toContain('Assignees: Member 1 (Me), Member 2');
    expect(container.querySelector('[data-testid="assignee-avatar-overflow"]')?.textContent).toBe('+7');
    expect(stack?.innerHTML).toContain('ring-[var(--df-surface)]');
    expect(stack?.innerHTML).not.toContain('ring-white');
  });

  it('renders compact single assignee with screen-reader label', () => {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, 'vi');
    const membersById = makeMembers(1);

    act(() => {
      root.render(
        <I18nProvider>
          <AssigneeAvatarStack
            assigneeIds={['user-1']}
            membersById={membersById}
            currentUserId="user-1"
            compact
          />
        </I18nProvider>,
      );
    });

    const stack = container.querySelector('[data-testid="assignee-avatar-stack"]');
    expect(stack?.getAttribute('aria-label')).toBe('Người phụ trách: Member 1 (Tôi)');
  });
});
