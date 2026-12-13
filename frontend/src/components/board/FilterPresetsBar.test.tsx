// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { EMPTY_BOARD_FILTERS } from '../../board/boardFilters';
import { ApiError, type BoardFilterPreset } from '../../types/board';
import { FilterPresetsBar } from './FilterPresetsBar';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function setInputValue(input: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
  input.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('FilterPresetsBar', () => {
  let container: HTMLDivElement | null = null;
  let root: Root | null = null;

  const boardPreset: BoardFilterPreset = {
    id: 'p-board',
    boardId: 'b-1',
    ownerUserId: 'admin-1',
    scope: 'BOARD',
    name: 'Sprint Triage',
    criteria: {
      text: null,
      assigneeId: null,
      priority: 'HIGH',
      labelIds: [],
      due: 'THIS_WEEK',
      issueType: null,
      blockedOnly: null,
    },
    createdAt: '2026-12-13T00:00:00Z',
    updatedAt: '2026-12-13T00:00:00Z',
  };

  const userPreset: BoardFilterPreset = {
    id: 'p-user',
    boardId: 'b-1',
    ownerUserId: 'member-1',
    scope: 'USER',
    name: 'My Bugs',
    criteria: {
      text: 'auth',
      assigneeId: 'member-1',
      priority: 'URGENT',
      labelIds: [],
      due: null,
      issueType: 'BUG',
      blockedOnly: true,
    },
    createdAt: '2026-12-13T00:00:00Z',
    updatedAt: '2026-12-13T00:00:00Z',
  };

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

  it('restricts BOARD preset creation and deletion for regular members while allowing own USER presets', async () => {
    const onApply = vi.fn();
    const onSave = vi.fn().mockResolvedValue(undefined);
    const onDelete = vi.fn().mockResolvedValue(undefined);

    act(() => {
      root?.render(
        <StrictMode>
          <FilterPresetsBar
            presets={[boardPreset, userPreset]}
            loading={false}
            loadError={null}
            currentFilters={{ ...EMPTY_BOARD_FILTERS, priority: 'URGENT' }}
            currentUserId="member-1"
            canManageBoardPresets={false}
            disabled={false}
            validLabelIds={new Set()}
            onApplyPreset={onApply}
            onSavePreset={onSave}
            onDeletePreset={onDelete}
          />
        </StrictMode>,
      );
    });

    // Regular member sees delete button for own USER preset, NOT for BOARD preset.
    expect(container?.querySelector('button[aria-label="Xóa bộ lọc My Bugs"]')).not.toBeNull();
    expect(container?.querySelector('button[aria-label="Xóa bộ lọc Sprint Triage"]')).toBeNull();

    // Clicking a preset applies it.
    const boardChip = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Sprint Triage')) as HTMLButtonElement;
    act(() => boardChip.click());
    expect(onApply).toHaveBeenCalledWith(boardPreset);

    // Open save form -> BOARD scope option is not offered to regular member.
    const openBtn = container?.querySelector('[data-testid="open-save-preset-button"]') as HTMLButtonElement;
    act(() => openBtn.click());
    const scopeSelect = container?.querySelector('#filter-preset-scope-select') as HTMLSelectElement;
    expect(Array.from(scopeSelect.options).map((o) => o.value)).toEqual(['USER']);

    const nameInput = container?.querySelector('#filter-preset-name-input') as HTMLInputElement;
    act(() => setInputValue(nameInput, 'Khẩn cấp của tôi'));
    const form = container?.querySelector('[data-testid="save-preset-form"]') as HTMLFormElement;
    await act(async () => {
      form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    });
    expect(onSave).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'Khẩn cấp của tôi',
        scope: 'USER',
        criteria: expect.objectContaining({ priority: 'URGENT' }),
      }),
      expect.any(AbortSignal),
    );
  });

  it('lets admins save BOARD presets and shows localized Vietnamese error on ProblemDetail conflict', async () => {
    const onSave = vi.fn().mockRejectedValue(
      new ApiError('A board filter preset with this name already exists', 409, {
        status: 409,
        code: 'FILTER_PRESET_NAME_TAKEN',
      }),
    );

    act(() => {
      root?.render(
        <FilterPresetsBar
          presets={[boardPreset]}
          loading={false}
          loadError={null}
          currentFilters={EMPTY_BOARD_FILTERS}
          currentUserId="admin-1"
          canManageBoardPresets
          disabled={false}
          validLabelIds={new Set()}
          onApplyPreset={vi.fn()}
          onSavePreset={onSave}
          onDeletePreset={vi.fn()}
        />,
      );
    });

    expect(container?.querySelector('button[aria-label="Xóa bộ lọc Sprint Triage"]')).not.toBeNull();

    const openBtn = container?.querySelector('[data-testid="open-save-preset-button"]') as HTMLButtonElement;
    act(() => openBtn.click());
    const scopeSelect = container?.querySelector('#filter-preset-scope-select') as HTMLSelectElement;
    expect(Array.from(scopeSelect.options).map((o) => o.value)).toEqual(['USER', 'BOARD']);
    act(() => {
      scopeSelect.value = 'BOARD';
      scopeSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });

    const nameInput = container?.querySelector('#filter-preset-name-input') as HTMLInputElement;
    act(() => setInputValue(nameInput, 'Sprint Triage'));
    const form = container?.querySelector('[data-testid="save-preset-form"]') as HTMLFormElement;
    await act(async () => {
      form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    });

    const err = container?.querySelector('[data-testid="filter-preset-error"]');
    expect(err?.textContent).toBe('Đã có bộ lọc cùng tên trong phạm vi này.');
  });

  it('disables Save and Delete controls while a preset mutation is in flight without aborting it', async () => {
    let resolveDelete!: () => void;
    let deleteSignal: AbortSignal | null = null;
    const onDelete = vi.fn((_id: string, signal: AbortSignal) => {
      deleteSignal = signal;
      return new Promise<void>((resolve) => {
        resolveDelete = resolve;
      });
    });
    const onSave = vi.fn().mockResolvedValue(undefined);

    act(() => {
      root?.render(
        <StrictMode>
          <FilterPresetsBar
            presets={[boardPreset, userPreset]}
            loading={false}
            loadError={null}
            currentFilters={EMPTY_BOARD_FILTERS}
            currentUserId="member-1"
            canManageBoardPresets
            disabled={false}
            validLabelIds={new Set()}
            onApplyPreset={vi.fn()}
            onSavePreset={onSave}
            onDeletePreset={onDelete}
          />
        </StrictMode>,
      );
    });

    const deleteUserBtn = container?.querySelector('button[aria-label="Xóa bộ lọc My Bugs"]') as HTMLButtonElement;
    const deleteBoardBtn = container?.querySelector('button[aria-label="Xóa bộ lọc Sprint Triage"]') as HTMLButtonElement;
    const openSaveBtn = container?.querySelector('[data-testid="open-save-preset-button"]') as HTMLButtonElement;

    // Trigger delete on userPreset (stays pending).
    act(() => deleteUserBtn.click());
    expect(onDelete).toHaveBeenCalledTimes(1);
    expect(deleteUserBtn.disabled).toBe(true);
    expect(deleteBoardBtn.disabled).toBe(true);
    expect(openSaveBtn.disabled).toBe(true);

    // Competing clicks while in-flight must NOT fire a second mutation or abort the first.
    act(() => {
      deleteBoardBtn.click();
      openSaveBtn.click();
    });
    expect(onDelete).toHaveBeenCalledTimes(1);
    expect(deleteSignal?.aborted).toBe(false);

    // Resolve the delete -> buttons re-enable cleanly.
    await act(async () => {
      resolveDelete();
    });
    expect(deleteBoardBtn.disabled).toBe(false);
    expect(openSaveBtn.disabled).toBe(false);
  });
});
