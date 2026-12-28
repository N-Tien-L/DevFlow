import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from '../api/boardApi';
import * as api from '../api/notificationApi';
import type { NotificationResponse } from '../types/notification';
import { useNotificationStore } from './notificationStore';

vi.mock('../api/notificationApi', () => ({
  getUnreadCount: vi.fn(),
  listNotifications: vi.fn(),
  markAsRead: vi.fn(),
  markAllAsRead: vi.fn(),
}));

const dummyRequest = vi.fn() as unknown as ApiRequest;

const sampleItem1: NotificationResponse = {
  id: 'n-1',
  eventId: 'e-1',
  workspaceId: 'w-1',
  type: 'task.created',
  title: 'Task Created',
  content: 'Content 1',
  referenceId: 'ref-1',
  isRead: false,
  createdAt: '2026-11-11T00:00:00Z',
  readAt: null,
};

const sampleItem2: NotificationResponse = {
  id: 'n-2',
  eventId: 'e-2',
  workspaceId: 'w-1',
  type: 'ci.failure_summarized',
  title: 'CI Failure',
  content: 'Content 2',
  referenceId: 'ref-2',
  isRead: false,
  createdAt: '2026-11-11T00:01:00Z',
  readAt: null,
};

describe('notificationStore', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    useNotificationStore.getState().reset();
  });

  it('initializes with default state', () => {
    const state = useNotificationStore.getState();
    expect(state.notifications).toEqual([]);
    expect(state.unreadCount).toBe(0);
    expect(state.isLoading).toBe(false);
    expect(state.isDropdownOpen).toBe(false);
    expect(state.hasMore).toBe(false);
    expect(state.currentPage).toBe(0);
  });

  it('fetches unread count and updates store', async () => {
    vi.mocked(api.getUnreadCount).mockResolvedValueOnce({ count: 7 });

    await useNotificationStore.getState().fetchUnreadCount(dummyRequest);
    expect(useNotificationStore.getState().unreadCount).toBe(7);
    expect(api.getUnreadCount).toHaveBeenCalledWith(dummyRequest);
  });

  it('fetches first page of notifications and updates list', async () => {
    vi.mocked(api.listNotifications).mockResolvedValueOnce({
      content: [sampleItem1],
      page: 0,
      size: 20,
      hasNext: true,
    });

    await useNotificationStore.getState().fetchNotifications(dummyRequest, 0);

    const state = useNotificationStore.getState();
    expect(state.notifications).toEqual([sampleItem1]);
    expect(state.currentPage).toBe(0);
    expect(state.hasMore).toBe(true);
    expect(state.isLoading).toBe(false);
  });

  it('appends notifications on subsequent pages and deduplicates', async () => {
    useNotificationStore.setState({
      notifications: [sampleItem1],
      currentPage: 0,
      hasMore: true,
    });

    vi.mocked(api.listNotifications).mockResolvedValueOnce({
      content: [sampleItem1, sampleItem2], // sampleItem1 is duplicate
      page: 1,
      size: 20,
      hasNext: false,
    });

    await useNotificationStore.getState().fetchNotifications(dummyRequest, 1);

    const state = useNotificationStore.getState();
    expect(state.notifications).toHaveLength(2);
    expect(state.notifications[0].id).toBe('n-1');
    expect(state.notifications[1].id).toBe('n-2');
    expect(state.currentPage).toBe(1);
    expect(state.hasMore).toBe(false);
  });

  it('optimistically marks a notification as read and rolls back on error', async () => {
    useNotificationStore.setState({
      notifications: [sampleItem1, sampleItem2],
      unreadCount: 2,
    });

    vi.mocked(api.markAsRead).mockRejectedValueOnce(new Error('Network error'));

    await expect(
      useNotificationStore.getState().markAsRead(dummyRequest, 'n-1')
    ).rejects.toThrow('Network error');

    // Rolled back
    const state = useNotificationStore.getState();
    expect(state.unreadCount).toBe(2);
    expect(state.notifications[0].isRead).toBe(false);
  });

  it('optimistically marks a notification as read on success', async () => {
    useNotificationStore.setState({
      notifications: [sampleItem1, sampleItem2],
      unreadCount: 2,
    });

    vi.mocked(api.markAsRead).mockResolvedValueOnce({
      ...sampleItem1,
      isRead: true,
      readAt: '2026-11-11T00:05:00Z',
    });

    await useNotificationStore.getState().markAsRead(dummyRequest, 'n-1');

    const state = useNotificationStore.getState();
    expect(state.unreadCount).toBe(1);
    expect(state.notifications[0].isRead).toBe(true);
    expect(state.notifications[1].isRead).toBe(false);
  });

  it('optimistically marks all notifications as read and rolls back on error', async () => {
    useNotificationStore.setState({
      notifications: [sampleItem1, sampleItem2],
      unreadCount: 2,
    });

    vi.mocked(api.markAllAsRead).mockRejectedValueOnce(new Error('Failed to mark all'));

    await expect(
      useNotificationStore.getState().markAllAsRead(dummyRequest)
    ).rejects.toThrow('Failed to mark all');

    const state = useNotificationStore.getState();
    expect(state.unreadCount).toBe(2);
    expect(state.notifications.every((n) => !n.isRead)).toBe(true);
  });

  it('optimistically marks all notifications as read on success', async () => {
    useNotificationStore.setState({
      notifications: [sampleItem1, sampleItem2],
      unreadCount: 2,
    });

    vi.mocked(api.markAllAsRead).mockResolvedValueOnce({ updated: 2 });

    await useNotificationStore.getState().markAllAsRead(dummyRequest);

    const state = useNotificationStore.getState();
    expect(state.unreadCount).toBe(0);
    expect(state.notifications.every((n) => n.isRead)).toBe(true);
  });

  it('adds real-time notification prepending to list and incrementing unreadCount', () => {
    useNotificationStore.setState({
      notifications: [sampleItem1],
      unreadCount: 1,
    });

    useNotificationStore.getState().addRealtimeNotification(sampleItem2);

    const state = useNotificationStore.getState();
    expect(state.notifications).toHaveLength(2);
    expect(state.notifications[0].id).toBe('n-2');
    expect(state.notifications[1].id).toBe('n-1');
    expect(state.unreadCount).toBe(2);
  });

  it('toggles and closes dropdown', () => {
    const store = useNotificationStore.getState();
    expect(store.isDropdownOpen).toBe(false);

    store.toggleDropdown();
    expect(useNotificationStore.getState().isDropdownOpen).toBe(true);

    store.closeDropdown();
    expect(useNotificationStore.getState().isDropdownOpen).toBe(false);

    store.setDropdownOpen(true);
    expect(useNotificationStore.getState().isDropdownOpen).toBe(true);
  });

  describe('answers that arrive late', () => {
    const deferred = <T,>() => {
      let resolve!: (value: T) => void;
      let reject!: (reason: unknown) => void;
      const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail; });
      return { promise, resolve, reject };
    };
    const page = (...content: NotificationResponse[]) => ({ content, page: 0, size: 20, hasNext: false });
    const live = { ...sampleItem2, id: 'n-live', eventId: 'e-live' };
    const store = () => useNotificationStore.getState();
    const ids = () => store().notifications.map((item) => item.id);

    it.each(['markAsRead', 'markAllAsRead'] as const)('a failed %s of one account does not reach the next one', async (action) => {
      const answer = deferred<never>();
      vi.mocked(api[action]).mockReturnValueOnce(answer.promise);
      useNotificationStore.setState({ notifications: [sampleItem1], unreadCount: 1, hasLoaded: true });
      const pending = store()[action](dummyRequest, 'n-1');
      store().reset();
      useNotificationStore.setState({ notifications: [sampleItem2], unreadCount: 1, hasLoaded: true });
      answer.reject(new Error('session changed'));
      await expect(pending).resolves.toBeUndefined();
      expect(ids()).toEqual(['n-2']);
      expect(store().unreadCount).toBe(1);
    });

    it('a list or count of one account does not reach the next one', async () => {
      const list = deferred<ReturnType<typeof page>>();
      const failing = deferred<never>();
      const count = deferred<{ count: number }>();
      vi.mocked(api.listNotifications).mockReturnValueOnce(list.promise).mockReturnValueOnce(failing.promise);
      vi.mocked(api.getUnreadCount).mockReturnValueOnce(count.promise);
      const pending = [store().fetchNotifications(dummyRequest), store().fetchNotifications(dummyRequest, 1), store().fetchUnreadCount(dummyRequest)];
      store().reset();
      list.resolve(page(sampleItem1));
      failing.reject(new Error('session changed'));
      count.resolve({ count: 9 });
      await Promise.all(pending);
      expect(store()).toMatchObject({ notifications: [], unreadCount: 0, hasLoaded: false, error: null });
    });

    it('a failed read takes back only its own flag', async () => {
      const one = deferred<never>();
      vi.mocked(api.markAsRead).mockReturnValueOnce(one.promise);
      vi.mocked(api.listNotifications).mockResolvedValueOnce({ ...page({ ...sampleItem2, id: 'n-3', eventId: 'e-3' }), page: 1 });
      useNotificationStore.setState({ notifications: [sampleItem1], unreadCount: 2, hasLoaded: true, hasMore: true });
      const pending = store().markAsRead(dummyRequest, 'n-1');
      store().addRealtimeNotification(live);
      await store().loadMore(dummyRequest);
      one.reject(new Error('offline'));
      await expect(pending).rejects.toThrow('offline');
      expect(ids()).toEqual(['n-live', 'n-1', 'n-3']);
      expect(store().notifications[1]).toMatchObject({ isRead: false, readAt: null });
      expect(store()).toMatchObject({ unreadCount: 3, currentPage: 1 });
    });

    it('a failed read of everything keeps arrivals and the reads that succeeded', async () => {
      const all = deferred<never>();
      vi.mocked(api.markAllAsRead).mockReturnValueOnce(all.promise);
      useNotificationStore.setState({ notifications: [sampleItem1, sampleItem2], unreadCount: 5 });
      const pending = store().markAllAsRead(dummyRequest);
      store().addRealtimeNotification(live);
      vi.mocked(api.markAsRead).mockResolvedValueOnce(live);
      await store().markAsRead(dummyRequest, 'n-live');
      store().addRealtimeNotification({ ...sampleItem2, isRead: true, readAt: '2026-11-11T01:00:00Z' });
      all.reject(new Error('offline'));
      await expect(pending).rejects.toThrow('offline');
      expect(store().notifications.map((item) => [item.id, item.isRead])).toEqual([['n-live', true], ['n-1', false], ['n-2', true]]);
      expect(store().unreadCount).toBe(4);
    });

    it.each(['an open list', 'a list that was not loaded yet'] as const)('a read of everything leaves a newer row unread that a reload brought meanwhile, with %s', async (start) => {
      const newer = { ...sampleItem2, id: 'n-new', eventId: 'e-new', createdAt: '2026-11-11T00:01:00.5Z' };
      const older = { ...sampleItem1, id: 'n-0', eventId: 'e-0', createdAt: '2026-11-10T00:00:00Z' };
      const all = deferred<never>();
      vi.mocked(api.markAllAsRead).mockReturnValueOnce(all.promise);
      vi.mocked(api.getUnreadCount).mockResolvedValue({ count: 1 });
      const server = page(newer, { ...sampleItem2, isRead: true }, start === 'an open list' ? older : { ...older, isRead: true });
      vi.mocked(api.listNotifications).mockResolvedValue(server);
      useNotificationStore.setState({ notifications: start === 'an open list' ? [sampleItem2] : [], unreadCount: 2, hasLoaded: true });
      const pending = store().markAllAsRead(dummyRequest);
      await store().fetchUnreadCount(dummyRequest);
      await store().fetchNotifications(dummyRequest);
      all.resolve(undefined as never);
      await pending;
      await vi.waitFor(() => expect(store().isLoading).toBe(false));
      expect(store().notifications.map((item) => [item.id, item.isRead])).toEqual([['n-new', false], ['n-2', true], ['n-0', true]]);
      expect(store().unreadCount).toBe(1);
      await store().fetchNotifications(dummyRequest);
      expect(store().notifications[0].isRead).toBe(false);
    });

    it('a failed read does not undo a later successful read of everything', async () => {
      const one = deferred<never>();
      vi.mocked(api.markAsRead).mockReturnValueOnce(one.promise);
      vi.mocked(api.markAllAsRead).mockResolvedValueOnce(undefined as never);
      useNotificationStore.setState({ notifications: [sampleItem1, sampleItem2], unreadCount: 2 });
      const pending = store().markAsRead(dummyRequest, 'n-1');
      await store().markAllAsRead(dummyRequest);
      one.reject(new Error('offline'));
      await pending.catch(() => undefined);
      expect(store().notifications.every((item) => item.isRead)).toBe(true);
      expect(store().unreadCount).toBe(0);
    });

    it('keeps an arrival that the older list does not know, once', async () => {
      const list = deferred<ReturnType<typeof page>>();
      vi.mocked(api.listNotifications).mockReturnValueOnce(list.promise);
      const pending = store().fetchNotifications(dummyRequest);
      store().addRealtimeNotification(live);
      store().addRealtimeNotification(sampleItem2);
      list.resolve(page(sampleItem2, sampleItem1));
      await pending;
      expect(ids()).toEqual(['n-live', 'n-2', 'n-1']);
      // A list asked for later is complete, so nothing older is carried over.
      vi.mocked(api.listNotifications).mockResolvedValueOnce(page(sampleItem1));
      await store().fetchNotifications(dummyRequest);
      expect(ids()).toEqual(['n-1']);
    });

    it('ignores an unread copy of an item that is already read', async () => {
      useNotificationStore.setState({ notifications: [sampleItem1, sampleItem2], unreadCount: 2 });
      vi.mocked(api.markAsRead).mockResolvedValueOnce(sampleItem1);
      await store().markAsRead(dummyRequest, 'n-1');
      store().addRealtimeNotification(sampleItem1);
      vi.mocked(api.listNotifications).mockResolvedValueOnce(page(sampleItem1, sampleItem2));
      await store().fetchNotifications(dummyRequest);
      expect(store().notifications.map((item) => item.isRead)).toEqual([true, false]);
      expect(store().unreadCount).toBe(1);
    });

    it('asks for the count again when an arrival crossed the answer', async () => {
      const count = deferred<{ count: number }>();
      vi.mocked(api.getUnreadCount).mockReturnValueOnce(count.promise).mockResolvedValueOnce({ count: 4 });
      const pending = store().fetchUnreadCount(dummyRequest);
      store().addRealtimeNotification(live);
      count.resolve({ count: 3 });
      await pending;
      expect(store().unreadCount).toBe(4);
    });
  });
});
