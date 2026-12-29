import { create } from 'zustand';
import type { ApiRequest } from '../api/boardApi';
import {
  getUnreadCount,
  listNotifications,
  markAllAsRead as markAllAsReadApi,
  markAsRead as markAsReadApi,
} from '../api/notificationApi';
import type { NotificationResponse } from '../types/notification';

export interface NotificationState {
  notifications: NotificationResponse[];
  unreadCount: number;
  hasLoaded: boolean;
  isLoading: boolean;
  isLoadingMore: boolean;
  hasMore: boolean;
  currentPage: number;
  isDropdownOpen: boolean;
  /** Empty when the failure has no message of its own. */
  error: string | null;

  // Actions
  fetchNotifications: (request: ApiRequest, page?: number) => Promise<void>;
  fetchUnreadCount: (request: ApiRequest) => Promise<void>;
  loadMore: (request: ApiRequest) => Promise<void>;
  markAsRead: (request: ApiRequest, id: string) => Promise<void>;
  markAllAsRead: (request: ApiRequest) => Promise<void>;
  addRealtimeNotification: (notification: NotificationResponse) => void;
  markStale: () => void;
  toggleDropdown: () => void;
  closeDropdown: () => void;
  setDropdownOpen: (open: boolean) => void;
  reset: () => void;
}

const initialState = {
  notifications: [] as NotificationResponse[],
  unreadCount: 0,
  hasLoaded: false,
  isLoading: false,
  isLoadingMore: false,
  hasMore: false,
  currentPage: 0,
  isDropdownOpen: false,
  error: null as string | null,
};

/** Asking again this often is enough; after that the last answer is taken. */
const COUNT_ATTEMPTS = 3;

// Request bookkeeping that no component renders. `reset` clears all of it.
/** Advanced by `reset`: an answer from an earlier generation belongs to another session. */
let generation = 0;
/** Reads the server is known to have. A failed request must not take these back. */
const confirmedReads = new Set<string>();
/** One set per running request, filled with the ids that arrive live meanwhile. */
const arrivalLogs = new Set<Set<string>>();
let listSequence = 0;
let countSequence = 0;
let appliedCount = 0;
/** Advanced by every local change of the count, so a crossing answer is noticed. */
let countChanges = 0;

const sameNotification = (left: NotificationResponse, right: NotificationResponse) =>
  left.id === right.id || (Boolean(left.eventId) && left.eventId === right.eventId);

const asRead = (item: NotificationResponse, readAt: string | null): NotificationResponse =>
  item.isRead ? item : { ...item, isRead: true, readAt };

/** A server copy can be older than a read made here, so a read never turns back into unread. */
function keepReads(incoming: NotificationResponse[], known: NotificationResponse[]) {
  return incoming.map((item) => {
    if (item.isRead) {
      confirmedReads.add(item.id);
      return item;
    }
    const local = known.find((candidate) => sameNotification(candidate, item));
    return local?.isRead || confirmedReads.has(item.id) ? asRead(item, local?.readAt ?? null) : item;
  });
}

