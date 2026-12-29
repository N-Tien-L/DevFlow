// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { UndoToast } from './UndoToast';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe('UndoToast', () => {
  let container: HTMLDivElement | null = null;
  let root: Root | null = null;

  beforeEach(() => {
    vi.useFakeTimers();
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
    vi.useRealTimers();
  });

  it('triggers onUndo within the 6-second window and exposes polite status semantics', () => {
    const onUndo = vi.fn();
    const onDismiss = vi.fn();
    const item = { id: 'undo-1', label: 'Đã chuyển T-001 sang Đang làm', durationMs: 6000 };

    act(() => {
      root?.render(
        <StrictMode>
          <UndoToast item={item} undoing={false} onUndo={onUndo} onDismiss={onDismiss} />
        </StrictMode>,
      );
    });

    const toast = container?.querySelector('[data-testid="undo-toast"]');
    expect(toast?.getAttribute('role')).toBe('status');
    expect(toast?.getAttribute('aria-live')).toBe('polite');
    expect(toast?.textContent).toContain('Đã chuyển T-001 sang Đang làm');
    expect(toast?.textContent).toContain('6 giây');

    act(() => vi.advanceTimersByTime(2_000));
    expect(onDismiss).not.toHaveBeenCalled();

    const undoButton = container?.querySelector('[data-testid="undo-toast-action"]') as HTMLButtonElement;
    act(() => undoButton.click());
    expect(onUndo).toHaveBeenCalledTimes(1);
    expect(onUndo).toHaveBeenCalledWith(item);
  });

  it('auto-dismisses when the window expires and never triggers stale Undo afterwards', () => {
    const onUndo = vi.fn();
    const onDismiss = vi.fn();
    const item = { id: 'undo-2', label: 'Đã lưu trữ T-009', durationMs: 6000 };

    act(() => {
      root?.render(
        <StrictMode>
          <UndoToast item={item} undoing={false} onUndo={onUndo} onDismiss={onDismiss} />
        </StrictMode>,
      );
    });

    act(() => vi.advanceTimersByTime(6_000));
    expect(onDismiss).toHaveBeenCalledWith('undo-2');

    // Even if a click lands before parent unmounts the toast, expiredRef blocks stale execution.
    const undoButton = container?.querySelector('[data-testid="undo-toast-action"]') as HTMLButtonElement;
    act(() => undoButton.click());
    expect(onUndo).not.toHaveBeenCalled();
  });
});
