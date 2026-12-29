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
  type TaskListItem,
  type WorkspaceMember,
} from '../../types/board';
import { toDateTimeLocalInput } from '../../board/scheduleDateUtils';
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
      dueDate: '2026-12-18T09:00:00Z',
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

const choose = (select: HTMLSelectElement, value: string) => act(async () => {
  select.value = value;
  select.dispatchEvent(new Event('change', { bubbles: true }));
});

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
    expect(container?.querySelector('[data-testid="timeline-period-heading"]')?.textContent).toBe('5 thg 12, 2026 – 18 thg 12, 2026');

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

    // The select goes to a task and offers its dates, without opening it and without moving the focus.
    const jump = container?.querySelector<HTMLSelectElement>('[data-testid="timeline-jump"]') as HTMLSelectElement;
    jump.focus();
    await choose(jump, TASK_2);
    expect(document.activeElement).toBe(jump);
    expect(props.onOpenTask).toHaveBeenCalledTimes(1);
    expect(container?.querySelector('[data-testid="timeline-schedule-editor"]')?.textContent).toContain('T-011 · Triển khai biểu đồ Gantt');

    // A higher zoom stretches the chart, and the highest one shows single days.
    const zoom = container?.querySelector<HTMLSelectElement>('[data-testid="timeline-zoom"]') as HTMLSelectElement;
    const width = () => Number.parseFloat(container!.querySelector<HTMLElement>(`[data-testid="timeline-bar-${TASK_1}"]`)!.style.width);
    const before = width();
    await choose(zoom, '400');
    expect(width()).toBeGreaterThan(before);
    expect(container?.querySelector('[data-day]')).toBeNull();
    await choose(zoom, '900');
    expect(container?.querySelectorAll('[data-day="31"]').length).toBeGreaterThan(5);
  });

  it('loads other months only when the chart leaves the loaded ones, and comes back with Today', async () => {
    const requestedPaths: string[] = [];
    mockAuth(async (path) => {
      requestedPaths.push(path);
      return { ...sampleSchedule, tasks: [] };
    });
    await renderView();
    const click = async (id: string) => {
      await act(async () => container?.querySelector<HTMLButtonElement>(`[data-testid="${id}"]`)?.click());
      await settle();
    };
    // Eleven months, padded by one day on each side, fit the limit of 366 days.
    const loaded = 'from=2026-06-30&to=2027-06-01';
    expect(requestedPaths.at(-1)).toContain(loaded);
    const count = requestedPaths.length;
    for (let step = 0; step < 5; step += 1) await click('timeline-next');
    expect(requestedPaths).toHaveLength(count);
    await click('timeline-next');
    expect(requestedPaths.at(-1)).toContain('from=2026-12-31&to=2027-12-01');
    await click('timeline-today');
    expect(requestedPaths.at(-1)).toContain(loaded);
  });

  describe('with a chart that scrolls', () => {
    // 250 % on a 1440 px window, as in the browser: the last months cannot stand at the left edge.
    const MONTH = 375;
    const WIDTH = 1150;
    const MAX_SCROLL = 11 * MONTH + 144 - WIDTH;
    let scrollLeft = 0;
    beforeEach(() => {
      scrollLeft = 0;
      Object.defineProperty(HTMLElement.prototype, 'clientWidth', { configurable: true, get: () => WIDTH });
      Object.defineProperty(HTMLElement.prototype, 'scrollLeft', {
        configurable: true, get: () => scrollLeft, set: (value: number) => { scrollLeft = Math.min(MAX_SCROLL, Math.max(0, value)); },
      });
    });
    afterEach(() => {
      Reflect.deleteProperty(HTMLElement.prototype, 'clientWidth');
      Reflect.deleteProperty(HTMLElement.prototype, 'scrollLeft');
    });
    const click = async (id: string) => {
      await act(async () => container?.querySelector<HTMLButtonElement>(`[data-testid="${id}"]`)?.click());
      await settle();
    };
    /** The month at the left edge of the chart, counted from July 2026. */
    const month = () => Math.floor((scrollLeft + 71) / MONTH);

    it('steps month by month past the end of the loaded months', async () => {
      const requests: string[] = [];
      mockAuth(async (path) => {
        requests.push(path);
        return { ...sampleSchedule, tasks: [...sampleSchedule.tasks, { ...sampleSchedule.tasks[1], id: 'late', dueDate: '2027-07-10T09:00:00Z', blockedByTaskIds: [] }] };
      });
      await renderView();
      await click('timeline-next');
      expect(month()).toBe(6);
      // From late in a month the next one follows, not the one after it.
      scrollLeft = Math.round(5.7 * MONTH);
      await click('timeline-next');
      expect(month()).toBe(6);
      const count = requests.length;
      for (let step = 0; step < 4; step += 1) await click('timeline-next');
      expect(scrollLeft).toBe(MAX_SCROLL);
      expect(requests).toHaveLength(count);
      await click('timeline-next');
      expect(requests.at(-1)).toContain('from=2026-12-31&to=2027-12-01');
      expect(container?.querySelector('[data-testid="timeline-bar-late"]')).not.toBeNull();
      await click('timeline-prev');
      expect(requests).toHaveLength(count + 1);
      expect(month()).toBe(4);
    });

    it('opens the date editor of the chosen task once editing becomes possible', async () => {
      mockAuth(async () => sampleSchedule);
      const props = await renderView({ canEdit: false });
      const editor = () => container!.querySelector('[data-testid="timeline-schedule-editor"]');
      expect(editor()).toBeNull();
      await act(async () => root!.render(<BoardTimelineView {...props} canEdit />));
      expect(editor()).not.toBeNull();
      // Closed on purpose, it stays closed when the connection comes back.
      await act(async () => Array.from(editor()!.querySelectorAll('button')).find((item) => item.textContent === 'Hủy')!.click());
      await act(async () => root!.render(<BoardTimelineView {...props} canEdit={false} />));
      await act(async () => root!.render(<BoardTimelineView {...props} canEdit />));
      expect(editor()).toBeNull();
    });

    it('starts with whole bars around today and with a chosen task', async () => {
      const task = (id: string, startDate: string, dueDate: string, patch = {}) => ({ ...sampleSchedule.tasks[0], id, startDate, dueDate, ...patch });
      mockAuth(async () => ({
        ...sampleSchedule,
        tasks: [
          task('done', '2026-12-05T09:00:00Z', '2026-12-12T09:00:00Z', { statusCategory: 'DONE' }),
          task('open', '2026-12-04T09:00:00Z', '2026-12-20T09:00:00Z', { position: 1 }),
          task('old', '2026-07-02T09:00:00Z', '2026-12-30T09:00:00Z', { position: 2 }),
        ],
      }));
      await renderView();
      const left = (id: string) => Number.parseFloat(container!.querySelector<HTMLElement>(`[data-testid="timeline-bar-${id}"]`)!.style.left);
      expect(left('open') - scrollLeft).toBeCloseTo(8);
      // A bar that starts months ago must not carry today out of the view.
      expect(left('old')).toBeLessThan(scrollLeft);
      expect(container!.querySelector('[data-testid="timeline-edit-schedule-open"]')?.getAttribute('aria-pressed')).toBe('true');
      expect(container!.querySelector('[data-testid="timeline-schedule-editor"]')).not.toBeNull();
      expect(document.activeElement).toBe(document.body);
    });
  });

  it('lists the tasks without a due date and sets one with the current version', async () => {
    const undated: TaskListItem = {
      id: 'undated-1', taskKey: 'T-020', columnId: COL_TODO, title: 'Chưa có hạn', priority: 'LOW', assigneeId: null,
      startDate: null, dueDate: null, position: 3, statusCategory: 'TODO', updatedAt: '2026-12-13T08:00:00Z', labels: [],
    };
    const detail = { ...undated, boardId: BOARD_ID, workspaceId: sampleSchedule.workspaceId, description: null, version: 7, archived: false };
    const patches: RequestInit[] = [];
    let detailLoads = 0;
    mockAuth(async (path, init) => {
      if (init?.method === 'PATCH') {
        patches.push(init);
        return { ...detail, version: 8 };
      }
      if (path === '/api/v1/tasks/undated-1') {
        detailLoads += 1;
        return detail;
      }
      return { ...sampleSchedule };
    });
    const props = await renderView({ undatedTasks: [undated], tasksIncomplete: true });
    const section = container!.querySelector('[data-testid="undated-tasks"]')!;
    expect(section.textContent).toContain('Công việc chưa đặt hạn (1)');
    expect(section.textContent).toContain('có thể còn thiếu');

    const setDue = container!.querySelector<HTMLButtonElement>('[data-testid="undated-set-due-undated-1"]')!;
    await act(async () => setDue.click());
    await settle();
    const due = container!.querySelector<HTMLInputElement>('#timeline-edit-due')!;
    expect(document.activeElement).toBe(due);
    await act(async () => setNativeValue(due, '2026-12-28T17:00'));

    // A refresh of the schedule, which does not hold this task, keeps what was typed.
    await renderView({ ...props, refreshVersion: 1 });
    expect(detailLoads).toBe(2);
    expect(container!.querySelector<HTMLInputElement>('#timeline-edit-due')!.value).toBe('2026-12-28T17:00');

    await act(async () => container!.querySelector<HTMLButtonElement>('[data-testid="timeline-schedule-editor"] button[type="submit"]')!.click());
    await settle();
    expect((patches[0].headers as Record<string, string>)['If-Match']).toBe('"task-undated-1-v7"');
    expect(JSON.parse(String(patches[0].body))).toEqual({ startDate: null, dueDate: new Date('2026-12-28T17:00').toISOString() });

    await renderView({ ...props, canEdit: false });
    expect(container!.querySelector('[data-testid="undated-set-due-undated-1"]')).toBeNull();
  });

  describe('a date editor belongs to one task', () => {
    const undated: TaskListItem = {
      id: 'undated-1', taskKey: 'T-020', columnId: COL_TODO, title: 'Chưa có hạn', priority: 'LOW', assigneeId: null,
      startDate: null, dueDate: null, position: 3, statusCategory: 'TODO', updatedAt: '2026-12-13T08:00:00Z', labels: [],
    };
    const due = () => container!.querySelector<HTMLInputElement>('#timeline-edit-due')!;
    const save = () => container!.querySelector<HTMLButtonElement>('[data-testid="timeline-schedule-editor"] button[type="submit"]')!;
    const button = (label: string) => Array.from(container!.querySelectorAll('button')).find((item) => item.textContent === label)!;

    it.each(['an edit', 'a choice', 'a cleared date'])('ignores a slow answer for a task without dates after %s', async (what) => {
      let answer = () => undefined as void;
      mockAuth((path) => path === '/api/v1/tasks/undated-1'
        ? new Promise((resolve) => { answer = () => resolve({ ...undated, boardId: BOARD_ID, version: 7, archived: false }); })
        : Promise.resolve(sampleSchedule));
      await renderView({ undatedTasks: [undated] });
      if (what !== 'a choice') await choose(container!.querySelector('[data-testid="timeline-jump"]')!, TASK_2);
      await act(async () => container!.querySelector<HTMLButtonElement>('[data-testid="undated-set-due-undated-1"]')!.click());
      if (what === 'a choice') await choose(container!.querySelector('[data-testid="timeline-jump"]')!, TASK_2);
      if (what === 'an edit') await act(async () => setNativeValue(due(), '2027-02-24T10:00'));
      if (what === 'a cleared date') await act(async () => button('Xóa hạn').click());
      const typed = due().value;
      await act(async () => answer());
      await settle();
      expect(container!.querySelector('[data-testid="timeline-schedule-editor"]')?.textContent).toContain('T-011');
      expect(due().value).toBe(typed);
      expect(container!.querySelector<HTMLButtonElement>('[data-testid="undated-set-due-undated-1"]')!.disabled).toBe(false);
    });

    it('does not read a half-typed date as "no date"', async () => {
      const patches: string[] = [];
      mockAuth(async (_, init) => {
        if (init?.method === 'PATCH') patches.push(String(init.body));
        return sampleSchedule;
      });
      await renderView();
      await choose(container!.querySelector('[data-testid="timeline-jump"]')!, TASK_1);
      await act(async () => setNativeValue(due(), ''));
      Object.defineProperty(due(), 'validity', { configurable: true, value: { badInput: true } });
      await act(async () => save().click());
      expect(patches).toEqual([]);
      expect(container!.querySelector('[role="alert"]')?.textContent).toBe('Hạn hoàn thành không hợp lệ.');
    });

    it.each(['mine', 'theirs'])('asks when somebody else changed the same date, and then keeps %s', async (keep) => {
      const patches: RequestInit[] = [];
      let tasks = sampleSchedule.tasks;
      mockAuth(async (_, init) => {
        if (init?.method === 'PATCH') {
          patches.push(init);
          return { ...sampleSchedule.tasks[0], boardId: BOARD_ID, archived: false, version: 5 };
        }
        return { ...sampleSchedule, tasks };
      });
      const props = await renderView();
      await choose(container!.querySelector('[data-testid="timeline-jump"]')!, TASK_1);
      await act(async () => setNativeValue(due(), '2027-01-03T08:00'));
      tasks = [{ ...sampleSchedule.tasks[0], dueDate: '2027-01-02T05:30:00Z', version: 4 }, sampleSchedule.tasks[1]];
      await renderView({ ...props, refreshVersion: 1 });
      const conflict = () => container!.querySelector('[data-testid="schedule-conflict-dueDate"]');
      expect(conflict()?.textContent).toContain('Người khác vừa đổi hạn');
      expect(due().value).toBe('2027-01-03T08:00');
      await act(async () => save().click());
      expect(patches).toEqual([]);

      await act(async () => button(keep === 'mine' ? 'Giữ ngày tôi nhập' : 'Dùng ngày mới').click());
      expect(conflict()).toBeNull();
      if (keep === 'theirs') {
        expect(due().value).toBe(toDateTimeLocalInput('2027-01-02T05:30:00Z'));
        expect(save().disabled).toBe(true);
        return;
      }
      await act(async () => save().click());
      await settle();
      expect((patches[0].headers as Record<string, string>)['If-Match']).toBe(`"task-${TASK_1}-v4"`);
      expect(JSON.parse(String(patches[0].body)).dueDate).toBe(new Date('2027-01-03T08:00').toISOString());
    });

    it('takes over a date that only somebody else changed', async () => {
      let tasks = sampleSchedule.tasks;
      mockAuth(async () => ({ ...sampleSchedule, tasks }));
      const props = await renderView();
      await choose(container!.querySelector('[data-testid="timeline-jump"]')!, TASK_1);
      const start = () => container!.querySelector<HTMLInputElement>('#timeline-edit-start')!;
      await act(async () => setNativeValue(start(), '2026-12-06T08:00'));
      tasks = [{ ...sampleSchedule.tasks[0], dueDate: '2027-01-02T05:30:00Z', version: 4 }, sampleSchedule.tasks[1]];
      await renderView({ ...props, refreshVersion: 1 });
      expect(container!.querySelector('[data-testid^="schedule-conflict"]')).toBeNull();
      expect(start().value).toBe('2026-12-06T08:00');
      expect(due().value).toBe(toDateTimeLocalInput('2027-01-02T05:30:00Z'));
    });
  });

  it('keeps a half-finished change when another task is chosen, and gives an open-ended task no bar', async () => {
    mockAuth(async () => ({
      ...sampleSchedule,
      tasks: [sampleSchedule.tasks[0], { ...sampleSchedule.tasks[1], startDate: '2026-12-10T09:00:00Z', dueDate: null }],
    }));
    await renderView();
    expect(container!.querySelector(`[data-testid="timeline-row-${TASK_2}"]`)).not.toBeNull();
    expect(container!.querySelector(`[data-testid="timeline-bar-${TASK_2}"]`)).toBeNull();

    await act(async () => container!.querySelector<HTMLButtonElement>(`[data-testid="timeline-edit-schedule-${TASK_1}"]`)!.click());
    const due = container!.querySelector<HTMLInputElement>('#timeline-edit-due')!;
    await act(async () => setNativeValue(due, '2026-12-30T17:00'));
    await act(async () => container!.querySelector<HTMLButtonElement>(`[data-testid="timeline-edit-schedule-${TASK_2}"]`)!.click());
    expect(container!.querySelector<HTMLInputElement>('#timeline-edit-due')!.value).toBe('2026-12-30T17:00');
    expect(container!.querySelector('[role="alert"]')?.textContent).toBe('Hãy lưu hoặc hủy thay đổi của T-010 trước.');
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