export const useNotificationStore = create<NotificationState>((set, get) => ({
  ...initialState,

  fetchUnreadCount: async (request: ApiRequest) => {
    const session = generation;
    try {
      for (let attempt = 1; attempt <= COUNT_ATTEMPTS; attempt += 1) {
        const sequence = ++countSequence;
        const changes = countChanges;
        const res = await getUnreadCount(request);
        if (session !== generation || sequence < appliedCount) return;
        // Something changed here while the answer was on its way, so it may be out of date.
        if (changes !== countChanges && attempt < COUNT_ATTEMPTS) continue;
        appliedCount = sequence;
        set({ unreadCount: Math.max(0, res.count) });
        return;
      }
    } catch {
      // Retain current count on transient network error
    }
  },

  fetchNotifications: async (request: ApiRequest, page = 0) => {
    const session = generation;
    const isFirstPage = page === 0;
    // A new first page starts the list over, so it also outdates the pages asked for before.
    if (isFirstPage) listSequence += 1;
    const sequence = listSequence;
    const isCurrent = () => session === generation && sequence === listSequence;
    const arrivals = new Set<string>();
    arrivalLogs.add(arrivals);
    if (isFirstPage) {
      set({ isLoading: true, isLoadingMore: false, error: null });
    } else {
      set({ isLoadingMore: true, error: null });
    }

    try {
      const res = await listNotifications(request, page, 20);
      if (!isCurrent()) return;
      const known = get().notifications;
      const content = keepReads(res.content, known);
      if (isFirstPage) {
        const missing = known.filter(
          (item) => arrivals.has(item.id) && !content.some((other) => sameNotification(item, other)),
        );
        set({
          notifications: [...missing, ...content],
          currentPage: res.page,
          hasMore: res.hasNext,
          hasLoaded: true,
          isLoading: false,
        });
      } else {
        const newItems = content.filter((item) => !known.some((other) => sameNotification(item, other)));
        set({
          notifications: [...known, ...newItems],
          currentPage: res.page,
          hasMore: res.hasNext,
          isLoadingMore: false,
        });
      }
    } catch (err) {
      if (!isCurrent()) return;
      set({
        error: err instanceof Error ? err.message : '',
        isLoading: false,
        isLoadingMore: false,
      });
    } finally {
      arrivalLogs.delete(arrivals);
    }
  },

  loadMore: async (request: ApiRequest) => {
    const { isLoading, isLoadingMore, hasMore, currentPage, fetchNotifications } = get();
    if (isLoading || isLoadingMore || !hasMore) return;
    await fetchNotifications(request, currentPage + 1);
  },

  markAsRead: async (request: ApiRequest, id: string) => {
    const session = generation;
    const target = get().notifications.find((n) => n.id === id);

    // If item not found or already read, no-op
    if (!target || target.isRead) return;

    // Optimistic update
    const countBefore = appliedCount;
    countChanges += 1;
    set((state) => ({
      notifications: state.notifications.map((n) => (n.id === id ? asRead(n, new Date().toISOString()) : n)),
      unreadCount: Math.max(0, state.unreadCount - 1),
    }));

    try {
      await markAsReadApi(request, id);
      if (session !== generation) return;
      confirmedReads.add(id);
    } catch (err) {
      if (session !== generation) return;
      // The item was read by another way in the meantime, so there is nothing to take back.
      if (confirmedReads.has(id)) return;
      countChanges += 1;
      set((state) => ({
        notifications: state.notifications.map((n) => (n.id === id ? { ...n, isRead: false, readAt: null } : n)),
        unreadCount: countBefore === appliedCount ? state.unreadCount + 1 : state.unreadCount,
      }));
      throw err;
    } finally {
      // A count that arrived meanwhile may or may not include this read.
      if (session === generation && countBefore !== appliedCount) void get().fetchUnreadCount(request);
    }
  },

  markAllAsRead: async (request: ApiRequest) => {
    const session = generation;
    const { notifications: before, unreadCount: prevCount } = get();
    const changed = new Set(before.filter((n) => !n.isRead).map((n) => n.id));

    if (prevCount <= 0 && changed.size === 0) return;

    // Optimistic update
    const nowIso = new Date().toISOString();
    const countBefore = appliedCount;
    const arrivals = new Set<string>();
    arrivalLogs.add(arrivals);
    countChanges += 1;
    set({ notifications: before.map((n) => asRead(n, nowIso)), unreadCount: 0 });

    try {
      await markAllAsReadApi(request);
      if (session !== generation) return;
      const knownBefore = new Set(before.map((n) => n.id));
      knownBefore.forEach((id) => confirmedReads.add(id));
      // The socket can miss a notification that a reload then brings. Only what was not created after
      // the newest one shown at the click is known to be covered by this request.
      const newest = Math.max(...before.map((n) => Date.parse(n.createdAt)));
      const maybeNewer = (n: NotificationResponse) => !n.isRead && !knownBefore.has(n.id) && !(Date.parse(n.createdAt) < newest);
      const reloadList = before.length === 0 && get().notifications.some((n) => !arrivals.has(n.id) && maybeNewer(n));
      countChanges += 1;
      set((state) => {
        // A single read that failed meanwhile was turned back; this request covers it as well.
        const turnedBack = state.notifications.filter((n) => !n.isRead && knownBefore.has(n.id)).length;
        return {
          notifications: state.notifications.map((n) => {
            if (arrivals.has(n.id) || maybeNewer(n)) return n;
            confirmedReads.add(n.id);
            return asRead(n, nowIso);
          }),
          unreadCount: Math.max(0, state.unreadCount - (countBefore === appliedCount ? turnedBack : 0)),
        };
      });
      // Nothing to compare with, so ask which of these rows the request covered.
      if (reloadList) void get().fetchNotifications(request);
    } catch (err) {
      if (session !== generation) return;
      const confirmed = [...changed].filter((id) => confirmedReads.has(id));
      confirmed.forEach((id) => changed.delete(id));
      countChanges += 1;
      set((state) => ({
        notifications: state.notifications.map((n) =>
          changed.has(n.id) ? { ...n, isRead: false, readAt: null } : n
        ),
        unreadCount: countBefore === appliedCount
          ? state.unreadCount + Math.max(0, prevCount - confirmed.length)
          : state.unreadCount,
      }));
      throw err;
    } finally {
      arrivalLogs.delete(arrivals);
      if (session === generation && countBefore !== appliedCount) void get().fetchUnreadCount(request);
    }
  },

  addRealtimeNotification: (incoming: NotificationResponse) => {
    const { notifications, unreadCount } = get();
    const [notification] = keepReads([incoming], notifications);
    const existingIndex = notifications.findIndex((n) => sameNotification(n, notification));
    arrivalLogs.forEach((log) => log.add(notification.id));
    countChanges += 1;

    if (existingIndex !== -1) {
      const oldItem = notifications[existingIndex];
      const updated = [...notifications];
      updated[existingIndex] = notification;
      const nowRead = notification.isRead && !oldItem.isRead;
      set({ notifications: updated, unreadCount: nowRead ? Math.max(0, unreadCount - 1) : unreadCount });
      return;
    }

    set({
      notifications: [notification, ...notifications],
      unreadCount: notification.isRead ? unreadCount : unreadCount + 1,
    });
  },

  markStale: () => {
    set({ hasLoaded: false });
  },

  toggleDropdown: () => {
    set((state) => ({ isDropdownOpen: !state.isDropdownOpen }));
  },

  closeDropdown: () => {
    set({ isDropdownOpen: false });
  },

  setDropdownOpen: (open: boolean) => {
    set({ isDropdownOpen: open });
  },

  reset: () => {
    generation += 1;
    confirmedReads.clear();
    arrivalLogs.clear();
    set(initialState);
  },
}));
