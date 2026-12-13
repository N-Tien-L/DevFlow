// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import {
  ApiError,
  type BoardResponse,
  type BurndownReportResponse,
  type CfdReportResponse,
  type DurationReportResponse,
  type WorkloadReportResponse,
} from '../types/board';
import BoardReportsPage from './BoardReportsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const BOARD: BoardResponse = {
  id: 'b-1',
  workspaceId: 'ws-1',
  name: 'Scrum Board',
  description: null,
  archived: false,
  createdAt: '2026-12-01T00:00:00Z',
  updatedAt: '2026-12-01T00:00:00Z',
  columns: [],
};

const CYCLE_TIME: DurationReportResponse = {
  boardId: 'b-1',
  sprintId: null,
  generatedAt: '2026-12-13T00:00:00Z',
  windowDays: 30,
  completedCount: 3,
  averageHours: 38,
  medianHours: 36,
  p85Hours: 61.2,
  histogram: [
    { label: '< 4h', minHours: 0, maxHours: 4, count: 0 },
    { label: '4h - 24h', minHours: 4, maxHours: 24, count: 1 },
    { label: '1d - 3d', minHours: 24, maxHours: 72, count: 1 },
    { label: '3d - 7d', minHours: 72, maxHours: 168, count: 1 },
    { label: '> 7d', minHours: 168, maxHours: null, count: 0 },
  ],
};

const LEAD_TIME: DurationReportResponse = {
  boardId: 'b-1',
  sprintId: null,
  generatedAt: '2026-12-13T00:00:00Z',
  windowDays: 30,
  completedCount: 4,
  averageHours: 36,
  medianHours: 34,
  p85Hours: 67.7,
  histogram: [
    { label: '< 4h', minHours: 0, maxHours: 4, count: 1 },
    { label: '4h - 24h', minHours: 4, maxHours: 24, count: 1 },
    { label: '1d - 3d', minHours: 24, maxHours: 72, count: 1 },
    { label: '3d - 7d', minHours: 72, maxHours: 168, count: 1 },
    { label: '> 7d', minHours: 168, maxHours: null, count: 0 },
  ],
};

const CFD: CfdReportResponse = {
  boardId: 'b-1',
  sprintId: null,
  generatedAt: '2026-12-13T00:00:00Z',
  windowDays: 30,
  series: [
    { date: '2026-12-11', todoCount: 4, inProgressCount: 2, inReviewCount: 0, doneCount: 1 },
    { date: '2026-12-12', todoCount: 2, inProgressCount: 2, inReviewCount: 1, doneCount: 2 },
    { date: '2026-12-13', todoCount: 1, inProgressCount: 1, inReviewCount: 1, doneCount: 4 },
  ],
};

const BURNDOWN: BurndownReportResponse = {
  boardId: 'b-1',
  sprintId: 's-1',
  sprintName: 'Sprint 42',
  sprintStatus: 'ACTIVE',
  startDate: '2026-12-09',
  endDate: '2026-12-15',
  generatedAt: '2026-12-13T00:00:00Z',
  totalTasks: 6,
  completedTasks: 4,
  totalStoryPoints: 24,
  completedStoryPoints: 8,
  series: [
    { date: '2026-12-09', idealRemainingPoints: 24, actualRemainingPoints: 21, idealRemainingTasks: 6, actualRemainingTasks: 5 },
    { date: '2026-12-12', idealRemainingPoints: 12, actualRemainingPoints: 16, idealRemainingTasks: 3, actualRemainingTasks: 2 },
    { date: '2026-12-15', idealRemainingPoints: 0, actualRemainingPoints: null, idealRemainingTasks: 0, actualRemainingTasks: null },
  ],
};

const WORKLOAD: WorkloadReportResponse = {
  boardId: 'b-1',
  sprintId: null,
  generatedAt: '2026-12-13T00:00:00Z',
  maxTasksThreshold: 5,
  maxPointsThreshold: 13,
  totalActiveTasks: 4,
  totalActiveStoryPoints: 24,
  unassignedTaskCount: 1,
  unassignedStoryPoints: 5,
  unassignedOverdueCount: 1,
  overloadedMemberCount: 1,
  members: [
    { assigneeId: 'dev-a', assigneeName: 'Nguyễn Văn A', taskCount: 2, storyPoints: 16, overdueCount: 1, overloaded: true },
    { assigneeId: 'dev-b', assigneeName: 'Trần Thị B', taskCount: 1, storyPoints: 3, overdueCount: 0, overloaded: false },
  ],
};

describe('BoardReportsPage', () => {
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

  function mockAuth(requestImpl: (path: string, init?: RequestInit) => Promise<unknown>) {
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'lead@devflow.vn', fullName: 'Tech Lead', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: vi.fn(requestImpl) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  }

  async function renderPage() {
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={['/boards/b-1/reports']}>
          <Routes>
            <Route path="/boards/:boardId/reports" element={<BoardReportsPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await act(async () => {
      await Promise.resolve();
    });
  }

  it('renders Cycle Time, Lead Time, CFD, Burndown SVG charts and highlights overloaded developer', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/boards/b-1') return BOARD;
      if (path === '/api/v1/boards/b-1/sprints') return [];
      if (path.startsWith('/api/v1/auth/workspaces/ws-1/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith('/api/v1/boards/b-1/reports/cycle-time')) return CYCLE_TIME;
      if (path.startsWith('/api/v1/boards/b-1/reports/lead-time')) return LEAD_TIME;
      if (path.startsWith('/api/v1/boards/b-1/reports/cfd')) return CFD;
      if (path.startsWith('/api/v1/boards/b-1/reports/burndown')) return BURNDOWN;
      if (path.startsWith('/api/v1/boards/b-1/reports/workload')) return WORKLOAD;
      return {};
    });

    await renderPage();

    // Burndown, CFD, Cycle Time, Lead Time SVG charts rendered
    const svgs = container?.querySelectorAll('svg[role="img"]') ?? [];
    expect(svgs.length).toBe(4);
    expect(container?.textContent).toContain('Sprint 42');
    expect(container?.textContent).toContain('8/24 pts');
    expect(container?.querySelector('[data-testid="Cycle Time-avg"]')?.textContent).toContain('38h');
    expect(container?.querySelector('[data-testid="Lead Time-median"]')?.textContent).toContain('34h');

    // Workload overload warning alert and member badge for Dev A (16 pts > 13)
    const alert = container?.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('Phát hiện 1 thành viên đang quá tải');

    const devACard = container?.querySelector('[data-testid="workload-member-dev-a"]');
    const devBCard = container?.querySelector('[data-testid="workload-member-dev-b"]');
    expect(devACard?.textContent).toContain('Nguyễn Văn A');
    expect(devACard?.textContent).toContain('Quá tải');
    expect(devACard?.textContent).toContain('16/13 pts');
    expect(devBCard?.textContent).toContain('Trần Thị B');
    expect(devBCard?.textContent).not.toContain('Quá tải');
  });

  it('shows safe Vietnamese error message when reports are rate-limited (429)', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/boards/b-1') return BOARD;
      if (path === '/api/v1/boards/b-1/sprints') return [];
      if (path.startsWith('/api/v1/boards/b-1/reports/')) {
        throw new ApiError('raw rate limit detail', 429, {
          status: 429,
          code: 'RATE_LIMIT_EXCEEDED',
          retryAfterSeconds: 12,
        });
      }
      return {};
    });

    await renderPage();

    expect(container?.textContent).toContain('12 giây');
    expect(container?.textContent).not.toContain('raw rate limit detail');
  });
});
