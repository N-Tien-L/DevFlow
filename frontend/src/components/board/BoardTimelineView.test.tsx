// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { EMPTY_BOARD_FILTERS, type BoardFilterState } from '../../board/boardFilters';
import {
  ApiError,
  type BoardScheduleResponse,
  type TaskDetail,
  type WorkspaceMember,
} from '../../types/board';
import { BoardTimelineView, type BoardTimelineViewProps } from './BoardTimelineView';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const BOARD_ID = '22222222-2222-4222-8222-222222222222';
const COL_TODO = '33333333-3333-4333-8333-333333333331';
const COL_PROG = '33333333-3333-4333-8333-333333333332';
const TASK_1 = '44444444-4444-4444-8444-444444444441';
const TASK_2 = '44444444-4444-4444-8444-444444444442';
const USER_1 = '55555555-5555-4555-8555-555555555551';

const fixedNow = new Date(2026, 11, 13, 10, 0, 0);

const sampleSchedule: BoardScheduleResponse = {
  boardId: BOARD_ID,
  workspaceId: '11111111-1111-4111-8111-111111111111',
  from: '2026-11-30',
  to: '2027-01-01',
  generatedAt: '2026-12-13T09:00:00Z',
  unscheduledCount: 2,
  truncated: false,
  columns: [
    {
      columnId: COL_TODO,
      name: 'Cần làm',
      statusCategory: 'TODO',
      wipLimit: null,
      activeTaskCount: 1,
      wipExceeded: false,
    },
    {
      columnId: COL_PROG,
      name: 'Đang làm',
      statusCategory: 'IN_PROGRESS',
      wipLimit: 2,
      activeTaskCount: 3,
      wipExceeded: true,
    },
  ],
  tasks: [
    {
      id: TASK_1,
      taskKey: 'T-010',
      columnId: COL_TODO,
      columnName: 'Cần làm',
      statusCategory: 'TODO',
      title: 'Thiết kế kiến trúc timeline',
      priority: 'HIGH',
      issueType: 'FEATURE',
      storyPoints: 5,
      assigneeId: USER_1,
      startDate: '2026-12-05T09:00:00Z',
      dueDate: '2026-12-12T17:00:00Z',
      position: 0,
      version: 3,
      updatedAt: '2026-12-13T08:00:00Z',
      labels: [],
      blockedByCount: 0,
      blocked: false,
      blockedByTaskIds: [],
    },
    {
      id: TASK_2,
      taskKey: 'T-011',
      columnId: COL_PROG,
      columnName: 'Đang làm',
      statusCategory: 'IN_PROGRESS',
      title: 'Triển khai biểu đồ Gantt',
      priority: 'URGENT',
      issueType: 'TASK',
      storyPoints: 8,
      assigneeId: null,
      startDate: null,
      dueDate: '2026-12-18T17:00:00Z',
      position: 0,
      version: 1,
      updatedAt: '2026-12-13T08:00:00Z',
      labels: [],
      blockedByCount: 1,
      blocked: true,
      blockedByTaskIds: [TASK_1],
    },
  ],
};

function setNativeValue(element: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 25)));

