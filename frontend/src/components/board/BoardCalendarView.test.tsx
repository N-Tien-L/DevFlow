// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { EMPTY_BOARD_FILTERS } from '../../board/boardFilters';
import {
  ApiError,
  type BoardScheduleResponse,
  type BoardScheduleTaskItem,
  type WorkspaceMember,
} from '../../types/board';
import { BoardCalendarView, type BoardCalendarViewProps } from './BoardCalendarView';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const BOARD_ID = '22222222-2222-4222-8222-222222222222';
const COL_TODO = '33333333-3333-4333-8333-333333333331';
const USER_1 = '55555555-5555-4555-8555-555555555551';
const fixedNow = new Date(2026, 11, 13, 10, 0, 0);

function makeTask(id: string, key: string, title: string, dayIso: string): BoardScheduleTaskItem {
  return {
    id,
    taskKey: key,
    columnId: COL_TODO,
    columnName: 'Cần làm',
    statusCategory: 'TODO',
    title,
    priority: 'MEDIUM',
    issueType: 'TASK',
    storyPoints: 2,
    assigneeId: USER_1,
    startDate: `${dayIso}T08:00:00Z`,
    dueDate: `${dayIso}T17:00:00Z`,
    position: 0,
    version: 1,
    updatedAt: '2026-12-13T08:00:00Z',
    labels: [],
    blockedByCount: 0,
    blocked: false,
    blockedByTaskIds: [],
  };
}

const sampleSchedule: BoardScheduleResponse = {
  boardId: BOARD_ID,
  workspaceId: '11111111-1111-4111-8111-111111111111',
  from: '2026-11-29',
  to: '2027-01-04',
  generatedAt: '2026-12-13T09:00:00Z',
  unscheduledCount: 3,
  truncated: false,
  columns: [
    {
      columnId: COL_TODO,
      name: 'Cần làm',
      statusCategory: 'TODO',
      wipLimit: 2,
      activeTaskCount: 4,
      wipExceeded: true,
    },
  ],
  tasks: [
    makeTask('t-1', 'T-001', 'Task Một', '2026-12-10'),
    makeTask('t-2', 'T-002', 'Task Hai', '2026-12-10'),
    makeTask('t-3', 'T-003', 'Task Ba', '2026-12-10'),
    makeTask('t-4', 'T-004', 'Task Bốn (overflow)', '2026-12-10'),
  ],
};

// More tasks on one day than a week cell can show.
const busySchedule: BoardScheduleResponse = {
  ...sampleSchedule,
  tasks: [...sampleSchedule.tasks, ...[5, 6, 7].map((n) => makeTask(`t-${n}`, `T-00${n}`, `Task ${n}`, '2026-12-10'))],
};

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 25)));

