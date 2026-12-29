// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it } from 'vitest';
import type { WorkspaceSummary } from '../../types/board';
import { AccountMenu } from './AccountMenu';
import { workspacePagesInSidebar } from './SidebarLinks';

const container = document.createElement('div');
document.body.appendChild(container);
let root = createRoot(container);
afterEach(() => { act(() => root.unmount()); root = createRoot(container); });

const workspace: WorkspaceSummary = { id: 'ws-1', name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' };
const repeated = (sidebarPages?: string[]) => {
  act(() => root.render(<MemoryRouter><AccountMenu user={null} workspaceId="ws-1" activeWorkspace={workspace} sidebarPages={sidebarPages} onSignOut={() => undefined} /></MemoryRouter>));
  act(() => container.querySelector('button')!.click());
  return Array.from(container.querySelectorAll('[role="menu"] a.lg\\:hidden')).map((link) => link.getAttribute('href')?.split('/').at(-1));
};

it('hides beside the sidebar only what the sidebar lists', () => {
  // On an open board the sidebar has the settings alone, so the other pages must stay in the menu.
  expect(repeated(workspacePagesInSidebar('board-1', 'ws-1', true))).toEqual(['settings']);
});

it('hides nothing where the sidebar knows no workspace', () => {
  expect(repeated(workspacePagesInSidebar(undefined, null, true))).toEqual([]);
});

it('skips hidden entries with the arrow keys', () => {
  repeated();
  const items = Array.from(container.querySelectorAll<HTMLElement>('[role="menuitem"]'));
  items[1].style.display = 'none';
  expect(document.activeElement).toBe(items[0]);
  act(() => { items[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true })); });
  expect(document.activeElement).toBe(items[2]);
});
