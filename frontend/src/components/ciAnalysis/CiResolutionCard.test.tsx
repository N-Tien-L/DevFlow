// @vitest-environment jsdom
import { act, StrictMode, type ReactElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError } from '../../types/board';
import type { FailedCiState } from '../board/TaskGitActivitySection';
import { CiResolutionCard } from './CiResolutionCard';
import { CiWaitingResolutionsCard } from './CiWaitingResolutionsCard';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const id = (n: number) => `${String(n).padStart(8, '0')}-0000-4000-8000-000000000000`;
const [WS, TASK, FAILURE, OTHER, ME, LAN, GONE, OTHER_TASK, BOARD] = [1, 2, 3, 4, 5, 6, 7, 8, 9].map(id);
const BASE = `/api/v1/gitci/workspaces/${WS}`;
const OWN = `${BASE}/failures/${FAILURE}/resolution`;
const TEXT = 'Set Java 21 in the workflow.';

const entry = (over: Record<string, unknown> = {}, source: Record<string, unknown> = {}) => ({
  failureId: FAILURE, summary: TEXT, status: 'PENDING', version: 0, confirmedBy: ME, confirmedAt: '2026-12-27T08:00:00.123456Z',
  approvedBy: null, approvedAt: null, ...over,
  source: {
    repositoryName: 'org/api', runId: '5001', runAttempt: 1, commitSha: 'a1b2c3d'.padEnd(40, '0'),
    url: 'https://github.com/org/api/actions/runs/5001/attempts/1', occurredAt: '2026-12-26T08:00:00Z', taskId: null, ...source,
  },
});
const approved = (over: Record<string, unknown> = {}, source: Record<string, unknown> = {}) => entry(
  { failureId: OTHER, status: 'APPROVED', version: 1, confirmedBy: LAN, approvedBy: ME, approvedAt: '2026-12-28T08:00:00Z', ...over }, source);
const answer = (over: Record<string, unknown> = {}) => ({ enabled: true, grouped: true, canApprove: false, own: null, similar: [], ...over });
const problem = (status: number, code?: string, retryAfterSeconds?: number) => new ApiError('x', status, { status, code, retryAfterSeconds } as never);

let container: HTMLDivElement;
let root: Root;
let calls: { method: string; path: string; body: unknown }[];
let respond: (method: string, path: string, body: unknown) => unknown;
let location: string;

const failed = (failureId: string | null): FailedCiState => ({ status: 'ready', runKey: 'r', failureId });
const text = () => container.textContent ?? '';
const button = (label: string) => Array.from(container.querySelectorAll('button')).find((item) => item.textContent === label) as HTMLButtonElement;
const field = () => container.querySelector('textarea') as HTMLTextAreaElement;
const sent = (method: string) => calls.filter((call) => call.method === method);
const settle = () => act(async () => { for (let i = 0; i < 12; i += 1) await Promise.resolve(); });
const click = async (label: string) => { act(() => button(label).click()); await settle(); };
const type = (value: string) => act(() => {
  Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set?.call(field(), value);
  field().dispatchEvent(new Event('input', { bubbles: true }));
});

function Location() {
  const current = useLocation();
  location = current.pathname + current.search;
  return null;
}
async function mount(element: ReactElement) {
  act(() => root.render(<MemoryRouter><Location /><Routes><Route path="*" element={element} /></Routes></MemoryRouter>));
  await settle();
}
const card = (over: { canEdit?: boolean; failedCi?: FailedCiState } = {}) => (
  <CiResolutionCard workspaceId={WS} taskId={TASK} canEdit={over.canEdit ?? true} failedCi={over.failedCi ?? failed(FAILURE)} />
);
/** Answers the read with this, and members with An (the user) and Lan. */
const serve = (read: () => unknown, write: typeof respond = () => undefined) => {
  respond = (method, path, body) => {
    if (path.includes('/members?')) return { items: [{ userId: LAN, fullName: 'Lan', avatarUrl: null }], page: 0, size: 20, totalElements: 1, totalPages: 1 };
    if (method === 'GET' && path === OWN) return read();
    return write(method, path, body);
  };
};