describe('BoardCalendarView', () => {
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

  async function renderView(overrides: Partial<BoardCalendarViewProps> = {}) {
    const props: BoardCalendarViewProps = {
      boardId: BOARD_ID,
      filters: EMPTY_BOARD_FILTERS,
      membersById: new Map<string, WorkspaceMember>([
        [USER_1, { userId: USER_1, fullName: 'Xuân Lê', avatarUrl: null }],
      ]),
      refreshVersion: 0,
      now: fixedNow,
      onOpenTask: vi.fn(),
      onClearFilters: vi.fn(),
      initialAnchorDate: fixedNow,
      ...overrides,
    };
    await act(async () => {
      root?.render(
        <StrictMode>
          <BoardCalendarView {...props} />
        </StrictMode>,
      );
    });
    await settle();
    return props;
  }

  it('renders Monday-first VN month/week grid, overflow popover, unscheduled notice, and period navigation', async () => {
    let schedule = sampleSchedule;
    mockAuth(async () => schedule);
    const props = await renderView();

    const grid = container?.querySelector('[data-testid="calendar-grid"]');
    expect(grid).not.toBeNull();
    // Monday-first VN header order.
    expect(grid?.textContent).toContain('T2T3T4T5T6T7CN');
    expect(container?.querySelector('[data-testid="calendar-period-heading"]')?.textContent).toContain('Tháng 12, 2026');
    expect(container?.querySelector('[data-testid="calendar-unscheduled-notice"]')?.textContent).toContain('3 công việc chưa có lịch');
    expect(container?.querySelector('[data-testid="calendar-wip-warning"]')?.textContent).toContain('Cần làm (4/2)');

    // A day shows its number of tasks; choosing it lists all of them.
    const day = container?.querySelector<HTMLButtonElement>('[data-testid="calendar-day-2026-12-10"]');
    expect(day?.textContent).toBe('104');
    expect(day?.getAttribute('aria-label')).toContain('4 công việc');
    const panel = () => container?.querySelector('[data-testid="calendar-selected-day"]');
    expect(panel()?.textContent).toContain('Không có công việc trong ngày này.');
    await act(async () => day?.click());
    expect(day?.getAttribute('aria-pressed')).toBe('true');
    const listed = panel()?.querySelectorAll<HTMLButtonElement>('[data-testid="calendar-task-chip"]');
    expect(listed).toHaveLength(4);
    await act(async () => listed?.[3].click());
    expect(props.onOpenTask).toHaveBeenLastCalledWith('t-4', listed?.[3]);

    // The arrow keys move through the days, also past the end of the month.
    const press = (key: string) => act(async () => {
      document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
    });
    await press('ArrowDown');
    await press('ArrowRight');
    expect(document.activeElement?.getAttribute('data-testid')).toBe('calendar-day-2026-12-18');
    await press('ArrowDown');
    await press('ArrowDown');
    await settle();
    expect(document.activeElement?.getAttribute('data-testid')).toBe('calendar-day-2027-01-01');
    expect(container?.querySelector('[data-testid="calendar-period-heading"]')?.textContent).toContain('Tháng 1, 2027');
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="calendar-prev"]')?.click());
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="calendar-day-2026-12-10"]')?.click());
    await settle();

    schedule = busySchedule;
    // In week mode the same day shows 6 chips and "+1 khác" for the seventh task.
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="calendar-mode-week"]')?.click());
    await settle();
    const dayCell = container?.querySelector('[data-testid="calendar-day-2026-12-10"]');
    expect(dayCell?.querySelectorAll('[data-testid="calendar-task-chip"]')).toHaveLength(6);
    const overflowBtn = dayCell?.querySelector<HTMLButtonElement>('[data-testid="calendar-day-overflow"]');
    expect(overflowBtn?.textContent).toContain('+1 khác');

    // Opening overflow popover lists all tasks and passes the trigger button (not unmounted menu item) to onOpenTask.
    expect(overflowBtn?.getAttribute('aria-haspopup')).toBe('dialog');
    expect(overflowBtn?.getAttribute('aria-expanded')).toBe('false');
    await act(async () => {
      overflowBtn?.click();
    });
    expect(overflowBtn?.getAttribute('aria-expanded')).toBe('true');
    const popover = container?.querySelector<HTMLDivElement>('[data-testid="calendar-overflow-popover"]');
    expect(popover).not.toBeNull();
    expect(document.activeElement).toBe(popover);
    expect(popover?.textContent).toContain('Task Bốn (overflow)');
    expect(popover?.textContent).toContain('Task 7');
    const task4Btn = Array.from(popover?.querySelectorAll<HTMLButtonElement>('button') ?? [])
      .find((btn) => btn.textContent?.includes('Task Bốn (overflow)'));
    await act(async () => {
      task4Btn?.click();
    });
    expect(props.onOpenTask).toHaveBeenCalledWith('t-4', overflowBtn);

    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="calendar-mode-month"]')?.click());
    schedule = sampleSchedule;
    // Navigating to next month and switching to week mode updates heading cleanly.
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="calendar-next"]')?.click();
    });
    await settle();
    expect(container?.querySelector('[data-testid="calendar-period-heading"]')?.textContent).toContain('Tháng 1, 2027');

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="calendar-today"]')?.click();
    });
    await settle();
    expect(container?.querySelector('[data-testid="calendar-period-heading"]')?.textContent).toContain('Tháng 12, 2026');

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="calendar-mode-week"]')?.click();
    });
    await settle();
    // Week mode renders 7 day cells instead of 35.
    expect(container?.querySelectorAll('[data-testid^="calendar-day-"]')).toHaveLength(7);
  });

  it('shows localized Vietnamese error banner with retry when schedule fetch fails', async () => {
    let attempts = 0;
    mockAuth(async () => {
      attempts += 1;
      if (attempts <= 2) {
        throw new ApiError('Internal Server Error', 500, {
          status: 500,
          code: 'INTERNAL_ERROR',
          detail: 'Unexpected SQL detail must never leak',
        });
      }
      return sampleSchedule;
    });

    await renderView();
    const banner = container?.querySelector('[data-testid="calendar-error-banner"]');
    expect(banner).not.toBeNull();
    expect(banner?.textContent).toContain('Máy chủ đang gặp sự cố tạm thời');
    expect(banner?.textContent).not.toContain('Unexpected SQL detail');

    const retryBtn = Array.from(banner?.querySelectorAll<HTMLButtonElement>('button') ?? [])
      .find((btn) => btn.textContent?.includes('Thử tải lại'));
    await act(async () => {
      retryBtn?.click();
    });
    await settle();
    expect(container?.querySelector('[data-testid="calendar-error-banner"]')).toBeNull();
    expect(container?.querySelector('[data-testid="calendar-grid"]')).not.toBeNull();
  });

  it('dismisses overflow popover on Escape and outside pointerdown, restores focus, auto-closes when empty, and renders truncated banner', async () => {
    mockAuth(async () => ({ ...busySchedule, truncated: true }));
    await renderView({ initialAnchorDate: new Date(2026, 11, 10) });
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="calendar-mode-week"]')?.click());
    await settle();

    // W3: Truncated amber status banner renders cleanly.
    const truncatedBanner = container?.querySelector('[data-testid="calendar-truncated-banner"]');
    expect(truncatedBanner).not.toBeNull();
    expect(truncatedBanner?.getAttribute('role')).toBe('status');
    expect(truncatedBanner?.textContent).toContain('2.000');

    const overflowBtn = container?.querySelector<HTMLButtonElement>('[data-testid="calendar-day-overflow"]');
    expect(overflowBtn).not.toBeNull();

    // Open and dismiss via document Escape -> popover closes and focus returns to trigger button.
    await act(async () => {
      overflowBtn?.click();
    });
    expect(container?.querySelector('[data-testid="calendar-overflow-popover"]')).not.toBeNull();
    await act(async () => {
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    });
    expect(container?.querySelector('[data-testid="calendar-overflow-popover"]')).toBeNull();
    expect(document.activeElement).toBe(overflowBtn);

    // Re-open and dismiss via outside pointerdown -> popover closes.
    await act(async () => {
      overflowBtn?.click();
    });
    expect(container?.querySelector('[data-testid="calendar-overflow-popover"]')).not.toBeNull();
    const heading = container?.querySelector<HTMLElement>('[data-testid="calendar-period-heading"]');
    await act(async () => {
      heading?.dispatchEvent(new Event('pointerdown', { bubbles: true }));
    });
    expect(container?.querySelector('[data-testid="calendar-overflow-popover"]')).toBeNull();

    // Re-open and filter out all tasks -> popover auto-closes cleanly.
    await act(async () => {
      overflowBtn?.click();
    });
    expect(container?.querySelector('[data-testid="calendar-overflow-popover"]')).not.toBeNull();
    await renderView({ initialAnchorDate: new Date(2026, 11, 10), filters: { ...EMPTY_BOARD_FILTERS, text: 'non-existent-task-query' } });
    expect(container?.querySelector('[data-testid="calendar-overflow-popover"]')).toBeNull();
  });

  it('offers the next open deadlines of the loaded period', async () => {
    const later = (id: string, title: string, day: string, patch = {}) => ({ ...makeTask(id, id.toUpperCase(), title, day), dueDate: `${day}T09:00:00Z`, ...patch });
    mockAuth(async () => ({
      ...sampleSchedule,
      tasks: [
        later('a', 'Past', '2026-12-10'), later('b', 'Closed', '2026-12-14', { statusCategory: 'DONE' }),
        later('c', 'Next', '2026-12-15'), later('d', 'Next too', '2026-12-15'), later('e', 'Third', '2026-12-20'),
        // Spans the period, but its deadline lies after it, where other deadlines were not loaded.
        later('f', 'Beyond', '2027-02-07', { startDate: '2026-12-21T09:00:00Z' }),
      ],
    }));
    await renderView();
    const rows = Array.from(container?.querySelectorAll<HTMLButtonElement>('[data-testid="calendar-upcoming"] button') ?? []);
    expect(rows.map((row) => row.textContent)).toEqual(['15/12Next+1', '20/12Third']);
    expect(container?.querySelector('[data-testid="calendar-upcoming"]')?.textContent).toContain('đã tải');
    await act(async () => rows[0].click());
    expect(document.activeElement?.getAttribute('data-testid')).toBe('calendar-day-2026-12-15');
  });
});
