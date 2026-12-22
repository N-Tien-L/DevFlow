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

  it('disables Move/Assign when selected column or member is removed remotely and keeps unassigned working', () => {
    const onExecute = vi.fn();

    const renderWith = (columns: ColumnResponse[], members: WorkspaceMember[]) => {
      act(() => {
        root?.render(
          <StrictMode>
            <BulkActionToolbar
              selectedCount={2}
              columns={columns}
              members={members}
              busy={false}
              disabled={false}
              feedback={null}
              onExecute={onExecute}
              onClearSelection={vi.fn()}
            />
          </StrictMode>,
        );
      });
    };

    renderWith([col1, col2], [member1, member2]);

    const colSelect = container?.querySelector('#bulk-move-column') as HTMLSelectElement;
    const moveBtn = container?.querySelector('[data-testid="bulk-move-apply"]') as HTMLButtonElement;
    const memberSelect = container?.querySelector('#bulk-assign-member') as HTMLSelectElement;
    const assignBtn = container?.querySelector('[data-testid="bulk-assign-apply"]') as HTMLButtonElement;

    act(() => {
      setSelectValue(colSelect, 'col-2');
      setSelectValue(memberSelect, 'u-2');
    });
    expect(moveBtn.disabled).toBe(false);
    expect(assignBtn.disabled).toBe(false);

    // Column col-2 deleted and member u-2 removed -> effective targets clear and buttons disable.
    renderWith([col1], [member1]);
    expect(colSelect.value).toBe('');
    expect(moveBtn.disabled).toBe(true);
    expect(memberSelect.value).toBe('');
    expect(assignBtn.disabled).toBe(true);

    // Selecting 'unassigned' remains valid even if member roster changes and sends assigneeId: null.
    act(() => setSelectValue(memberSelect, 'unassigned'));
    expect(assignBtn.disabled).toBe(false);
    act(() => assignBtn.click());
    expect(onExecute).toHaveBeenCalledWith({ action: 'ASSIGN', assigneeId: null, assigneeIds: [] });
  });
});
