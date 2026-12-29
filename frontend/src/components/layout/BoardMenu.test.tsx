// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { I18nProvider } from '../../i18n/I18nProvider';
import type { BoardSummary } from '../../types/board';
import { BoardMenu } from './BoardMenu';
import type { PageAccount } from './shellSlots';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let root: Root;
let host: HTMLDivElement;
beforeEach(() => {
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

const board = (n: number) => ({ id: `b-${n}`, workspaceId: 'w-1', name: `Board ${n}`, archived: false }) as BoardSummary;

it('offers further boards when the first page arrives while the menu is open', async () => {
  vi.spyOn(authModule, 'useAuth').mockReturnValue({ request: vi.fn() } as unknown as ReturnType<typeof authModule.useAuth>);
  const page: PageAccount = { workspaceId: 'w-1', activeWorkspace: null, workspaces: [], boards: [], boardPages: 1, boardId: 'b-3', currentBoard: board(3) };
  const render = (next: PageAccount) => act(async () => root.render(
    <I18nProvider initialLocale="en"><MemoryRouter><BoardMenu page={next} /></MemoryRouter></I18nProvider>,
  ));
  await render(page);
  await act(async () => host.querySelector<HTMLButtonElement>('[data-testid="board-menu"]')!.click());
  expect(host.querySelectorAll('a')).toHaveLength(1);
  expect(host.textContent).not.toContain('Load more boards');
  await render({ ...page, boards: [board(1), board(2)], boardPages: 2 });
  expect(host.querySelectorAll('a')).toHaveLength(3);
  expect(host.textContent).toContain('Load more boards');
});
