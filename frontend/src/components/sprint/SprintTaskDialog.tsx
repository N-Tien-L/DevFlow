import { lazy, Suspense, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { getBoardBacklog, listTasks, moveTask } from '../../api/boardApi';
import { useAuth } from '../../auth/AuthProvider';
import { boardCrudErrorMessage } from '../../board/boardValidation';
import type { BacklogTaskItem, BoardResponse, SprintResponse, WorkspaceSummary } from '../../types/board';
import { useStableT } from '../../utils/useStableT';
import { WorkspaceListContext } from '../layout/workspaceList';
import { LoadingSpinner } from '../common/UiPrimitives';

const TaskDetailModal = lazy(() => import('../board/TaskDetailModal').then((module) => ({ default: module.TaskDetailModal })));

/** Counters that make the dialog read one of its parts again. */
export interface DialogVersions {
  detail: number;
  comments: number;
  checklist: number;
  attachments: number;
  links: number;
  git: number;
  labels: number;
}

interface SprintTaskDialogProps {
  board: BoardResponse;
  sprints: readonly SprintResponse[];
  taskId: string;
  order: string[];
  canEdit: boolean;
  remoteDeleted: boolean;
  versions: DialogVersions;
  onSelectTask(taskId: string): void;
  onChanged(): void;
  onMoveFailed(message: string): void;
  onClose(): void;
}

/** The task dialog of the board, opened over the sprint. */
export function SprintTaskDialog({ board, sprints, taskId, order, canEdit, remoteDeleted, versions, onSelectTask, onChanged, onMoveFailed, onClose }: SprintTaskDialogProps) {
  const t = useStableT();
  const { request } = useAuth();
  const listWorkspaces = useContext(WorkspaceListContext);
  const [backlog, setBacklog] = useState<BacklogTaskItem[]>([]);
  const [role, setRole] = useState<WorkspaceSummary['role']>();
  const [moves, setMoves] = useState(0);
  const moveControllerRef = useRef<AbortController | null>(null);
  useEffect(() => () => moveControllerRef.current?.abort(), []);

  // The tasks of the board that a task can depend on are those of its sprints and of its backlog.
  // Neither request is needed to read the task, so a failure leaves the dialog usable.
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    getBoardBacklog(request, board.id, signal).then((result) => { if (!signal.aborted) setBacklog(result.items); }, () => undefined);
    listWorkspaces(request, signal).then((items) => {
      if (!signal.aborted) setRole(items.find((item) => item.id === board.workspaceId)?.role);
    }, () => undefined);
    return () => controller.abort();
  }, [board.id, board.workspaceId, listWorkspaces, request]);

  const boardTasks = useMemo(() => [...sprints.flatMap((sprint) => sprint.tasks), ...backlog]
    .map(({ id, taskKey, title, statusCategory }) => ({ id, taskKey: taskKey ?? '', title, statusCategory })), [backlog, sprints]);
  const columns = useMemo(() => [...board.columns].sort((left, right) => left.position - right.position), [board.columns]);

  const move = async (id: string, columnId: string) => {
    moveControllerRef.current?.abort();
    const controller = new AbortController();
    moveControllerRef.current = controller;
    try {
      // To the end of the column, as on the board.
      const { totalElements } = await listTasks(request, columnId, 0, controller.signal);
      await moveTask(request, id, columnId, totalElements, controller.signal);
    } catch (reason) {
      if (controller.signal.aborted) return;
      onMoveFailed(boardCrudErrorMessage(reason, undefined, t));
    }
    if (controller.signal.aborted) return;
    setMoves((count) => count + 1);
    onChanged();
  };

  return (
    <Suspense fallback={(
      <div role="status" className="fixed inset-0 z-50 grid place-items-center bg-black/40">
        <span className="inline-flex items-center gap-2 rounded-xl bg-[var(--df-surface)] px-4 py-3 text-sm">
          <LoadingSpinner className="size-4 text-[var(--df-brand)]" />{t('board.loadingTaskDetail')}
        </span>
      </div>
    )}>
      <TaskDetailModal
        key={taskId}
        taskId={taskId}
        workspaceId={board.workspaceId}
        canEdit={canEdit}
        boardTasks={boardTasks}
        taskOrder={order}
        detailRefreshVersion={versions.detail + moves}
        commentsRefreshVersion={versions.comments}
        checklistRefreshVersion={versions.checklist}
        attachmentsRefreshVersion={versions.attachments}
        linksRefreshVersion={versions.links}
        gitActivityRefreshVersion={versions.git}
        labelCatalogRefreshVersion={versions.labels}
        remoteDeleted={remoteDeleted}
        workspaceRole={role}
        columns={columns}
        onMoveTask={move}
        onSelectTask={onSelectTask}
        onArchiveChanged={onChanged}
        onLinksChanged={onChanged}
        onSaved={onChanged}
        onDeleted={onChanged}
        onClose={onClose}
      />
    </Suspense>
  );
}
