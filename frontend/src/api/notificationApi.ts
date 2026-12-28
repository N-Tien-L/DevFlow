import type { ApiRequest } from './boardApi';
import type {
  MarkAllReadResponse,
  NotificationDigestPreview,
  NotificationMuteState,
  NotificationMuteTarget,
  NotificationPage,
  NotificationPreferences,
  NotificationResponse,
  UnreadCountResponse,
} from '../types/notification';

const notificationPath = '/api/v1/notifications';

export function listNotifications(
  request: ApiRequest,
  page = 0,
  size = 20,
  signal?: AbortSignal
): Promise<NotificationPage> {
  const params = new URLSearchParams({
    page: String(Math.max(0, page)),
    size: String(Math.max(1, Math.min(100, size))),
  });
  return request<NotificationPage>(`/api/v1/notifications?${params.toString()}`, { signal });
}

export function getUnreadCount(
  request: ApiRequest,
  signal?: AbortSignal
): Promise<UnreadCountResponse> {
  return request<UnreadCountResponse>('/api/v1/notifications/unread-count', { signal });
}

export function markAsRead(
  request: ApiRequest,
  id: string,
  signal?: AbortSignal
): Promise<NotificationResponse> {
  return request<NotificationResponse>(`/api/v1/notifications/${encodeURIComponent(id)}/read`, {
    method: 'PATCH',
    signal,
  });
}

export function markAllAsRead(
  request: ApiRequest,
  signal?: AbortSignal
): Promise<MarkAllReadResponse> {
  return request<MarkAllReadResponse>('/api/v1/notifications/read-all', {
    method: 'POST',
    signal,
  });
}

export function getNotificationPreferences(
  request: ApiRequest,
  signal?: AbortSignal,
): Promise<NotificationPreferences> {
  return request(`${notificationPath}/preferences`, { signal });
}

export function saveNotificationPreferences(
  request: ApiRequest,
  { version, zoneId, digestTime, channels, emailLanguage }: NotificationPreferences,
  signal?: AbortSignal,
): Promise<NotificationPreferences> {
  return request(`${notificationPath}/preferences`, {
    method: 'PUT',
    body: JSON.stringify({ version, zoneId, digestTime, channels, emailLanguage }),
    signal,
  });
}

export function getNotificationMute(
  request: ApiRequest,
  { workspaceId, scope, targetId }: NotificationMuteTarget,
  signal?: AbortSignal,
): Promise<NotificationMuteState> {
  const params = new URLSearchParams({ workspaceId, scope, targetId });
  return request(`${notificationPath}/mute?${params}`, { signal });
}

export function setNotificationMute(
  request: ApiRequest,
  { workspaceId, scope, targetId }: NotificationMuteTarget,
  muted: boolean,
  signal?: AbortSignal,
): Promise<void> {
  return request(`${notificationPath}/mute`, {
    method: 'POST',
    body: JSON.stringify({ workspaceId, scope, targetId, muted }),
    signal,
  });
}

export function getNotificationDigestPreview(
  request: ApiRequest,
  signal?: AbortSignal,
): Promise<NotificationDigestPreview> {
  return request(`${notificationPath}/digest/preview`, { signal });
}
