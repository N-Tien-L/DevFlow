// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import type { TaskGitCiRunItem } from '../../types/gitci';
import { CiFailureClustersPanel } from './CiFailureClustersPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS = '11111111-1111-4111-8111-111111111111';
const REPO = '33333333-3333-4333-8333-333333333333';
const run: TaskGitCiRunItem = {
  status: 'FAILED', providerConclusion: 'failure', runId: '883', runAttempt: 1, commitSha: 'a'.repeat(40), repositoryId: REPO,
  repositoryName: 'devflow/web', failureId: '55555555-5555-4555-8555-555555555555', url: null, startedAt: null, finishedAt: null,
};

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  const request = vi.fn(async () => ({
    items: [{
      clusterId: '66666666-6666-4666-8666-666666666666', label: 'TypeError', count: 2, latestAt: '2026-12-14T10:11:12Z',
      method: 'STACK_HASH', similarity: null, attempts: [],
    }],
    hasNext: false,
  }));
  vi.spyOn(authModule, 'useAuth').mockReturnValue({ request } as unknown as ReturnType<typeof authModule.useAuth>);
});

afterEach(async () => {
  await act(async () => root.unmount());
  container.remove();
  vi.restoreAllMocks();
});

const render = (props: { runsTitle?: string; embedded?: boolean }) => act(async () => root.render(
  <CiFailureClustersPanel id="panel" workspaceId={WS} repositoryId={REPO} repositoryName="devflow/web" runs={[run]} {...props} />,
));
const headings = () => Array.from(container.querySelectorAll('h3,h4,h5')).map((heading) => `${heading.tagName} ${heading.textContent}`);

describe('CiFailureClustersPanel', () => {
  it('keeps its frame, title and order by default', async () => {
    await render({});
    expect(headings()).toEqual(['H4 Nhóm lỗi CI · devflow/web', 'H5 Lỗi CI liên kết với công việc', 'H5 TypeError']);
    expect(container.querySelector('section')?.className).toContain('border');
    expect(container.textContent).toContain('Tải lại nhóm lỗi');
  });

  it('drops the frame and title inside a card and puts the failed runs last under their own heading', async () => {
    await render({ embedded: true, runsTitle: 'Lần chạy lỗi' });
    expect(headings()).toEqual(['H3 TypeError', 'H3 Lần chạy lỗi']);
    expect(container.textContent).not.toContain('Tải lại nhóm lỗi');
    expect(container.querySelector('section')?.className).not.toContain('border');
    expect(container.querySelector('section')?.getAttribute('aria-label')).toBe('Nhóm lỗi CI của devflow/web');
  });
});
