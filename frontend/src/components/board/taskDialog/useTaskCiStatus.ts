import { useCallback, useEffect, useState } from 'react';
import { fetchTaskCiStatus } from '../../../api/gitciApi';
import { useAuth } from '../../../auth/AuthProvider';
import type { TaskCiStatus } from '../../../types/gitci';

export interface TaskCiStatusState {
  taskId: string | undefined;
  data: TaskCiStatus | null;
  failed: boolean;
  reload(): void;
}

/** How CI stands for the task. A failed refresh keeps what an earlier answer established. */
export function useTaskCiStatus(workspaceId: string | undefined, taskId: string | undefined, refreshKey: number): TaskCiStatusState {
  const { request } = useAuth();
  const [state, setState] = useState<{ taskId?: string; data: TaskCiStatus | null; failed: boolean }>({ data: null, failed: false });
  const [attempt, setAttempt] = useState(0);
  const reload = useCallback(() => setAttempt((value) => value + 1), []);

  useEffect(() => {
    if (!workspaceId || !taskId) return undefined;
    const controller = new AbortController();
    setState((current) => current.taskId === taskId ? { ...current, failed: false } : { taskId, data: null, failed: false });
    fetchTaskCiStatus(request, workspaceId, taskId, controller.signal).then((data) => {
      if (!controller.signal.aborted) setState({ taskId, data, failed: false });
    }).catch(() => {
      if (!controller.signal.aborted) setState((current) => ({ ...current, taskId, failed: true }));
    });
    return () => controller.abort();
  }, [attempt, refreshKey, request, taskId, workspaceId]);

  const current = state.taskId === taskId;
  return { taskId, data: current ? state.data : null, failed: current && state.failed, reload };
}
