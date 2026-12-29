// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError } from '../../types/board';
import { clearSuggestedFixCache, TaskAiFixSection } from './TaskAiFixSection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

function setNativeValue(element: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

function fixPayload(overrides: Record<string, unknown> = {}) {
  return {
    workspaceId: 'ws-1',
    taskId: 'task-1',
    pipelineId: '12345',
    providerRunId: '987',
    runAttempt: 2,
    summary: 'Thiếu import nên build thất bại.',
    steps: ['Thêm import còn thiếu', 'Chạy lại gradlew test'],
    diff: '--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-old\n+new\n',
    confidence: 'MEDIUM',
    caveats: ['Chưa xác nhận với môi trường CI thật.'],
    ...overrides,
  };
}

const failedRun = { status: 'ready', runKey: 'repo-1:987:2' } as const;

function summaryNotFound(detail: string) {
  return new ApiError(detail, 404, { status: 404, code: 'CI_SUMMARY_NOT_FOUND', detail });
}

describe('TaskAiFixSection', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    clearSuggestedFixCache();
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
    Reflect.deleteProperty(navigator, 'clipboard');
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    return request;
  }

  function stubClipboard(writeText: (text: string) => Promise<void>) {
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText: vi.fn(writeText) } });
  }

  function button(label: string) {
    return Array.from(container!.querySelectorAll<HTMLButtonElement>('button'))
      .find((item) => item.textContent?.trim() === label);
  }

  const mount = (props: Partial<Parameters<typeof TaskAiFixSection>[0]> = {}) =>
    act(async () => root?.render(
      <TaskAiFixSection workspaceId="ws-1" taskId="task-1" canEdit failedCi={failedRun} onChecklistChanged={vi.fn()} {...props} />,
    ));

  it('shows an in-place loading panel then the diff-first remediation as plain text', async () => {
    const hostile = '<img src=x onerror="alert(1)">';
    let resolveFix!: (value: unknown) => void;
    const pending = new Promise((resolve) => { resolveFix = resolve; });
    mockAuth(async () => pending);
    await mount();

    const panel = container!.querySelector('[data-testid="ai-fix-remediation"]');
    expect(panel).not.toBeNull();
    expect(panel!.textContent).toContain('Đang phân tích lỗi CI');

    await act(async () => resolveFix(fixPayload({
      summary: hostile,
      steps: ['Thêm import còn thiếu', 'Chạy lại gradlew test', '<script>alert(1)</script>'],
    })));
    await settle();

    const loaded = container!.querySelector('[data-testid="ai-fix-remediation"]');
    expect(loaded).toBe(panel);
    expect(loaded!.querySelector('pre code')?.textContent).toContain('@@ -1 +1 @@');
    // Numbered steps render as an ordered list, never as injected markup.
    expect(loaded!.querySelector('ol')?.textContent).toContain('Thêm import còn thiếu');
    expect(loaded!.querySelector('ol')?.textContent).toContain('Chạy lại gradlew test');
    expect(loaded!.querySelector('ol')?.textContent).toContain('<script>alert(1)</script>');
    expect(container!.textContent).toContain('Trung bình');
    expect(container!.textContent).toContain('Chưa xác nhận với môi trường CI thật.');
    // Hostile model output stays inert: no element is ever created from it.
    expect(loaded!.querySelectorAll('img, script, iframe')).toHaveLength(0);
    expect(loaded!.textContent).toContain(hostile);
  });

  it('falls back to numbered steps when the fix carries no diff', async () => {
    mockAuth(async () => fixPayload({ diff: null }));
    await mount();
    await settle();

    expect(container!.querySelector('pre')).toBeNull();
    const steps = Array.from(container!.querySelectorAll('ol li')).map((item) => item.textContent);
    expect(steps).toEqual(['Thêm import còn thiếu', 'Chạy lại gradlew test']);
  });

  it('explains a pre-V39 unlinked failure and offers no MCP handoff copy control', async () => {
    mockAuth(async () => {
      throw summaryNotFound('No linked CI failure is recorded for this task in this workspace. Failures recorded prior to V39 are not backfilled.');
    });
    await mount();
    await settle();

    expect(container!.textContent).toContain('Những lần chạy thất bại quá cũ không được bổ sung lại');
    expect(container!.textContent).not.toMatch(/V\d/);
    expect(button('Sao chép lệnh MCP')).toBeUndefined();
  });

  it('treats a still-processing summary as retryable and retries on demand', async () => {
    let attempt = 0;
    mockAuth(async () => {
      attempt += 1;
      if (attempt === 1) throw summaryNotFound('The CI failure log for this attempt is still being processed. Please retry shortly.');
      return fixPayload({ diff: null });
    });
    await mount();
    await settle();

    expect(container!.textContent).toContain('đang được xử lý');
    await act(async () => button('Thử lại')!.click());
    await settle();

    expect(attempt).toBe(2);
    expect(container!.textContent).toContain('Thêm import còn thiếu');
  });

  it('explains a terminal log state instead of promising a summary', async () => {
    mockAuth(async () => {
      throw summaryNotFound('The CI failure log for this attempt ended in the terminal state EXPIRED, so a summary will not appear for this attempt.');
    });
    await mount();
    await settle();

    expect(container!.textContent).toContain('sẽ không có bản tóm tắt');
    expect(button('Thử lại')).toBeUndefined();
  });

  it('maps a rate limit to a wait message and keeps unsaved task edits across a retry', async () => {
    let attempt = 0;
    mockAuth(async () => {
      attempt += 1;
      if (attempt === 1) throw new ApiError('AI đang bận.', 429, { status: 429, code: 'AI_RATE_LIMITED', retryAfterSeconds: 42 });
      return fixPayload({ diff: null });
    });

    await act(async () => root?.render(
      <div>
        <input aria-label="Tiêu đề công việc" defaultValue="" />
        <TaskAiFixSection workspaceId="ws-1" taskId="task-1" canEdit failedCi={failedRun} onChecklistChanged={vi.fn()} />
      </div>,
    ));
    await settle();

    const title = container!.querySelector<HTMLInputElement>('input[aria-label="Tiêu đề công việc"]')!;
    await act(async () => setNativeValue(title, 'Bản nháp chưa lưu'));
    expect(container!.textContent).toContain('42 giây');

    await act(async () => button('Thử lại')!.click());
    await settle();

    expect(attempt).toBe(2);
    expect(container!.querySelector<HTMLInputElement>('input[aria-label="Tiêu đề công việc"]')!.value).toBe('Bản nháp chưa lưu');
    expect(container!.textContent).toContain('Thêm import còn thiếu');
  });

  it('maps a status 0 timeout to a retryable message', async () => {
    mockAuth(async () => {
      throw new ApiError('Máy chủ phản hồi quá lâu.', 0);
    });
    await mount();
    await settle();

    expect(container!.textContent).toContain('quá thời gian chờ');
    expect(button('Thử lại')).toBeDefined();
  });

  it('maps task and workspace failures to their own copy without retry-forever wording', async () => {
    mockAuth(async () => {
      throw new ApiError('Không tìm thấy công việc.', 404, { status: 404, code: 'TASK_NOT_FOUND' });
    });
    await mount();
    await settle();
    expect(container!.textContent).toContain('Không tìm thấy công việc này');
  });

  it('copies the MCP handoff command and confirms the write', async () => {
    mockAuth(async () => fixPayload());
    stubClipboard(async () => undefined);
    await mount();
    await settle();

    await act(async () => button('Sao chép lệnh MCP')!.click());
    await settle();

    expect(navigator.clipboard.writeText).toHaveBeenCalledWith(
      'lookupTaskFailure(workspaceId="ws-1", taskId="task-1")',
    );
    expect(container!.textContent).toContain('Đã sao chép');
  });

  it('reveals a selectable manual command when the clipboard is refused', async () => {
    mockAuth(async () => fixPayload());
    stubClipboard(async () => {
      throw new DOMException('denied', 'NotAllowedError');
    });
    Object.defineProperty(document, 'execCommand', { configurable: true, value: vi.fn(() => false) });
    await mount();
    await settle();

    await act(async () => button('Sao chép lệnh MCP')!.click());
    await settle();

    const manual = container!.querySelector<HTMLTextAreaElement>('textarea[readonly]');
    expect(manual).not.toBeNull();
    expect(manual!.value).toBe('lookupTaskFailure(workspaceId="ws-1", taskId="task-1")');
    expect(container!.textContent).toContain('sao chép thủ công');
  });

  it('copies the remediation as plain-text Markdown', async () => {
    mockAuth(async () => fixPayload());
    stubClipboard(async () => undefined);
    await mount();
    await settle();

    await act(async () => button('Sao chép gợi ý (Markdown)')!.click());
    await settle();

    const copied = vi.mocked(navigator.clipboard.writeText).mock.calls[0][0];
    expect(copied).toContain('Thiếu import nên build thất bại.');
    expect(copied).toContain('1. Thêm import còn thiếu');
    expect(copied).toContain('```diff');
  });

  describe('checklist proposal', () => {
    const proposal = { workspaceId: 'ws-1', taskId: 'task-1', items: ['Kiểm tra log build', 'Bổ sung unit test'] };

    function routeFixAndProposal(onCreate: (title: string) => Promise<unknown>) {
      return mockAuth(async (path, init) => {
        if (path === '/api/v1/ai/tasks/task-1/checklist') return proposal;
        if (path === '/api/v1/tasks/task-1/checklist-items') {
          return onCreate(JSON.parse(String(init?.body)).title as string);
        }
        return fixPayload();
      });
    }

    it('persists only the checked, edited items and reports the exact count', async () => {
      const onChecklistChanged = vi.fn();
      const created: string[] = [];
      routeFixAndProposal(async (title) => {
        created.push(title);
        return { id: `item-${created.length}` };
      });
      await mount({ onChecklistChanged });
      await settle();

      await act(async () => button('Tạo checklist AI')!.click());
      await settle();

      const boxes = Array.from(container!.querySelectorAll<HTMLInputElement>('input[type="checkbox"]'));
      expect(boxes).toHaveLength(2);
      expect(boxes.every((box) => box.checked)).toBe(true);

      const first = container!.querySelector<HTMLInputElement>('input[aria-label="Nội dung mục 1"]')!;
      await act(async () => setNativeValue(first, 'Mục đã sửa'));
      await act(async () => boxes[1].click());
      await act(async () => button('Xác nhận tạo checklist')!.click());
      await settle();

      expect(created).toEqual(['Mục đã sửa']);
      expect(onChecklistChanged).toHaveBeenCalledTimes(1);
      expect(container!.textContent).toContain('Đã tạo 1 mục');
    });

    it('keeps uncreated items selected and names a 409 CHECKLIST_LIMIT_REACHED failure', async () => {
      const onChecklistChanged = vi.fn();
      let call = 0;
      routeFixAndProposal(async () => {
        call += 1;
        if (call === 1) return { id: 'item-1' };
        throw new ApiError('Đã đạt giới hạn.', 409, { status: 409, code: 'CHECKLIST_LIMIT_REACHED' });
      });
      await mount({ onChecklistChanged });
      await settle();

      await act(async () => button('Tạo checklist AI')!.click());
      await settle();
      await act(async () => button('Xác nhận tạo checklist')!.click());
      await settle();

      expect(container!.textContent).toContain('Đã tạo 1 mục');
      expect(container!.textContent).toContain('Không tạo được 1 mục');
      expect(container!.textContent).toContain('50 mục kiểm tra');
      const remaining = Array.from(container!.querySelectorAll<HTMLInputElement>('input[type="checkbox"]'));
      expect(remaining).toHaveLength(1);
      expect(remaining[0].checked).toBe(true);
      expect(onChecklistChanged).toHaveBeenCalledTimes(1);
    });

    it('disables generation when the card is read-only and maps TASK_ARCHIVED', async () => {
      routeFixAndProposal(async () => ({}));
      await mount({ canEdit: false });
      await settle();

      expect(button('Tạo checklist AI')!.disabled).toBe(true);
    });

    it('maps a 409 TASK_ARCHIVED generate failure to an archived explanation', async () => {
      mockAuth(async (path) => {
        if (path === '/api/v1/ai/tasks/task-1/checklist') {
          throw new ApiError('Công việc đã lưu trữ.', 409, { status: 409, code: 'TASK_ARCHIVED' });
        }
        return fixPayload();
      });
      await mount();
      await settle();

      await act(async () => button('Tạo checklist AI')!.click());
      await settle();

      expect(container!.textContent).toContain('đã lưu trữ');
    });
  });

  describe('what became of an answer', () => {
    const outcomePath = (id: string) => `/api/v1/ai/workspaces/ws-1/answers/${id}/outcome`;
    const items = ['Kiểm tra log build', 'Bổ sung unit test'];

    /** Routes one task and records the reports. */
    function route(options: {
      fix?: Record<string, unknown>;
      answerId?: string;
      report?: () => Promise<unknown>;
      create?: (title: string) => Promise<unknown>;
    } = {}) {
      const reports: { path: string; outcome: string }[] = [];
      const request = mockAuth(async (path, init) => {
        if (path.endsWith('/outcome')) {
          expect(init?.method).toBe('PUT');
          reports.push({ path, outcome: JSON.parse(String(init?.body)).outcome as string });
          return options.report?.();
        }
        if (path.endsWith('/checklist')) {
          return { workspaceId: 'ws-1', taskId: 'task-1', items, ...(options.answerId ? { answerId: options.answerId } : {}) };
        }
        if (path.endsWith('/checklist-items')) {
          return options.create?.(JSON.parse(String(init?.body)).title as string) ?? { id: 'item' };
        }
        return fixPayload(options.fix);
      });
      return { reports, request };
    }

    async function click(label: string) {
      await act(async () => button(label)!.click());
      await settle();
    }

    const pressed = () => Array.from(container!.querySelectorAll('[aria-pressed="true"]'), (item) => item.textContent);

    it('offers no choice without an answerId', async () => {
      const { reports } = route();
      await mount();
      await settle();
      expect(container!.textContent).toContain('Thiếu import');
      expect(container!.querySelector('[data-testid="ai-fix-outcome"]')).toBeNull();

      await click('Tạo checklist AI');
      await click('Xác nhận tạo checklist');
      expect(container!.textContent).toContain('Đã tạo 2 mục');
      expect(reports).toEqual([]);
    });

    it('sends each choice once and keeps it when the task is reopened', async () => {
      const { reports, request } = route({ fix: { answerId: 'a-1' } });
      await mount();
      await settle();
      expect(pressed()).toEqual([]);
      expect(reports).toEqual([]);

      await click('Đã dùng');
      await click('Đã dùng');
      expect(reports).toEqual([{ path: outcomePath('a-1'), outcome: 'ACCEPTED' }]);
      expect(pressed()).toEqual(['Đã dùng']);
      await click('Đã sửa rồi dùng');
      await click('Không đúng');
      expect(reports.map((report) => report.outcome)).toEqual(['ACCEPTED', 'CHANGED', 'REJECTED']);

      await act(async () => root?.render(<div />));
      const calls = request.mock.calls.length;
      await mount();
      await settle();
      expect(pressed()).toEqual(['Không đúng']);
      expect(request.mock.calls).toHaveLength(calls);
    });

    it('keeps the suggestion and offers a retry when a choice cannot be saved', async () => {
      let up = false;
      const { reports } = route({
        fix: { answerId: 'a-1' },
        report: async () => {
          if (!up) throw new ApiError('down', 503, { status: 503, code: 'AI_OUTCOME_UNAVAILABLE' });
        },
      });
      await mount();
      await settle();
      await click('Đã dùng');
      expect(container!.textContent).toContain('Chưa ghi nhận được lựa chọn');
      expect(container!.textContent).toContain('Thiếu import');
      expect(pressed()).toEqual([]);

      up = true;
      await click('Thử lại');
      expect(pressed()).toEqual(['Đã dùng']);
      expect(container!.textContent).not.toContain('Chưa ghi nhận được lựa chọn');
      expect(reports).toHaveLength(2);
    });

    it('offers no retry for an answer that cannot be reported on any more', async () => {
      route({
        fix: { answerId: 'a-1' },
        report: async () => { throw new ApiError('gone', 404, { status: 404, code: 'AI_ANSWER_NOT_FOUND' }); },
      });
      await mount();
      await settle();
      await click('Đã dùng');
      expect(container!.textContent).toContain('Không còn ghi nhận được lựa chọn');
      expect(button('Thử lại')).toBeUndefined();
    });

    it('reports a checklist that was added as proposed', async () => {
      const { reports } = route({ answerId: 'c-1' });
      await mount();
      await settle();
      await click('Tạo checklist AI');
      expect(reports).toEqual([]);
      await click('Xác nhận tạo checklist');
      expect(reports).toEqual([{ path: outcomePath('c-1'), outcome: 'ACCEPTED' }]);
    });

    it('reports an edited checklist and one with an item left out as changed', async () => {
      const { reports } = route({ answerId: 'c-1' });
      await mount();
      await settle();
      await click('Tạo checklist AI');
      await act(async () => setNativeValue(
        container!.querySelector<HTMLInputElement>('input[aria-label="Nội dung mục 1"]')!, 'Mục đã sửa'));
      await click('Xác nhận tạo checklist');

      await click('Tạo checklist AI');
      await act(async () => container!.querySelector<HTMLInputElement>('input[type="checkbox"]')!.click());
      await click('Xác nhận tạo checklist');
      expect(reports.map((report) => report.outcome)).toEqual(['CHANGED', 'CHANGED']);
    });

    it('reports a partly refused checklist as changed until the rest is stored too', async () => {
      let refuse = true;
      const { reports } = route({
        answerId: 'c-1',
        create: async (title) => {
          if (refuse && title === items[1]) throw new ApiError('no', 503, { status: 503, code: 'DATABASE_BUSY' });
          return { id: title };
        },
      });
      await mount();
      await settle();
      await click('Tạo checklist AI');
      await click('Xác nhận tạo checklist');
      expect(reports.map((report) => report.outcome)).toEqual(['CHANGED']);
      refuse = false;
      await click('Xác nhận tạo checklist');
      expect(reports.map((report) => report.outcome)).toEqual(['CHANGED', 'ACCEPTED']);
    });

    it.each([
      { closedDuring: 2, refused: false, outcome: 'ACCEPTED' },
      { closedDuring: 2, refused: true, outcome: 'CHANGED' },
      { closedDuring: 1, refused: false, outcome: 'CHANGED' },
      { closedDuring: 1, refused: true, outcome: null },
    ])('reports what was stored when the panel closes during item $closedDuring (refused: $refused)', async ({ closedDuring, refused, outcome }) => {
      let calls = 0;
      let finish: () => void = () => {};
      const { reports } = route({
        answerId: 'c-1',
        create: () => {
          calls += 1;
          if (calls < closedDuring) return Promise.resolve({ id: 'item' });
          return new Promise((resolve, reject) => {
            finish = () => refused ? reject(new ApiError('no', 503, { status: 503 })) : resolve({ id: 'item' });
          });
        },
      });
      await mount();
      await settle();
      await click('Tạo checklist AI');
      await click('Xác nhận tạo checklist');
      expect(calls).toBe(closedDuring);
      await act(async () => root!.render(null));
      expect(reports).toEqual([]);
      finish();
      await settle();
      expect(reports.map((report) => report.outcome)).toEqual(outcome ? [outcome] : []);
      expect(calls).toBe(closedDuring);
    });

    it('reports nothing when Board stores no item, and hides a failed checklist report', async () => {
      let refuse = true;
      const { reports } = route({
        answerId: 'c-1',
        report: async () => { throw new ApiError('down', 503, { status: 503 }); },
        create: async () => {
          if (refuse) throw new ApiError('no', 503, { status: 503, code: 'DATABASE_BUSY' });
          return { id: 'item' };
        },
      });
      await mount();
      await settle();
      await click('Tạo checklist AI');
      await click('Xác nhận tạo checklist');
      expect(reports).toEqual([]);
      refuse = false;
      await click('Xác nhận tạo checklist');
      expect(reports).toHaveLength(1);
      expect(container!.textContent).toContain('Đã tạo 2 mục');
      expect(container!.querySelector('[role="alert"]')).toBeNull();
    });
  });

  it('aborts the in-flight request when the section unmounts', async () => {
    const consoleError = vi.spyOn(console, 'error');
    let seenSignal: AbortSignal | undefined;
    mockAuth(async (_path, init) => {
      seenSignal = init?.signal ?? undefined;
      return new Promise((_resolve, reject) => {
        init?.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')), { once: true });
      });
    });
    await mount();
    expect(seenSignal?.aborted).toBe(false);

    await act(async () => root?.render(null));
    expect(seenSignal?.aborted).toBe(true);
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('resets every state when the task changes', async () => {
    const paths: string[] = [];
    let pending: Promise<unknown> | null = null;
    mockAuth(async (path) => {
      paths.push(path);
      if (paths.length === 1) return fixPayload();
      pending = new Promise(() => undefined);
      return pending;
    });
    await mount();
    await settle();
    expect(container!.querySelector('ol')?.textContent).toContain('Thêm import còn thiếu');

    await act(async () => root?.render(
      <TaskAiFixSection workspaceId="ws-1" taskId="task-2" canEdit failedCi={failedRun} onChecklistChanged={vi.fn()} />,
    ));
    // The previous task's remediation is gone before the new one resolves.
    expect(container!.textContent).toContain('Đang phân tích lỗi CI');
    await settle();

    expect(paths).toEqual([
      '/api/v1/ai/tasks/task-1/suggested-fix',
      '/api/v1/ai/tasks/task-2/suggested-fix',
    ]);
  });

  it('does not ask for a fix while Git/CI is loading or when there is no failed run', async () => {
    const request = mockAuth(async () => fixPayload());
    await mount({ failedCi: { status: 'loading' } });
    await settle();
    expect(request).not.toHaveBeenCalled();

    await mount({ failedCi: { status: 'ready', runKey: null } });
    await settle();
    expect(request).not.toHaveBeenCalled();
    expect(container!.textContent).toContain('Chưa có lỗi CI nào được liên kết');
    expect(container!.querySelector<HTMLButtonElement>('button[aria-label="Tải lại gợi ý sửa lỗi"]')?.disabled).toBe(true);
  });

  it('leaves the request to the user when Git/CI data cannot be loaded', async () => {
    const request = mockAuth(async () => fixPayload());
    await mount({ failedCi: { status: 'unavailable' } });
    await settle();
    expect(request).not.toHaveBeenCalled();

    await act(async () => button('Lấy gợi ý sửa lỗi')!.click());
    await settle();
    expect(request).toHaveBeenCalledTimes(1);
    expect(container!.querySelector('ol')?.textContent).toContain('Thêm import còn thiếu');
  });

  it('reuses a successful fix when the task is reopened, until a different run fails', async () => {
    const request = mockAuth(async () => fixPayload());
    await mount();
    await settle();
    await act(async () => root?.unmount());
    root = createRoot(container!);

    await mount();
    await settle();
    expect(request).toHaveBeenCalledTimes(1);
    expect(container!.querySelector('ol')?.textContent).toContain('Thêm import còn thiếu');

    await mount({ failedCi: { status: 'ready', runKey: 'repo-1:988:1' } });
    await settle();
    expect(request).toHaveBeenCalledTimes(2);
  });
});