describe('BoardTimelineView', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.restoreAllMocks();
  });

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: USER_1, email: 'xuan@devflow.vn', fullName: 'Xuân Lê', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: vi.fn(handler) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  }

  async function renderView(overrides: Partial<BoardTimelineViewProps> = {}) {
    const props: BoardTimelineViewProps = {
      boardId: BOARD_ID,
      boardArchived: false,
      canEdit: true,
      filters: EMPTY_BOARD_FILTERS,
      membersById: new Map<string, WorkspaceMember>([
        [USER_1, { userId: USER_1, fullName: 'Xuân Lê', avatarUrl: null }],
      ]),
      refreshVersion: 0,
      now: fixedNow,
      onOpenTask: vi.fn(),
      onScheduleUpdated: vi.fn(),
      onClearFilters: vi.fn(),
      initialAnchorDate: fixedNow,
      ...overrides,
    };
    await act(async () => {
      root?.render(
        <StrictMode>
          <BoardTimelineView {...props} />
        </StrictMode>,
      );
    });
    await settle();
    return props;
  }

  it('renders Gantt bars, WIP overload warning, blocked & overdue badges, zoom switch, and click-to-open', async () => {
    const requestedPaths: string[] = [];
    mockAuth(async (path) => {
      requestedPaths.push(path);
      return sampleSchedule;
    });

    const props = await renderView();

    expect(container?.querySelector('[data-testid="timeline-grid"]')).not.toBeNull();
    expect(container?.querySelector('[data-testid="timeline-period-heading"]')?.textContent).toContain('Tháng 12, 2026');
    expect(container?.querySelector('[data-testid="timeline-unscheduled-notice"]')?.textContent).toContain('2 công việc chưa có lịch');

    // WIP overload summary highlights overloaded column cleanly.
    const wipWarning = container?.querySelector('[data-testid="timeline-wip-warning"]');
    expect(wipWarning?.textContent).toContain('Đang làm');
    expect(wipWarning?.textContent).toContain('3/2');
    expect(wipWarning?.getAttribute('role')).toBe('status');

    // Both tasks rendered (multi-day span + single-date milestone with blocked badge).
    const bar1 = container?.querySelector<HTMLButtonElement>(`[data-testid="timeline-bar-${TASK_1}"]`);
    const bar2 = container?.querySelector<HTMLButtonElement>(`[data-testid="timeline-bar-${TASK_2}"]`);
    expect(bar1).not.toBeNull();
    expect(bar2).not.toBeNull();
    expect(container?.querySelector('[data-testid="timeline-blocked-badge"]')?.textContent).toContain('1');
    expect(container?.querySelector('[data-testid="timeline-overdue-dot"]')).not.toBeNull();

    // Clicking a bar opens TaskDetailModal.
    await act(async () => {
      bar1?.click();
    });
    expect(props.onOpenTask).toHaveBeenCalledWith(TASK_1, bar1);

    // The task list jumps to a bar without opening it.
    const jump = container?.querySelector<HTMLSelectElement>('[data-testid="timeline-jump"]') as HTMLSelectElement;
    await act(async () => {
      jump.value = TASK_2;
      jump.dispatchEvent(new Event('change', { bubbles: true }));
    });
    expect(document.activeElement).toBe(bar2);
    expect(props.onOpenTask).toHaveBeenCalledTimes(1);

    // Switching zoom to Week and stepping next period triggers new bounded schedule fetches.
    const beforeCount = requestedPaths.length;
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="timeline-zoom-week"]')?.click();
    });
    await settle();
    expect(requestedPaths.length).toBeGreaterThan(beforeCount);

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="timeline-next"]')?.click();
    });
    await settle();
    expect(container?.querySelector('[data-testid="timeline-period-heading"]')?.textContent).not.toContain('Tháng 12, 2026');
  });

  it('moves focus into the schedule editor and returns it to the edit button on Escape', async () => {
    mockAuth(async () => sampleSchedule);
    await renderView();
    const trigger = container!.querySelector<HTMLButtonElement>(`[data-testid="timeline-edit-schedule-${TASK_1}"]`)!;
    trigger.focus();
    await act(async () => trigger.click());

    const start = container!.querySelector<HTMLInputElement>('#timeline-edit-start')!;
    expect(document.activeElement).toBe(start);
    await act(async () => {
      start.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    });
    expect(container!.querySelector('[data-testid="timeline-schedule-editor"]')).toBeNull();
    expect(document.activeElement).toBe(trigger);
  });

  it('edits task schedule inline via PATCH /tasks/{id}/schedule with If-Match and validates date order', async () => {
    const patchCalls: Array<{ path: string; init?: RequestInit }> = [];
    const updatedTask: TaskDetail = {
      id: TASK_1,
      taskKey: 'T-010',
      boardId: BOARD_ID,
      workspaceId: sampleSchedule.workspaceId,
      columnId: COL_TODO,
      title: 'Thiết kế kiến trúc timeline',
      description: null,
      priority: 'HIGH',
      assigneeId: USER_1,
      startDate: new Date('2026-12-06T09:00').toISOString(),
      dueDate: new Date('2026-12-15T17:00').toISOString(),
      position: 0,
      statusCategory: 'TODO',
      createdAt: '2026-12-01T00:00:00Z',
      updatedAt: '2026-12-13T09:05:00Z',
      version: 4,
      archived: false,
      archivedAt: null,
      archivedBy: null,
      labels: [],
    };
    mockAuth(async (path, init) => {
      if (init?.method === 'PATCH' && path === `/api/v1/tasks/${TASK_1}/schedule`) {
        patchCalls.push({ path, init });
        return updatedTask;
      }
      return sampleSchedule;
    });

    const props = await renderView();

    await act(async () => {
      container?.querySelector<HTMLButtonElement>(`[data-testid="timeline-edit-schedule-${TASK_1}"]`)?.click();
    });
    await settle();

    const editor = container?.querySelector('[data-testid="timeline-schedule-editor"]');
    expect(editor).not.toBeNull();
    const startInput = editor?.querySelector<HTMLInputElement>('#timeline-edit-start') as HTMLInputElement;
    const dueInput = editor?.querySelector<HTMLInputElement>('#timeline-edit-due') as HTMLInputElement;
    const saveBtn = editor?.querySelector<HTMLButtonElement>('button[type="submit"]') as HTMLButtonElement;

    // Inverted range blocked locally without hitting network.
    await act(async () => {
      setNativeValue(startInput, '2026-12-20T09:00');
      setNativeValue(dueInput, '2026-12-10T09:00');
    });
    await act(async () => {
      saveBtn.click();
    });
    await settle();
    expect(editor?.textContent).toContain('Ngày bắt đầu phải trước hoặc bằng hạn hoàn thành.');
    expect(patchCalls).toHaveLength(0);

    // Valid range calls PATCH /schedule with matching If-Match.
    await act(async () => {
      setNativeValue(startInput, '2026-12-06T09:00');
      setNativeValue(dueInput, '2026-12-15T17:00');
    });
    await act(async () => {
      saveBtn.click();
    });
    await settle();

    expect(patchCalls).toHaveLength(1);
    expect((patchCalls[0].init?.headers as Record<string, string>)['If-Match']).toBe(`"task-${TASK_1}-v3"`);
    expect(props.onScheduleUpdated).toHaveBeenCalledWith(updatedTask);
  });

  it('applies active BoardFilterState and renders localized Vietnamese error banner with retry on 429', async () => {
    let shouldFail = false;
    mockAuth(async () => {
      if (shouldFail) {
        throw new ApiError('Too Many Requests', 429, {
          status: 429,
          code: 'RATE_LIMIT_EXCEEDED',
          retryAfterSeconds: 4,
          detail: 'Raw English rate limit detail must never leak',
        });
      }
      return sampleSchedule;
    });

    const filtered: BoardFilterState = { ...EMPTY_BOARD_FILTERS, blockedOnly: true };
    await renderView({ filters: filtered });

    // Only blocked task (TASK_2) passes filter.
    expect(container?.querySelector(`[data-testid="timeline-row-${TASK_1}"]`)).toBeNull();
    expect(container?.querySelector(`[data-testid="timeline-row-${TASK_2}"]`)).not.toBeNull();

    // Error state surfaces localized Vietnamese message without crashing or leaking raw English details.
    shouldFail = true;
    await renderView({ filters: EMPTY_BOARD_FILTERS, refreshVersion: 1 });
    const banner = container?.querySelector('[data-testid="timeline-error-banner"]');
    expect(banner).not.toBeNull();
    expect(banner?.textContent).toContain('Bạn thao tác quá nhanh');
    expect(banner?.textContent).not.toContain('Raw English rate limit detail');
  });

  it('recovers from 412 TASK_CHANGED by refreshing ETag version, preserves untouched timestamps, and guards in-flight edit swaps', async () => {
    let scheduleVersion = 3;
    const patchHeaders: string[] = [];
    const patchBodies: Array<Record<string, unknown>> = [];
    let releaseSecondPatch!: () => void;
    const preciseStartIso = '2026-12-05T09:00:45.123Z';

    const buildSchedule = (): BoardScheduleResponse => ({
      ...sampleSchedule,
      tasks: [
        {
          ...sampleSchedule.tasks[0],
          startDate: preciseStartIso,
          version: scheduleVersion,
        },
        {
          ...sampleSchedule.tasks[1],
          blockedByCount: 3,
          blocked: true,
          blockedByTaskIds: [TASK_1],
        },
      ],
    });

    mockAuth(async (path, init) => {
      if (init?.method === 'PATCH' && path === `/api/v1/tasks/${TASK_1}/schedule`) {
        const headers = (init.headers ?? {}) as Record<string, string>;
        patchHeaders.push(headers['If-Match']);
        patchBodies.push(JSON.parse(String(init.body)) as Record<string, unknown>);
        if (patchHeaders.length === 1) {
          scheduleVersion = 4;
          throw new ApiError('Precondition Failed', 412, {
            status: 412,
            code: 'TASK_CHANGED',
            detail: 'Version mismatch',
          });
        }
        await new Promise<void>((resolve) => {
          releaseSecondPatch = resolve;
        });
        return {
          id: TASK_1,
          taskKey: 'T-010',
          boardId: BOARD_ID,
          workspaceId: sampleSchedule.workspaceId,
          columnId: COL_TODO,
          title: 'Thiết kế kiến trúc timeline',
          description: null,
          priority: 'HIGH',
          assigneeId: USER_1,
          startDate: preciseStartIso,
          dueDate: new Date('2026-12-16T17:00').toISOString(),
          position: 0,
          statusCategory: 'TODO',
          createdAt: '2026-12-01T00:00:00Z',
          updatedAt: '2026-12-13T09:10:00Z',
          version: 5,
          archived: false,
          archivedAt: null,
          archivedBy: null,
          labels: [],
        } satisfies TaskDetail;
      }
      return buildSchedule();
    });

    const props = await renderView();

    // Nit 3: blocked tooltip appends (+N công việc khác) when blockedByCount exceeds visible blockerKeys.
    const blockedBadge = container?.querySelector('[data-testid="timeline-blocked-badge"]');
    expect(blockedBadge?.getAttribute('title')).toContain('(+2 công việc khác)');

    // Open editor on TASK_1 and change ONLY dueDate (leaving startDate untouched to verify Nit 1).
    await act(async () => {
      container?.querySelector<HTMLButtonElement>(`[data-testid="timeline-edit-schedule-${TASK_1}"]`)?.click();
    });
    await settle();

    const editor = container?.querySelector('[data-testid="timeline-schedule-editor"]') as HTMLFormElement;
    const dueInput = editor.querySelector<HTMLInputElement>('#timeline-edit-due') as HTMLInputElement;
    const saveBtn = editor.querySelector<HTMLButtonElement>('button[type="submit"]') as HTMLButtonElement;

    await act(async () => {
      setNativeValue(dueInput, '2026-12-16T17:00');
    });
    // First submit hits 412 with v3 and triggers schedule reload to v4.
    await act(async () => {
      saveBtn.click();
    });
    await settle();
    expect(patchHeaders).toEqual([`"task-${TASK_1}-v3"`]);
    expect(editor.textContent).toContain('đã được người khác cập nhật');

    // Second submit uses refreshed ETag v4 and preserves untouched startDate seconds precision.
    await act(async () => {
      saveBtn.click();
    });
    await settle();
    expect(patchHeaders).toEqual([`"task-${TASK_1}-v3"`, `"task-${TASK_1}-v4"`]);
    expect(patchBodies[1].startDate).toBe(preciseStartIso);

    // While PATCH is in flight, row edit buttons are disabled so switching to TASK_2 is blocked.
    const task2EditBtn = container?.querySelector<HTMLButtonElement>(`[data-testid="timeline-edit-schedule-${TASK_2}"]`);
    expect(task2EditBtn?.disabled).toBe(true);

    await act(async () => {
      releaseSecondPatch();
    });
    await settle();
    expect(props.onScheduleUpdated).toHaveBeenCalledTimes(1);
    expect(container?.querySelector('[data-testid="timeline-schedule-editor"]')).toBeNull();
  });

  it('suppresses EmptyStatePanel when initial schedule load fails with an error (Nit 4)', async () => {
    mockAuth(async () => {
      throw new ApiError('Server Error', 500, { status: 500, code: 'INTERNAL_ERROR' });
    });

    await renderView();
    expect(container?.querySelector('[data-testid="timeline-error-banner"]')).not.toBeNull();
    expect(container?.textContent).not.toContain('Chưa có công việc có lịch trong kỳ này');
  });
});