beforeEach(() => {
  calls = [];
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  const request = vi.fn(async (path: string, init?: RequestInit) => {
    const call = { method: init?.method ?? 'GET', path, body: init?.body ? JSON.parse(String(init.body)) as unknown : undefined };
    calls.push(call);
    const result = respond(call.method, path, call.body);
    if (result instanceof Error) throw result;
    return result;
  });
  const auth = { user: { id: ME, email: 'a@example.org', fullName: 'An', avatarUrl: null }, ready: true, sessionGeneration: 1, request };
  vi.spyOn(authModule, 'useAuth').mockReturnValue(auth as unknown as ReturnType<typeof authModule.useAuth>);
});
afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.restoreAllMocks();
});

describe('CiResolutionCard', () => {
  it.each([
    ['the flag is off', () => ({ enabled: false, grouped: false, canApprove: false, own: null, similar: [] })],
    ['only the flag is answered', () => ({ enabled: false })],
    ['the server does not know the endpoint', () => problem(404, 'ROUTE_NOT_FOUND')],
  ])('shows nothing when %s', async (_, read) => {
    serve(read);
    await mount(card());
    expect(sent('GET')).toHaveLength(1);
    expect(container.innerHTML).toBe('');
  });

  it('asks nothing without a failure that the server names', async () => {
    serve(() => answer());
    await mount(card({ failedCi: failed(null) }));
    await mount(card({ failedCi: { status: 'loading' } }));
    await mount(card({ failedCi: { status: 'unavailable' } }));
    expect(calls).toHaveLength(0);
    expect(container.innerHTML).toBe('');
  });

  it('shows nothing while the first read runs', async () => {
    serve(() => new Promise(() => {}));
    await mount(card());
    expect(container.innerHTML).toBe('');
  });

  it('says why no text can be saved for a failure without a group, and looks again', async () => {
    let grouped = false;
    serve(() => answer({ grouped }));
    await mount(card());
    expect(text()).toContain('chưa thuộc nhóm lỗi nào');
    expect(field()).toBeNull();
    grouped = true;
    await click('Kiểm tra lại');
    expect(field()).not.toBeNull();
  });

  it('shows an approved text with its people and source, and opens the task on its own board', async () => {
    serve(() => answer({ similar: [approved({}, { taskId: OTHER_TASK })] }), (_method, path) => (path.endsWith(OTHER_TASK) ? { id: OTHER_TASK, boardId: BOARD } : undefined));
    await mount(card());
    expect(text()).toContain(TEXT);
    expect(text()).toContain('Một người đã xác nhận: Lan · 27 thg 12, 2026');
    expect(text()).toContain('Duyệt: An · 28 thg 12, 2026');
    expect(text()).toContain('org/api · Run #5001 (lần 1) · a1b2c3d');
    expect(container.querySelector('a')?.href).toBe('https://github.com/org/api/actions/runs/5001/attempts/1');
    expect(text()).toContain('nguyên nhân có thể khác');
    expect(button('Thu hồi')).toBeUndefined();
    await click('Xem công việc');
    expect(location).toBe(`/boards/${BOARD}?task=${OTHER_TASK}`);
  });

  it('names a deleted account and one that left as a former member, and does not guess when the list fails', async () => {
    serve(() => answer({ similar: [approved({ confirmedBy: null, approvedBy: GONE })] }));
    await mount(card());
    expect(text()).toContain('xác nhận: thành viên cũ');
    expect(text()).toContain('Duyệt: thành viên cũ');
    act(() => root.render(null));
    const known = respond;
    respond = (method, path, body) => (path.includes('/members?') ? problem(503) : known(method, path, body));
    await mount(card());
    expect(text()).toContain('xác nhận: thành viên cũ');
    expect(text()).toContain('Duyệt: một thành viên');
  });

  it('says when one person confirmed and approved, but not for two deleted accounts', async () => {
    serve(() => answer({ similar: [approved({ confirmedBy: ME })] }));
    await mount(card());
    expect(text()).toContain('cùng một người');
    act(() => root.render(null));
    serve(() => answer({ similar: [approved({ confirmedBy: null, approvedBy: null })] }));
    await mount(card());
    expect(text()).not.toContain('cùng một người');
  });

  it('shows markup and links in a text as characters', async () => {
    const summary = '<img src=x onerror=alert(1)> [x](https://evil.test) https://evil.test';
    serve(() => answer({ similar: [approved({ summary }, { url: 'https://evil.test/a' })] }));
    await mount(card());
    expect(text()).toContain(summary);
    expect(container.querySelector('img, a')).toBeNull();
  });

  it('saves a first text without a version and shows it as waiting', async () => {
    serve(() => answer(), (_method, _path, body) => entry({ summary: (body as { summary: string }).summary }));
    await mount(card());
    type('too short');
    expect(button('Lưu cách sửa').disabled).toBe(true);
    type('x'.repeat(1001));
    expect(button('Lưu cách sửa').disabled).toBe(true);
    type(`  ${TEXT}  `);
    await click('Lưu cách sửa');
    expect(sent('PUT')).toEqual([{ method: 'PUT', path: OWN, body: { summary: TEXT } }]);
    expect(text()).toContain('Chờ duyệt');
    expect(document.activeElement?.textContent).toBe('Đã lưu. Cách sửa đang chờ duyệt.');
    expect(field()).toBeNull();
    expect(button('Sửa')).toBeDefined();
    expect(button('Xoá')).toBeDefined();
    expect(button('Duyệt')).toBeUndefined();
  });

  it('shows the stored text and says that a secret was replaced', async () => {
    serve(() => answer(), () => entry({ summary: 'Use token=[REDACTED] instead.' }));
    await mount(card());
    type('Use token=not-a-real-one instead.');
    await click('Lưu cách sửa');
    expect(text()).toContain('token=[REDACTED]');
    expect(text()).toContain('đã được thay thế');
    expect(text()).not.toContain('not-a-real-one');
  });

  it('corrects a waiting text with its version', async () => {
    serve(() => answer({ own: entry({ version: 4 }) }), () => entry({ summary: 'A better description.', version: 5 }));
    await mount(card());
    await click('Sửa');
    expect(field().value).toBe(TEXT);
    type('A better description.');
    await click('Lưu cách sửa');
    expect(sent('PUT')[0].body).toEqual({ summary: 'A better description.', version: 4 });
    expect(text()).toContain('A better description.');
  });

  it('moves the focus into the field on editing and back to the button on cancelling', async () => {
    serve(() => answer({ own: entry() }));
    await mount(card());
    const frame = () => act(() => new Promise<void>((resolve) => { requestAnimationFrame(() => resolve()); }));
    act(() => button('Sửa').focus());
    await click('Sửa');
    await frame();
    expect(document.activeElement).toBe(field());
    act(() => button('Hủy').focus());
    await click('Hủy');
    await frame();
    expect(document.activeElement).toBe(button('Sửa'));
  });

  it('reports a text as changed only while it differs from the stored one', async () => {
    const onDirtyChange = vi.fn();
    serve(() => answer({ own: entry() }), (_method, _path, body) => entry({ ...(body as object), version: 1 }));
    await mount(<CiResolutionCard workspaceId={WS} taskId={TASK} canEdit failedCi={failed(FAILURE)} onDirtyChange={onDirtyChange} />);
    await click('Sửa');
    expect(onDirtyChange).not.toHaveBeenCalled();
    type(`${TEXT} And the cache.`);
    expect(onDirtyChange.mock.calls).toEqual([[true]]);
    await click('Lưu cách sửa');
    expect(onDirtyChange.mock.calls).toEqual([[true], [false]]);
  });

  it('keeps the written text on a conflict and saves it against the version read then', async () => {
    let own = entry({ version: 1 });
    serve(() => answer({ canApprove: true, own }), (_method, _path, body) => (
      (body as { version: number }).version === 2 ? entry({ summary: 'My own words here.', version: 3 }) : problem(409, 'CI_RESOLUTION_CHANGED')));
    await mount(card());
    await click('Sửa');
    type('My own words here.');
    own = entry({ version: 2, summary: 'Written by Lan.', confirmedBy: LAN });
    await click('Lưu cách sửa');
    expect(text()).toContain('Có người vừa thay đổi');
    expect(text()).toContain('Written by Lan.');
    expect(field().value).toBe('My own words here.');
    await click('Lưu cách sửa');
    expect(sent('PUT').map((call) => (call.body as { version: number }).version)).toEqual([1, 2]);
    expect(field()).toBeNull();
  });

  it('keeps the written text readable when another one was approved meanwhile', async () => {
    let own: unknown = null;
    serve(() => answer({ own }), () => problem(409, 'CI_RESOLUTION_APPROVED'));
    await mount(card());
    type('My own words here.');
    own = approved({ failureId: FAILURE });
    await click('Lưu cách sửa');
    expect(field().readOnly).toBe(true);
    expect(field().value).toBe('My own words here.');
    expect(button('Lưu cách sửa')).toBeUndefined();
    await click('Bỏ nội dung này');
    expect(field()).toBeNull();
  });

  it('keeps the written text when GitCI does not answer, and when there were too many writes', async () => {
    let reason = problem(503, 'SERVICE_UNAVAILABLE');
    serve(() => answer(), () => reason);
    await mount(card());
    type(TEXT);
    await click('Lưu cách sửa');
    expect(text()).toContain('Không lưu được thay đổi');
    expect(field().value).toBe(TEXT);
    reason = problem(429, 'RATE_LIMIT_EXCEEDED', 42);
    await click('Lưu cách sửa');
    expect(text()).toContain('42 giây');
    expect(field().value).toBe(TEXT);
  });

  it('shows a failed read with a retry', async () => {
    let up = false;
    serve(() => (up ? answer({ own: entry() }) : problem(503, 'SERVICE_UNAVAILABLE')));
    await mount(card());
    expect(text()).toContain('Không tải được cách sửa đã lưu.');
    expect(field()).toBeNull();
    up = true;
    await click('Thử lại');
    expect(text()).toContain(TEXT);
    expect(text()).not.toContain('Không tải được');
  });

  it('does not show an answer that breaks the contract', async () => {
    serve(() => answer({ similar: [approved({ status: 'PENDING' })] }));
    await mount(card());
    expect(text()).not.toContain(TEXT);
    expect(text()).toContain('Không tải được cách sửa đã lưu.');
  });

  it('offers a member nothing on the text of somebody else', async () => {
    serve(() => answer({ own: entry({ confirmedBy: LAN }) }));
    await mount(card());
    expect(text()).toContain(TEXT);
    expect(container.querySelectorAll('button, textarea')).toHaveLength(0);
  });

  it('approves the version that was read', async () => {
    serve(() => answer({ canApprove: true, own: entry({ version: 2, confirmedBy: LAN }) }), () => approved({ failureId: FAILURE, version: 3 }));
    await mount(card());
    await click('Duyệt');
    expect(sent('POST')).toEqual([{ method: 'POST', path: `${OWN}/approval`, body: { version: 2 } }]);
    expect(text()).toContain('Đã duyệt');
    expect(button('Sửa')).toBeUndefined();
    expect(button('Thu hồi')).toBeDefined();
  });

  it('asks once more before it withdraws, and reads the group again', async () => {
    let similar = [approved({ version: 7 })];
    serve(() => answer({ canApprove: true, similar }), () => { similar = []; return undefined; });
    await mount(card());
    await click('Thu hồi');
    expect(sent('DELETE')).toHaveLength(0);
    expect(document.activeElement?.textContent).toBe('Giữ lại');
    await click('Thu hồi');
    expect(sent('DELETE')[0].path).toBe(`${BASE}/failures/${OTHER}/resolution?version=7`);
    expect(text()).not.toContain(TEXT);
    expect(calls.filter((call) => call.method === 'GET' && call.path === OWN)).toHaveLength(2);
  });

  it('lets an author delete a waiting text and write a new one', async () => {
    serve(() => answer({ own: entry({ version: 3 }) }));
    await mount(card());
    await click('Xoá');
    await click('Xoá');
    expect(sent('DELETE')[0].path).toBe(`${OWN}?version=3`);
    expect(field().value).toBe('');
  });

  it('shows the texts of an archived card without any change', async () => {
    serve(() => answer({ canApprove: true, own: entry(), similar: [approved()] }));
    await mount(card({ canEdit: false }));
    expect(container.querySelectorAll('article')).toHaveLength(2);
    expect(container.querySelectorAll('button, textarea')).toHaveLength(0);
  });

  it('keeps an unsaved text when a newer run fails, and goes on to that run afterwards', async () => {
    serve(() => answer(), (method, path) => (method === 'GET' && path.includes(OTHER) ? answer({ grouped: false }) : entry()));
    await mount(card());
    type(TEXT);
    await mount(card({ failedCi: failed(OTHER) }));
    expect(field().value).toBe(TEXT);
    await click('Lưu cách sửa');
    expect(sent('PUT')[0].path).toBe(OWN);
    await settle();
    expect(calls.at(-1)?.path).toContain(OTHER);
  });

  it('sends one write for a double click, also in strict mode', async () => {
    serve(() => answer(), () => entry());
    await mount(<StrictMode>{card()}</StrictMode>);
    type(TEXT);
    act(() => { button('Lưu cách sửa').click(); button('Lưu cách sửa').click(); });
    await settle();
    expect(sent('PUT')).toHaveLength(1);
    expect(text()).toContain('Chờ duyệt');
  });
});

