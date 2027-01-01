// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { BoardColumn, TaskListItem } from '../../types/board';
import type { CiStatus, PullRequestStatus, TaskGitSummary } from '../../types/gitci';
import type { RiskLabel, RiskReasonCode } from '../../types/risk';
import { TaskCard, type TaskCardProps } from './TaskCard';

vi.mock('@dnd-kit/react', () => ({
  useDraggable: () => ({ ref: () => undefined, handleRef: () => undefined, isDragging: false }),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const SHA = 'a'.repeat(40);
const baseColumn: BoardColumn = {
  id: 'col-1',
  boardId: 'board-1',
  name: 'In Progress',
  position: 0,
  statusCategory: 'IN_PROGRESS',
  createdAt: '2026-11-27T08:00:00Z',
  updatedAt: '2026-11-27T08:00:00Z',
  tasks: [],
  totalElements: 1,
  totalPages: 1,
  loadedPages: 1,
  complete: true,
  loading: false,
  error: null,
};
const otherColumn: BoardColumn = {
  ...baseColumn,
  id: 'col-2',
  name: 'Done',
  position: 1,
  statusCategory: 'DONE',
};
const baseTask: TaskListItem = {
  id: '22222222-2222-4222-8222-222222222222',
  taskKey: 'T-026',
  columnId: 'col-1',
  title: 'Hiển thị Git & CI badges trên thẻ task',
  priority: 'HIGH',
  assigneeId: null,
  dueDate: null,
  position: 0,
  statusCategory: 'IN_PROGRESS',
  labels: [],
  updatedAt: '2026-11-27T08:00:00Z',
};

function makeSummary(overrides: Partial<TaskGitSummary> = {}): TaskGitSummary {
  return {
    taskId: baseTask.id,
    commitCount: 3,
    latestCommit: {
      sha: SHA,
      shortSha: 'aaaaaaa',
      messagePreview: 'feat: render git badges',
      url: `https://github.com/devflow/web/commit/${SHA}`,
      committedAt: '2026-11-27T09:00:00Z',
      repositoryName: 'devflow/web',
    },
    prCount: 2,
    openPrCount: 1,
    primaryPr: {
      prNumber: 42,
      title: 'T-026 Render Git & CI badges',
      status: 'OPEN',
      url: 'https://github.com/devflow/web/pull/42',
      sourceBranch: 'feature/T-026',
      updatedAt: '2026-11-27T09:05:00Z',
      repositoryName: 'devflow/web',
    },
    ci: {
      status: 'FAILED',
      providerConclusion: 'failure',
      failedRunCount: 2,
      runId: '9910',
      runAttempt: 1,
      commitSha: SHA,
      repositoryName: 'devflow/web',
      url: 'https://github.com/devflow/web/actions/runs/9910/attempts/1',
      finishedAt: '2026-11-27T09:06:00Z',
      staleForLatestCommit: false,
    },
    ...overrides,
  };
}

describe('TaskCard & TaskGitBadges', () => {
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
  });

  function renderCard(
    gitSummary?: TaskGitSummary,
    options?: { disabled?: boolean; onOpenTask?: TaskCardProps['onOpenTask']; taskOverrides?: Partial<TaskListItem>; riskLabel?: RiskLabel },
  ) {
    const onOpenTask = options?.onOpenTask ?? vi.fn<TaskCardProps['onOpenTask']>();
    act(() => {
      root?.render(
        <TaskCard
          task={{ ...baseTask, ...options?.taskOverrides }}
          column={baseColumn}
          columns={[baseColumn, otherColumn]}
          gitSummary={gitSummary}
          riskLabel={options?.riskLabel}
          isAssignedToMe={false}
          disabled={Boolean(options?.disabled)}
          onMoveTask={vi.fn()}
          onOpenTask={onOpenTask}
        />,
      );
    });
    return onOpenTask;
  }

  it('omits Git/CI badge row completely when task has no linked Git or CI data (UI-01)', () => {
    renderCard(undefined);
    expect(container?.querySelector('[data-testid="task-git-badges"]')).toBeNull();
    expect(container?.textContent).not.toContain('CI lỗi');
  });

  it('renders commit, PR, and red CI warning links safely without triggering modal open (UI-02, UI-03, UI-04, UI-07, UI-13)', () => {
    const onOpenTask = renderCard(makeSummary());

    const badgeRow = container?.querySelector('[data-testid="task-git-badges"]');
    expect(badgeRow).not.toBeNull();

    // Never nest <a> inside <button> (HTML5 interactive nesting validity)
    expect(container?.querySelectorAll('button a')).toHaveLength(0);
    expect(container?.querySelectorAll('a button')).toHaveLength(0);

    const links = Array.from(badgeRow?.querySelectorAll('a') ?? []);
    expect(links).toHaveLength(3);

    // Commit link
    expect(links[0].getAttribute('href')).toBe(`https://github.com/devflow/web/commit/${SHA}`);
    expect(links[0].getAttribute('target')).toBe('_blank');
    expect(links[0].getAttribute('rel')).toBe('noopener noreferrer');
    expect(links[0].textContent).toContain('3');
    expect(links[0].getAttribute('title')).toContain('aaaaaaa: feat: render git badges');

    // PR link (#42 +1)
    expect(links[1].getAttribute('href')).toBe('https://github.com/devflow/web/pull/42');
    expect(links[1].textContent).toContain('#42 +1');
    expect(links[1].className).toContain('emerald');

    // CI failure warning badge
    expect(links[2].getAttribute('href')).toBe('https://github.com/devflow/web/actions/runs/9910/attempts/1');
    expect(links[2].getAttribute('data-ci-status')).toBe('FAILED');
    expect(links[2].textContent).toContain('CI lỗi (2)');
    expect(links[2].className).toContain('rose');

    // Clicking any badge link does NOT open TaskDetailModal
    for (const link of links) {
      link.addEventListener('click', (e) => e.preventDefault());
      act(() => {
        link.click();
      });
    }
    expect(onOpenTask).not.toHaveBeenCalled();

    // Clicking task title still opens TaskDetailModal
    const titleButton = container?.querySelector<HTMLButtonElement>('h3 button');
    act(() => {
      titleButton?.click();
    });
    expect(onOpenTask).toHaveBeenCalledTimes(1);
    expect(onOpenTask).toHaveBeenCalledWith(baseTask.id, titleButton);
  });

  it('opens the detail from an empty part of the card, but not from its controls or after a press on the handle', () => {
    const onOpenTask = renderCard(undefined);
    const card = container?.querySelector('article') as HTMLElement;
    const click = (from: Element, to: Element) => act(() => {
      from.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true }));
      to.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    });
    const [handle, title] = Array.from(card.querySelectorAll('button'));
    const move = card.querySelector('select')!;

    click(handle, card);
    click(handle, handle);
    click(move, move);
    expect(onOpenTask).not.toHaveBeenCalled();
    click(card, card);
    expect(onOpenTask).toHaveBeenCalledExactlyOnceWith(baseTask.id, title);
    click(title, title);
    expect(onOpenTask).toHaveBeenCalledTimes(2);
  });

  it('renders distinct PR states (OPEN, MERGED, CLOSED) and all CI statuses accurately (UI-03, UI-05)', () => {
    const prStates: Array<{ status: PullRequestStatus; tone: string; label: string }> = [
      { status: 'OPEN', tone: 'emerald', label: 'Đang mở' },
      { status: 'MERGED', tone: 'violet', label: 'Đã merge' },
      { status: 'CLOSED', tone: 'slate', label: 'Đã đóng' },
    ];
    for (const { status, tone, label } of prStates) {
      renderCard(makeSummary({
        commitCount: 0,
        latestCommit: null,
        ci: null,
        prCount: 1,
        primaryPr: { ...makeSummary().primaryPr!, status },
      }));
      const prLink = container?.querySelector('[data-testid="task-git-badges"] a');
      expect(prLink?.className).toContain(tone);
      expect(prLink?.getAttribute('title')).toContain(label);
    }

    const ciCases: Array<{ status: CiStatus; expectedLabel: string }> = [
      { status: 'SUCCESS', expectedLabel: 'CI đạt' },
      { status: 'RUNNING', expectedLabel: 'CI đang chạy' },
      { status: 'PENDING', expectedLabel: 'CI chờ chạy' },
      { status: 'TIMED_OUT', expectedLabel: 'CI quá hạn' },
      { status: 'ACTION_REQUIRED', expectedLabel: 'CI cần xử lý' },
      { status: 'CANCELLED', expectedLabel: 'CI đã hủy' },
      { status: 'SKIPPED', expectedLabel: 'CI bỏ qua' },
      { status: 'NEUTRAL', expectedLabel: 'CI khác' },
      { status: 'STALE', expectedLabel: 'CI cũ' },
      { status: 'UNKNOWN', expectedLabel: 'CI khác' },
    ];
    for (const { status, expectedLabel } of ciCases) {
      renderCard(makeSummary({
        commitCount: 0,
        latestCommit: null,
        prCount: 0,
        primaryPr: null,
        ci: { ...makeSummary().ci!, status, failedRunCount: 0 },
      }));
      const ciBadge = container?.querySelector(`[data-ci-status="${status}"]`);
      expect(ciBadge?.textContent).toContain(expectedLabel);
    }
  });

  it('shows stale CI tooltip, degrades unsafe/missing URLs to spans, escapes XSS payloads, and stays clickable when card is disabled/archived (UI-06, UI-12, SEC-09, SEC-10)', () => {
    const xss = '<img src=x onerror="window.__xss=1">';
    renderCard(
      makeSummary({
        latestCommit: {
          ...makeSummary().latestCommit!,
          messagePreview: xss,
          url: 'javascript:alert(1)',
        },
        primaryPr: {
          ...makeSummary().primaryPr!,
          title: xss,
          url: null,
        },
        ci: {
          ...makeSummary().ci!,
          url: 'https://github.com/devflow/web/actions/runs/9910/attempts/1',
          staleForLatestCommit: true,
        },
      }),
      { disabled: true },
    );

    const badgeRow = container?.querySelector('[data-testid="task-git-badges"]');
    // Only the safe CI URL becomes an <a>; commit (unsafe JS URL) & PR (null URL) degrade to non-link <span>
    const links = badgeRow?.querySelectorAll('a') ?? [];
    expect(links).toHaveLength(1);
    expect(links[0].getAttribute('data-ci-status')).toBe('FAILED');
    expect(links[0].getAttribute('data-ci-stale')).toBe('true');
    expect(links[0].textContent).toContain('· cũ');
    expect(links[0].className).toContain('border-dashed');
    expect(links[0].className).not.toContain('bg-rose-50');
    expect(links[0].getAttribute('title')).toContain('commit mới nhất chưa có CI');
    expect(links[0].getAttribute('aria-label')).toContain('commit mới nhất chưa có CI');

    // No executable <img> or <script> injected into DOM
    expect(container?.querySelector('img[src="x"]')).toBeNull();
    expect(container?.querySelector('script')).toBeNull();
    // Archived/disabled card disables drag handle & move button, while keeping GitHub badge link active
    expect(container?.querySelector<HTMLButtonElement>('button[aria-label^="Kéo để di chuyển"]')?.disabled).toBe(true);
    expect(links[0].getAttribute('href')).toBe('https://github.com/devflow/web/actions/runs/9910/attempts/1');
  });

  it('renders Blocked badge, issueType chip, and storyPoints badge accurately (T-066)', () => {
    act(() => {
      root?.render(
        <TaskCard
          task={{ ...baseTask, issueType: 'BUG', storyPoints: 8, blockedByCount: 2, blocked: true }}
          column={baseColumn}
          columns={[baseColumn, otherColumn]}
          isAssignedToMe={false}
          disabled={false}
          onMoveTask={vi.fn()}
          onOpenTask={vi.fn()}
        />,
      );
    });

    expect(container?.querySelector('[data-testid="task-issue-type-badge"]')?.getAttribute('data-issue-type')).toBe('BUG');
    expect(container?.querySelector('[data-testid="task-issue-type-badge"]')?.textContent).toBe('Lỗi');
    expect(container?.querySelector('[data-testid="task-story-points-badge"]')?.textContent).toBe('8 pts');
    expect(container?.querySelector('[data-testid="task-blocked-badge"]')?.textContent).toBe('Đang bị chặn bởi 2 công việc chưa hoàn thành');

    // When unblocked and storyPoints is null, both Blocked and storyPoints badges disappear
    act(() => {
      root?.render(
        <TaskCard
          task={{ ...baseTask, issueType: 'FEATURE', storyPoints: null, blockedByCount: 0, blocked: false }}
          column={baseColumn}
          columns={[baseColumn, otherColumn]}
          isAssignedToMe={false}
          disabled={false}
          onMoveTask={vi.fn()}
          onOpenTask={vi.fn()}
        />,
      );
    });

    expect(container?.querySelector('[data-testid="task-issue-type-badge"]')?.getAttribute('data-issue-type')).toBe('FEATURE');
    expect(container?.querySelector('[data-testid="task-story-points-badge"]')).toBeNull();
    expect(container?.querySelector('[data-testid="task-blocked-badge"]')).toBeNull();
  });

  it('shows a signal only when it says something, with the words in the tooltip and read out', () => {
    renderCard(undefined, { taskOverrides: { priority: 'MEDIUM', issueType: 'TASK' } });
    expect(container?.querySelector('[data-testid="task-priority"]')).toBeNull();
    expect(container?.querySelector('[data-testid="task-issue-type-badge"]')).toBeNull();
    expect(container?.querySelector('[data-testid="task-due"]')?.textContent).toBe('Chưa đặt');

    renderCard(makeSummary(), { taskOverrides: { priority: 'URGENT', blockedByCount: 2, labels: [{ id: 'l1', name: 'board', color: '#111111' }, { id: 'l2', name: 'ui', color: '#222222' }] } });
    for (const [testId, words] of [['task-priority', 'Ưu tiên: Khẩn cấp'], ['task-blocked-badge', 'Đang bị chặn bởi 2 công việc chưa hoàn thành']]) {
      const signal = container?.querySelector(`[data-testid="${testId}"]`);
      expect(signal?.getAttribute('title')).toBe(words);
      expect(signal?.textContent).toBe(words);
    }
    renderCard(undefined, { taskOverrides: { storyPoints: 1 } });
    const points = container!.querySelector('[data-testid="task-story-points-badge"]')!;
    // The short "pts" is only seen; the words are the name of the sign.
    expect([points.getAttribute('role'), points.getAttribute('aria-label'), points.getAttribute('title')])
      .toEqual(['img', 'Story Points: 1', 'Story Points: 1']);
    renderCard(makeSummary(), { taskOverrides: { priority: 'URGENT', blockedByCount: 2, labels: [{ id: 'l1', name: 'board', color: '#111111' }, { id: 'l2', name: 'ui', color: '#222222' }] } });
    // The first row has the ID and the label before the handle; the second label is counted and still read out.
    const first = container!.querySelector('article')!.firstElementChild!;
    expect(first.textContent).toContain('T-026');
    expect(first.lastElementChild?.getAttribute('aria-label')).toContain('Kéo để di chuyển');
    expect(Array.from(first.querySelectorAll('li')).map((label) => label.textContent)).toEqual(['board', 'ui', '+1']);
    // CI and pull request stand in the last row beside the date.
    expect(container?.querySelector('[data-testid="task-due"]')?.parentElement?.querySelector('[data-testid="task-git-badges"]')).not.toBeNull();
  });

  it('moves the card with one choice in the list, and an arrow key opens the list instead of moving', () => {
    const onMoveTask = vi.fn();
    act(() => root?.render(
      <TaskCard task={baseTask} column={baseColumn} columns={[baseColumn, otherColumn]} isAssignedToMe={false} disabled={false} onMoveTask={onMoveTask} onOpenTask={vi.fn()} />,
    ));
    const select = container!.querySelector<HTMLSelectElement>('select[aria-label="Chuyển cột cho T-026"]')!;
    expect(Array.from(select.options).map((option) => option.textContent)).toEqual(['In Progress', 'Done']);
    const showPicker = vi.fn();
    select.showPicker = showPicker;
    const arrow = new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true });
    act(() => { select.dispatchEvent(arrow); });
    expect(arrow.defaultPrevented).toBe(true);
    expect(showPicker).toHaveBeenCalledOnce();
    expect(onMoveTask).not.toHaveBeenCalled();
    act(() => {
      select.value = 'col-2';
      select.dispatchEvent(new Event('change', { bubbles: true }));
    });
    expect(onMoveTask).toHaveBeenCalledExactlyOnceWith(baseTask.id, 'col-2');
  });

  it('omits checklist counter when total is 0 and renders live x/y progress badge with completion styling (T-065)', () => {
    renderCard(undefined, { taskOverrides: { checklistCompleted: 0, checklistTotal: 0 } });
    expect(container?.querySelector('[data-testid="task-checklist-badge"]')).toBeNull();

    renderCard(undefined, { taskOverrides: { checklistCompleted: 1, checklistTotal: 3 } });
    const partialBadge = container?.querySelector('[data-testid="task-checklist-badge"]');
    expect(partialBadge?.textContent).toContain('1/3');
    expect(partialBadge?.className).toContain('slate');

    renderCard(undefined, { taskOverrides: { checklistCompleted: 3, checklistTotal: 3 } });
    const doneBadge = container?.querySelector('[data-testid="task-checklist-badge"]');
    expect(doneBadge?.textContent).toContain('3/3');
    expect(doneBadge?.className).toContain('emerald');
  });

  it('renders attachment count badge only when task has attachments (T-067)', () => {
    renderCard(undefined, { taskOverrides: { attachmentCount: 0 } });
    expect(container?.querySelector('[data-testid="task-attachment-count"]')).toBeNull();

    renderCard(undefined, { taskOverrides: { attachmentCount: 3 } });
    const badge = container?.querySelector('[data-testid="task-attachment-count"]');
    expect(badge).not.toBeNull();
    expect(badge?.textContent).toContain('3');
    expect(badge?.getAttribute('aria-label')).toBe('3 tệp đính kèm');
  });

  it('shows the risk label as text with an icon, the screen reader name and dark classes for every reason code', () => {
    renderCard(undefined, { riskLabel: undefined });
    expect(container?.querySelector('[data-testid="task-risk-label"]')).toBeNull();

    const cases: Array<[RiskReasonCode, number, string]> = [
      ['OVERDUE', 3, 'quá hạn 3 giờ'],
      ['NOT_STARTED', 20, 'còn 20 giờ và chưa bắt đầu'],
      ['NOT_FINISHED', 0, 'còn dưới 1 giờ và chưa xong'],
      ['SLOW_PACE', 1, 'còn 1 giờ và nhịp làm chưa theo kịp'],
      ['LARGE', 55, 'việc lớn'],
      ['URGENT', 55, 'ưu tiên khẩn cấp'],
      ['BLOCKED', 55, 'đang bị chặn'],
      ['CI_FAILED', 55, 'CI đang lỗi'],
    ];
    for (const [code, hours, sentence] of cases) {
      renderCard(undefined, {
        riskLabel: { taskId: baseTask.id, severity: 'HIGH', reasons: [{ code, hours }] },
      });
      const label = container?.querySelector('[data-testid="task-risk-label"]');
      const text = `Nguy cơ cao: ${sentence}`;
      expect(label?.textContent).toBe(text);
      expect(label?.getAttribute('role')).toBe('img');
      expect(label?.getAttribute('aria-label')).toBe(text);
      expect(label?.getAttribute('title')).toBe(text);
      expect(label?.getAttribute('data-severity')).toBe('HIGH');
      expect(label?.className).toContain('dark:');
      expect(label?.querySelector('svg')?.getAttribute('aria-hidden')).toBe('true');
    }
  });

  it('shows the severity words for medium and low risk', () => {
    renderCard(undefined, {
      riskLabel: { taskId: baseTask.id, severity: 'MEDIUM', reasons: [{ code: 'LARGE', hours: 55 }] },
    });
    expect(container?.querySelector('[data-testid="task-risk-label"]')?.textContent).toBe('Nguy cơ vừa: việc lớn');
    renderCard(undefined, {
      riskLabel: { taskId: baseTask.id, severity: 'LOW', reasons: [{ code: 'SLOW_PACE', hours: 80 }] },
    });
    expect(container?.querySelector('[data-testid="task-risk-label"]')?.textContent)
      .toBe('Nguy cơ thấp: còn 80 giờ và nhịp làm chưa theo kịp');
  });
});
