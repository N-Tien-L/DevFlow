import { describe, expect, it, vi } from 'vitest';
import {
  getNotificationDigestPreview,
  getNotificationMute,
  getNotificationPreferences,
  saveNotificationPreferences,
  setNotificationMute,
  getUnreadCount,
  listNotifications,
  markAllAsRead,
  markAsRead,
} from './notificationApi';
import type { ApiRequest } from './boardApi';

describe('notificationApi', () => {
  it('calls listNotifications with default page and size params', async () => {
    const mockRequest = vi.fn().mockResolvedValue({
      content: [],
      page: 0,
      size: 20,
      hasNext: false,
    }) as unknown as ApiRequest;

    const result = await listNotifications(mockRequest);
    expect(mockRequest).toHaveBeenCalledWith('/api/v1/notifications?page=0&size=20', {
      signal: undefined,
    });
    expect(result.content).toEqual([]);
  });

  it('calls listNotifications with custom page and size bounds', async () => {
    const mockRequest = vi.fn().mockResolvedValue({
      content: [],
      page: 2,
      size: 50,
      hasNext: true,
    }) as unknown as ApiRequest;

    await listNotifications(mockRequest, 2, 50);
    expect(mockRequest).toHaveBeenCalledWith('/api/v1/notifications?page=2&size=50', {
      signal: undefined,
    });
  });

  it('calls getUnreadCount', async () => {
    const mockRequest = vi.fn().mockResolvedValue({ count: 5 }) as unknown as ApiRequest;

    const result = await getUnreadCount(mockRequest);
    expect(mockRequest).toHaveBeenCalledWith('/api/v1/notifications/unread-count', {
      signal: undefined,
    });
    expect(result.count).toBe(5);
  });

  it('calls markAsRead with PATCH method', async () => {
    const mockResponse = {
      id: 'notif-123',
      eventId: 'evt-1',
      workspaceId: 'ws-1',
      type: 'task.created',
      title: 'New Task',
      content: 'Task content',
      referenceId: 'task-1',
      isRead: true,
      createdAt: '2026-11-11T00:00:00Z',
      readAt: '2026-11-11T00:01:00Z',
    };
    const mockRequest = vi.fn().mockResolvedValue(mockResponse) as unknown as ApiRequest;

    const result = await markAsRead(mockRequest, 'notif-123');
    expect(mockRequest).toHaveBeenCalledWith('/api/v1/notifications/notif-123/read', {
      method: 'PATCH',
      signal: undefined,
    });
    expect(result.isRead).toBe(true);
  });

  it('calls markAllAsRead with POST method', async () => {
    const mockRequest = vi.fn().mockResolvedValue({ updated: 3 }) as unknown as ApiRequest;

    const result = await markAllAsRead(mockRequest);
    expect(mockRequest).toHaveBeenCalledWith('/api/v1/notifications/read-all', {
      method: 'POST',
      signal: undefined,
    });
    expect(result.updated).toBe(3);
  });
});

describe('notification settings API', () => {
  it('uses the preferences and preview endpoints and forwards cancellation', async () => {
    const mockRequest = vi.fn();
    const request = mockRequest as unknown as ApiRequest;
    const { signal } = new AbortController();
    const channel = { inApp: true, email: 'OFF' } as const;
    const preferences = {
      version: 0, zoneId: 'UTC', digestTime: '08:00',
      channels: {
        ASSIGNMENT: channel, COMMENT: channel, MENTION: channel, CI_FAILURE: channel, DEADLINE_RISK: channel,
      },
    };
    mockRequest.mockResolvedValueOnce(preferences).mockResolvedValueOnce({ ...preferences, version: 1 });

    expect(await getNotificationPreferences(request, signal)).toEqual(preferences);
    expect(await saveNotificationPreferences(request, preferences, signal)).toMatchObject({ version: 1 });
    await getNotificationDigestPreview(request, signal);

    expect(mockRequest).toHaveBeenNthCalledWith(1, '/api/v1/notifications/preferences', { signal });
    expect(mockRequest).toHaveBeenNthCalledWith(2, '/api/v1/notifications/preferences', {
      method: 'PUT', body: JSON.stringify(preferences), signal,
    });
    expect(mockRequest).toHaveBeenNthCalledWith(3, '/api/v1/notifications/digest/preview', { signal });
  });

  it('sends only the scope identifiers and desired mute state', async () => {
    const mockRequest = vi.fn();
    const request = mockRequest as unknown as ApiRequest;
    const { signal } = new AbortController();
    const target = { workspaceId: 'workspace-id', scope: 'TASK', targetId: 'task & id' } as const;
    mockRequest.mockResolvedValueOnce({ muted: false, effectiveMuted: true });

    expect(await getNotificationMute(request, target, signal)).toEqual({ muted: false, effectiveMuted: true });
    await setNotificationMute(request, target, false, signal);

    const [url] = mockRequest.mock.calls[0];
    const parsed = new URL(url, 'https://devflow.example');
    expect(parsed.pathname).toBe('/api/v1/notifications/mute');
    const query: Record<string, string> = {};
    parsed.searchParams.forEach((value, key) => { query[key] = value; });
    expect(query).toEqual(target);
    expect(mockRequest.mock.calls[0][1]).toEqual({ signal });
    expect(mockRequest).toHaveBeenNthCalledWith(2, '/api/v1/notifications/mute', {
      method: 'POST', body: JSON.stringify({ ...target, muted: false }), signal,
    });
  });
});
