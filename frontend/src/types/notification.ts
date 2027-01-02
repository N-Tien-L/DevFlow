import type { RiskReason } from './risk';

/** One task of a collected deadline alert, as it was when the alert was sent. */
export interface NotificationTask {
  id: string;
  workspaceId: string;
  key: string;
  title: string;
  reasons: RiskReason[];
}

/** The facts of a deadline alert. The sentence is written here, in the language of the reader. */
export interface NotificationDetails {
  reasons?: RiskReason[] | null;
  /** At most 10 of `total`. Only in a collected alert. */
  tasks?: NotificationTask[] | null;
  total?: number | null;
}

export interface NotificationResponse {
  id: string;
  eventId: string;
  /** Null for a collected alert about tasks of several workspaces. */
  workspaceId: string | null;
  type: string;
  title: string;
  content: string;
  referenceId: string | null;
  isRead: boolean;
  createdAt: string;
  readAt: string | null;
  details?: NotificationDetails | null;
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
