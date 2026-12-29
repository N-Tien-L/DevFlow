// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ColumnResponse, WorkspaceMember } from '../../types/board';
import { BulkActionToolbar } from './BulkActionToolbar';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function setSelectValue(select: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')?.set?.call(select, value);
  select.dispatchEvent(new Event('change', { bubbles: true }));
}

describe('BulkActionToolbar', () => {
  let container: HTMLDivElement | null = null;
  let root: Root | null = null;

  const col1: ColumnResponse = {
    id: 'col-1',
    boardId: 'b-1',
    name: 'To Do',
    position: 0,
    statusCategory: 'TODO',
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
  };
  const col2: ColumnResponse = {
    id: 'col-2',
    boardId: 'b-1',
    name: 'Done',
    position: 1,
    statusCategory: 'DONE',
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
  };
  const member1: WorkspaceMember = { userId: 'u-1', fullName: 'Xuân Lê', avatarUrl: null };
  const member2: WorkspaceMember = { userId: 'u-2', fullName: 'Tiến Lâm', avatarUrl: null };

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

  const onExecute = vi.fn();
  const q = <T extends Element = HTMLButtonElement>(selector: string) => container!.querySelector<T>(selector)!;
  const choose = (selector: string, value: string) => act(() => setSelectValue(q<HTMLSelectElement>(selector), value));

  function renderWith(columns: ColumnResponse[], members: WorkspaceMember[], selectedKeys = ['T-001', 'T-002']) {
    act(() => root?.render(
      <StrictMode>
        <BulkActionToolbar
          selectedCount={selectedKeys.length} selectedKeys={selectedKeys} columns={columns} members={members}
          busy={false} disabled={false} feedback={null} onExecute={onExecute}
        />
      </StrictMode>,
    ));
  }

  beforeEach(() => onExecute.mockReset());

  it('blocks Move and Assign when the chosen column or member is removed remotely, and keeps unassigning possible', () => {
    renderWith([col1, col2], [member1, member2]);
    const preview = () => q('[data-testid="bulk-preview"]');

    choose('#bulk-action', 'MOVE');
    expect(preview().disabled).toBe(true);
    choose('#bulk-move-column', 'col-2');
    expect(preview().disabled).toBe(false);
    renderWith([col1], [member1, member2]);
    expect(q<HTMLSelectElement>('#bulk-move-column').value).toBe('');
    expect(preview().disabled).toBe(true);

    choose('#bulk-action', 'ASSIGN');
    choose('#bulk-assign-member', 'u-2');
    expect(preview().disabled).toBe(false);
    renderWith([col1], [member1]);
    expect(q<HTMLSelectElement>('#bulk-assign-member').value).toBe('');
    expect(preview().disabled).toBe(true);

    // Taking the people off stays possible with any member list and sends assigneeId: null.
    choose('#bulk-assign-member', 'unassigned');
    act(() => preview().click());
    act(() => q('[data-testid="bulk-assign-apply"]').click());
    expect(onExecute).toHaveBeenCalledWith({ action: 'ASSIGN', assigneeId: null, assigneeIds: [] });
  });

  it('names the tasks and the target before anything changes, and changes nothing on cancel', () => {
    renderWith([col1, col2], [member1]);
    choose('#bulk-action', 'MOVE');
    choose('#bulk-move-column', 'col-2');
    act(() => q('[data-testid="bulk-preview"]').click());
    const dialog = q('dialog');
    expect(dialog.textContent).toContain('Done');
    expect(Array.from(dialog.querySelectorAll('li')).map((item) => item.textContent)).toEqual(['T-001', 'T-002']);
    expect(document.activeElement?.textContent).toBe('Hủy');
    act(() => (document.activeElement as HTMLButtonElement).click());
    expect(container?.querySelector('dialog')).toBeNull();
    expect(onExecute).not.toHaveBeenCalled();

    // The column disappears while the preview is open
    act(() => q('[data-testid="bulk-preview"]').click());
    renderWith([col1], [member1]);
    expect(q('[data-testid="bulk-move-apply"]').disabled).toBe(true);
  });

  it('asks for a new preview after the previewed tasks are gone', () => {
    renderWith([col1, col2], [member1], ['T-001']);
    act(() => q('[data-testid="bulk-preview"]').click());
    expect(container?.querySelector('dialog')).not.toBeNull();
    renderWith([col1, col2], [member1], []);
    renderWith([col1, col2], [member1], ['T-002']);
    expect(container?.querySelector('dialog')).toBeNull();
  });
});
