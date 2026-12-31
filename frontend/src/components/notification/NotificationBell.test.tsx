// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { I18nProvider } from '../../i18n/I18nProvider';
import { useNotificationStore } from '../../stores/notificationStore';
import type { NotificationResponse } from '../../types/notification';
import { NotificationBell } from './NotificationBell';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function Location() {
  const { pathname, search } = useLocation();
  return <output>{pathname + search}</output>;
}

const Bell = () => <MemoryRouter initialEntries={['/my-tasks']}><NotificationBell /><Location /></MemoryRouter>;

const sampleNotification: NotificationResponse = {
  id: 'notif-1',
  eventId: 'evt-1',
  workspaceId: 'ws-1',
  type: 'ci.failure_summarized',
  title: 'CI pipeline failed on main',
  content: 'Build 42 failed in test step',
  referenceId: 'task-99',
  isRead: false,
  createdAt: new Date().toISOString(),
  readAt: null,
};

describe('NotificationBell Component', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  const mockRequest = vi.fn().mockResolvedValue({
    content: [sampleNotification],
    page: 0,
    size: 20,
    hasNext: false,
  });

  beforeEach(() => {
    vi.clearAllMocks();
    useNotificationStore.getState().reset();
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'user@devflow.dev', fullName: 'Test User', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: mockRequest as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    if (container && container.parentNode) {
      container.parentNode.removeChild(container);
      container = null;
    }
    vi.restoreAllMocks();
  });

  it('renders bell button without unread badge when unreadCount is 0', async () => {
    useNotificationStore.setState({ unreadCount: 0 });

    await act(async () => {
      root?.render(<Bell />);
    });

    const button = container?.querySelector('#notification-bell-button');
    expect(button).not.toBeNull();
    expect(button?.getAttribute('aria-label')).toBe('Thông báo');

    // Badge should not be rendered
    const badge = button?.querySelector('span[aria-hidden="true"]');
    expect(badge).toBeNull();
  });

  it('renders badge with count when unreadCount > 0', async () => {
    useNotificationStore.setState({ unreadCount: 4 });

    await act(async () => {
      root?.render(<Bell />);
    });

    const button = container?.querySelector('#notification-bell-button');
    expect(button?.getAttribute('aria-label')).toBe('Thông báo (4 chưa đọc)');

    const badge = button?.querySelector('span[aria-hidden="true"]');
    expect(badge?.textContent).toBe('4');
  });

  it('renders 99+ when unreadCount exceeds 99', async () => {
    useNotificationStore.setState({ unreadCount: 150 });

    await act(async () => {
      root?.render(<Bell />);
    });

    const button = container?.querySelector('#notification-bell-button');
    const badge = button?.querySelector('span[aria-hidden="true"]');
    expect(badge?.textContent).toBe('99+');
  });

  it('allows marking visible items as read without a realtime count and reports failure', async () => {
    useNotificationStore.setState({
      isDropdownOpen: true, hasLoaded: true, unreadCount: 0, notifications: [sampleNotification],
    });
    await act(async () => { root?.render(<Bell />); });
    const action = Array.from(container!.querySelectorAll('button')).find((button) =>
      button.textContent?.includes('Đánh dấu tất cả đã đọc'))!;
    expect(action.disabled).toBe(false);
    mockRequest.mockRejectedValueOnce(new Error('offline'));
    await act(async () => action.click());
    expect(container!.querySelector('[role="alert"]')?.textContent).toContain('Không thể đánh dấu');
    expect(action.disabled).toBe(false);
    await act(async () => action.click());
    expect(action.disabled).toBe(true);
    expect(container!.querySelector('[role="alert"]')).toBeNull();
  });

  it('toggles dropdown when clicked', async () => {
    useNotificationStore.setState({
      notifications: [sampleNotification],
      unreadCount: 1,
      isDropdownOpen: false,
    });

    await act(async () => {
      root?.render(<Bell />);
    });

    const button = container?.querySelector('#notification-bell-button') as HTMLButtonElement;
    expect(container?.querySelector('[role="region"]')).toBeNull();

    await act(async () => {
      button.click();
    });

    const dropdown = container?.querySelector('[role="region"]');
    expect(dropdown).not.toBeNull();
    expect(dropdown?.textContent).toContain('Thông báo');
    expect(dropdown?.textContent).toContain('Đã phân tích lỗi CI');
    expect(dropdown?.textContent).toContain('Build 42 failed in test step');
  });

  it('offers a close control and restores focus to the bell', async () => {
    useNotificationStore.setState({ isDropdownOpen: true, hasLoaded: true });
    await act(async () => { root?.render(<Bell />); });
    const close = container?.querySelector<HTMLButtonElement>('button[aria-label="Đóng thông báo"]');
    expect(close).toBeTruthy();
    await act(async () => close?.click());
    expect(container?.querySelector('[role="region"]')).toBeNull();
    expect(document.activeElement).toBe(container?.querySelector('#notification-bell-button'));
  });

  it('closes dropdown on Escape key', async () => {
    useNotificationStore.setState({
      notifications: [sampleNotification],
      unreadCount: 1,
      isDropdownOpen: true,
    });

    await act(async () => {
      root?.render(<Bell />);
    });

    expect(container?.querySelector('[role="region"]')).not.toBeNull();

    await act(async () => {
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    });

    expect(useNotificationStore.getState().isDropdownOpen).toBe(false);
  });

  it('fetches notifications only once when API returns empty list', async () => {
    mockRequest.mockResolvedValue({
      content: [],
      page: 0,
      size: 20,
      hasNext: false,
    });

    useNotificationStore.setState({ isDropdownOpen: true });

    await act(async () => {
      root?.render(<Bell />);
    });

    // Wait a microtask flush to ensure no re-fetch loop occurs
    await act(async () => {
      await Promise.resolve();
    });

    expect(mockRequest).toHaveBeenCalledTimes(1);
    expect(container?.textContent).toContain('Bạn chưa có thông báo nào');
  });

  it('does not loop fetches when API returns an error', async () => {
    mockRequest.mockRejectedValue(new Error('Network down'));

    useNotificationStore.setState({ isDropdownOpen: true });

    await act(async () => {
      root?.render(<Bell />);
    });

    await act(async () => {
      await Promise.resolve();
    });

    expect(mockRequest).toHaveBeenCalledTimes(1);
    expect(container?.textContent).toContain('Network down');
  });

  it('closes dropdown cleanly when bell button is clicked while open (no double-toggle)', async () => {
    useNotificationStore.setState({
      notifications: [sampleNotification],
      hasLoaded: true,
      unreadCount: 1,
      isDropdownOpen: true,
    });

    await act(async () => {
      root?.render(<Bell />);
    });

    const button = container?.querySelector('#notification-bell-button') as HTMLButtonElement;
    expect(container?.querySelector('[role="region"]')).not.toBeNull();

    // Simulate real browser sequence: mousedown on button, then click on button
    await act(async () => {
      button.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
      button.click();
    });

    expect(useNotificationStore.getState().isDropdownOpen).toBe(false);
    expect(container?.querySelector('[role="region"]')).toBeNull();
  });

  it('opens a task on its board only for valid UUID referenceIds', async () => {
    const taskUuid = '11111111-2222-3333-4444-555555555555';
    mockRequest.mockResolvedValue({ id: taskUuid, boardId: 'board-7' });
    const linkedNotif: NotificationResponse = {
      ...sampleNotification,
      id: 'notif-uuid',
      referenceId: taskUuid,
      isRead: true,
    };
    const nonUuidNotif: NotificationResponse = {
      ...sampleNotification,
      id: 'notif-pipe',
      title: 'Pipeline alert',
      referenceId: 'pipe-999',
      isRead: true,
    };

    useNotificationStore.setState({
      notifications: [nonUuidNotif, linkedNotif],
      hasLoaded: true,
      unreadCount: 0,
      isDropdownOpen: true,
    });

    await act(async () => {
      root?.render(<Bell />);
    });

    const items = container?.querySelectorAll('[role="button"]') ?? [];
    await act(async () => {
      (items[0] as HTMLElement).click();
    });
    expect(mockRequest).not.toHaveBeenCalled();
    expect(container?.querySelector('output')?.textContent).toBe('/my-tasks');

    await act(async () => {
      (items[1] as HTMLElement).click();
    });
    expect(container?.querySelector('output')?.textContent).toBe(`/boards/board-7?task=${taskUuid}&tab=ai`);
    expect(useNotificationStore.getState().isDropdownOpen).toBe(false);
  });

  it('navigates to the referenced task for a comment mention notification', async () => {
    const taskUuid = '99999999-2222-3333-4444-555555555555';
    mockRequest.mockResolvedValue({ id: taskUuid, boardId: 'board-7' });
    useNotificationStore.setState({
      notifications: [{
        ...sampleNotification,
        id: 'notif-mention',
        type: 'task.comment_mentioned',
        title: 'Comment mention',
        content: 'You were mentioned in a comment on T-007: @Alice please review',
        referenceId: taskUuid,
        isRead: false,
      }],
      hasLoaded: true,
      unreadCount: 1,
      isDropdownOpen: true,
    });

    await act(async () => {
      root?.render(<Bell />);
    });

    const item = container?.querySelector('[role="button"]');
    await act(async () => {
      (item as HTMLElement).click();
    });

    expect(container?.querySelector('output')?.textContent).toBe(`/boards/board-7?task=${taskUuid}`);
    expect(useNotificationStore.getState().isDropdownOpen).toBe(false);
  });

  it('keeps the list open and says so when the task cannot be opened', async () => {
    mockRequest.mockRejectedValue(new Error('gone'));
    useNotificationStore.setState({
      notifications: [{ ...sampleNotification, referenceId: '99999999-2222-3333-4444-555555555555', isRead: true }],
      hasLoaded: true, isDropdownOpen: true,
    });
    await act(async () => { root?.render(<Bell />); });
    await act(async () => container!.querySelector<HTMLElement>('[role="button"]')!.click());

    expect(container!.querySelector('[role="alert"]')?.textContent).toContain('Không mở được công việc này');
    expect(container?.querySelector('output')?.textContent).toBe('/my-tasks');
  });

  it('filters notifications by unread, mention, and CI/PR tabs while preserving authoritative unread count (PR-4)', async () => {
    const mentionItem: NotificationResponse = {
      ...sampleNotification,
      id: 'notif-mention',
      eventId: 'evt-mention',
      type: 'task.comment_mentioned',
      title: 'Comment mention',
      content: 'You were mentioned in a comment on T-012: please review',
      isRead: false,
    };
    const readCiItem: NotificationResponse = {
      ...sampleNotification,
      id: 'notif-ci-read',
      eventId: 'evt-ci-read',
      type: 'ci.failure_summarized',
      title: 'CI failure analyzed',
      isRead: true,
    };
    useNotificationStore.setState({
      notifications: [mentionItem, readCiItem],
      hasLoaded: true,
      unreadCount: 1,
      isDropdownOpen: true,
    });

    await act(async () => {
      root?.render(<Bell />);
    });

    expect(container?.querySelectorAll('[role="button"]').length).toBe(2);

    const unreadTab = container?.querySelector<HTMLButtonElement>('[data-testid="inbox-filter-unread"]');
    await act(async () => unreadTab?.click());
    expect(container?.querySelectorAll('[role="button"]').length).toBe(1);
    expect(container?.textContent).toContain('Bạn được nhắc tên trong một bình luận ở T-012: please review');

    const ciTab = container?.querySelector<HTMLButtonElement>('[data-testid="inbox-filter-ci"]');
    await act(async () => ciTab?.click());
    expect(container?.querySelectorAll('[role="button"]').length).toBe(1);
    expect(container?.textContent).toContain('Đã phân tích lỗi CI');

    const mentionTab = container?.querySelector<HTMLButtonElement>('[data-testid="inbox-filter-mention"]');
    await act(async () => mentionTab?.click());
    expect(container?.querySelectorAll('[role="button"]').length).toBe(1);
    expect(container?.textContent).toContain('Bạn được nhắc tên trong một bình luận ở T-012: please review');
  });

  it('lists a failed CI run of a task under the CI/PR tab', async () => {
    useNotificationStore.setState({
      notifications: [{ ...sampleNotification, type: 'ci.task_failed', title: 'CI pipeline failed' }],
      hasLoaded: true,
      unreadCount: 1,
      isDropdownOpen: true,
    });
    await act(async () => { root?.render(<Bell />); });

    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="inbox-filter-ci"]')?.click());
    expect(container?.textContent).toContain('CI thất bại');
    expect(container?.querySelector('[role="button"] .text-rose-600')).not.toBeNull();
  });

  it('shows a notification in English when the interface is English', async () => {
    useNotificationStore.setState({
      notifications: [{
        ...sampleNotification, type: 'TASK_ASSIGNED', title: 'Task assigned', content: 'You were assigned to a task.',
      }],
      hasLoaded: true,
      isDropdownOpen: true,
    });
    await act(async () => { root?.render(<I18nProvider initialLocale="en"><Bell /></I18nProvider>); });

    expect(container!.textContent).toContain('Mark all as read');
    expect(container!.textContent).toContain('Unread');
    expect(container!.textContent).not.toMatch(/[ạảấầậắặẹếềệịọốồộớờợụứừựđ]/i);
    const item = container!.querySelector('[role="button"]')!;
    expect(item.getAttribute('aria-label')).toBe('Unread: Task assigned to you');
    expect(item.textContent).toContain('A task has been assigned to you.');
    expect(item.textContent).toContain('Just now');
  });

  it('deduplicates replayed realtime notifications by eventId without inflating unreadCount (PR-4)', () => {
    const store = useNotificationStore.getState();
    store.addRealtimeNotification({ ...sampleNotification, id: 'notif-a', eventId: 'evt-shared', isRead: false });
    expect(useNotificationStore.getState().notifications.length).toBe(1);
    expect(useNotificationStore.getState().unreadCount).toBe(1);

    // Replayed event with same eventId after STOMP reconnect
    store.addRealtimeNotification({ ...sampleNotification, id: 'notif-b', eventId: 'evt-shared', isRead: false });
    expect(useNotificationStore.getState().notifications.length).toBe(1);
    expect(useNotificationStore.getState().unreadCount).toBe(1);
  });
});