describe('CiWaitingResolutionsCard', () => {
  const LIST = `${BASE}/failure-resolutions`;
  const list = (read: () => unknown, write: typeof respond = () => undefined) => serve(() => undefined, (method, path, body) => (
    path === LIST ? read() : write(method, path, body)));
  const waiting = (readOnly = false) => <CiWaitingResolutionsCard workspaceId={WS} readOnly={readOnly} />;

  it.each([
    ['the flag is off', () => ({ enabled: false, items: [], hasMore: false })],
    ['nothing waits', () => ({ enabled: true, items: [], hasMore: false })],
    ['the server does not know the list', () => problem(404, 'ROUTE_NOT_FOUND')],
    ['the role has ended', () => problem(403, 'WORKSPACE_ADMIN_REQUIRED')],
  ])('shows nothing when %s', async (_, read) => {
    list(read);
    await mount(waiting());
    expect(container.innerHTML).toBe('');
  });

  it('approves one text, withdraws the other and says when none is left', async () => {
    list(() => ({ enabled: true, hasMore: true, items: [entry({ summary: 'First text.', version: 2 }), entry({ failureId: OTHER, summary: 'Second text.' })] }),
      () => approved({ failureId: FAILURE }));
    await mount(waiting());
    expect(Array.from(container.querySelectorAll('article p[dir]')).map((item) => item.textContent)).toEqual(['First text.', 'Second text.']);
    expect(text()).toContain('org/api · Run #5001');
    expect(text()).toContain('Chỉ hiện 2 cách sửa cũ nhất');
    await click('Duyệt');
    expect(sent('POST')[0]).toEqual({ method: 'POST', path: `${OWN}/approval`, body: { version: 2 } });
    expect(text()).not.toContain('First text.');
    await click('Xoá');
    await click('Xoá');
    expect(sent('DELETE')[0].path).toBe(`${BASE}/failures/${OTHER}/resolution?version=0`);
    expect(text()).toContain('Đã bỏ cách sửa.');
  });

  it('reads again when a text changed after it was read', async () => {
    let version = 0;
    list(() => ({ enabled: true, hasMore: false, items: [entry({ version, summary: `Text ${version}` })] }), () => problem(409, 'CI_RESOLUTION_CHANGED'));
    await mount(waiting());
    version = 1;
    await click('Duyệt');
    expect(text()).toContain('Text 1');
    expect(text()).toContain('Có người vừa thay đổi');
  });

  it('drops a text that was withdrawn before the approval', async () => {
    let gone = false;
    list(() => ({ enabled: true, hasMore: false, items: gone ? [] : [entry()] }), () => problem(404, 'CI_FAILURE_NOT_FOUND'));
    await mount(waiting());
    gone = true;
    await click('Duyệt');
    expect(text()).toContain('Không còn tìm thấy lỗi hoặc cách sửa này.');
    expect(text()).not.toContain(TEXT);
  });

  it('offers a retry after an error and no change on an archived board', async () => {
    let up = false;
    list(() => (up ? { enabled: true, hasMore: false, items: [entry()] } : problem(503)));
    await mount(waiting(true));
    up = true;
    await click('Thử lại');
    expect(text()).toContain(TEXT);
    expect(container.querySelectorAll('button')).toHaveLength(0);
  });
});
