export interface NotificationResponse {
  id: string;
  eventId: string;
  workspaceId: string;
  type: string;
  title: string;
  content: string;
  referenceId: string | null;
  isRead: boolean;
  createdAt: string;
  readAt: string | null;
}

export interface NotificationPage {
  content: NotificationResponse[];
  page: number;
  size: number;
  hasNext: boolean;
}

export interface UnreadCountResponse {
  count: number;
}

export interface MarkAllReadResponse {
  updated: number;
}

export const notificationCategories = ['ASSIGNMENT', 'COMMENT', 'MENTION', 'CI_FAILURE', 'DEADLINE_RISK'] as const;
export type NotificationCategory = (typeof notificationCategories)[number];
export type NotificationEmailMode = 'OFF' | 'IMMEDIATE' | 'DAILY';

export interface NotificationChannelPreference {
  inApp: boolean;
  email: NotificationEmailMode;
}

export interface NotificationPreferences {
  version: number;
  zoneId: string;
  digestTime: string;
  channels: Record<NotificationCategory, NotificationChannelPreference>;
  emailLanguage?: 'vi' | 'en';
}

export interface NotificationMuteTarget {
  workspaceId: string;
  scope: 'BOARD' | 'TASK';
  targetId: string;
}

export interface NotificationMuteState {
  muted: boolean;
  effectiveMuted: boolean;
}

export interface NotificationDigestPreview {
  zoneId: string;
  localDate: string;
  scheduledAt: string;
  total: number;
  items: {
    category: NotificationCategory;
    occurredAt: string;
    workspaceId: string;
    taskId: string;
  }[];
  truncated: boolean;
}
