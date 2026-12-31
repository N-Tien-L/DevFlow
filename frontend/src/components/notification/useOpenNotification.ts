import { useCallback, useEffect, useRef } from 'react';
import { useNavigate } from 'react-router-dom';
import { getTaskDetail } from '../../api/boardApi';
import { useAuth } from '../../auth/AuthProvider';
import type { NotificationResponse } from '../../types/notification';

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const CI_TYPES = new Set(['ci.task_failed', 'ci.failure_summarized']);

/** The task a notification points at, or null when it has none. */
export function notificationTaskId({ referenceId }: NotificationResponse): string | null {
  return referenceId && UUID_PATTERN.test(referenceId) ? referenceId : null;
}

/** Opens the task of a notification, which names the task but not the board that shows it. Rejects when the lookup fails. */
export function useOpenNotification(onOpened?: () => void) {
  const { request } = useAuth();
  const navigate = useNavigate();
  const opening = useRef<AbortController | null>(null);
  const opened = useRef(onOpened);
  opened.current = onOpened;

  const cancel = useCallback(() => opening.current?.abort(), []);
  useEffect(() => cancel, [cancel]);

  const open = useCallback(async (notification: NotificationResponse) => {
    const taskId = notificationTaskId(notification);
    if (!taskId) return;
    cancel();
    const controller = new AbortController();
    opening.current = controller;
    try {
      const task = await getTaskDetail(request, taskId, controller.signal);
      if (controller.signal.aborted) return;
      opened.current?.();
      const tab = CI_TYPES.has(notification.type) ? '&tab=ai' : '';
      navigate(`/boards/${task.boardId}?task=${encodeURIComponent(task.id)}${tab}`);
    } catch (reason) {
      if (!controller.signal.aborted) throw reason;
    }
  }, [cancel, navigate, request]);

  return { open, cancel };
}
