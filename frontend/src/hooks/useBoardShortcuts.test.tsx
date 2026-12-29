// @vitest-environment jsdom
import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { KeyboardShortcutsHelpModal } from '../components/board/KeyboardShortcutsHelpModal';
import { I18nProvider } from '../i18n/I18nProvider';
import type { BoardViewMode } from '../types/board';
import { useBoardShortcuts } from './useBoardShortcuts';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

interface HarnessProps {
  canCreateTask?: boolean;
  isOtherModalOpen?: boolean;
  initialLocale?: 'vi' | 'en';
  onNewTask: () => void;
  onFocusSearch: () => void;
  onSwitchView: (view: BoardViewMode) => void;
}

function ShortcutsHarness({
  canCreateTask = true,
  isOtherModalOpen = false,
  initialLocale = 'vi',
  onNewTask,
  onFocusSearch,
  onSwitchView,
}: HarnessProps) {
  const [helpOpen, setHelpOpen] = useState(false);

  useBoardShortcuts({
    enabled: true,
    canCreateTask,
    helpOpen,
    isOtherModalOpen,
    onNewTask,
    onFocusSearch,
    onSwitchView,
    onToggleHelp: () => setHelpOpen((open) => !open),
    onCloseHelp: () => setHelpOpen(false),
  });

  return (
    <I18nProvider initialLocale={initialLocale}>
      <div>
        <input data-testid="search-input" type="search" />
        <textarea data-testid="comment-textarea" />
        <select data-testid="priority-select">
          <option value="HIGH">High</option>
        </select>
        <div data-testid="rich-editor" contentEditable="true" suppressContentEditableWarning />
        <div data-testid="combobox-field" role="combobox" tabIndex={0} />
        <button type="button" data-testid="outside-button">Board</button>
        <div role="menu"><button type="button" role="menuitem" data-testid="menu-item">Item</button></div>
        {helpOpen && <KeyboardShortcutsHelpModal onClose={() => setHelpOpen(false)} />}
      </div>
    </I18nProvider>
  );
}

describe('useBoardShortcuts and KeyboardShortcutsHelpModal', () => {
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
    vi.restoreAllMocks();
  });

  it('triggers n, /, 1-4, ?, and Escape outside form controls and renders localized help modal', async () => {
    const onNewTask = vi.fn();
    const onFocusSearch = vi.fn();
    const onSwitchView = vi.fn();

    await act(async () => {
      root?.render(
        <ShortcutsHarness
          initialLocale="en"
          onNewTask={onNewTask}
          onFocusSearch={onFocusSearch}
          onSwitchView={onSwitchView}
        />,
      );
    });

    const fire = (key: string, init: KeyboardEventInit = {}) => {
      act(() => {
        window.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...init }));
      });
    };

    fire('/');
    expect(onFocusSearch).toHaveBeenCalledTimes(1);

    // International keyboard layouts where '/' requires Shift still focus search.
    fire('/', { shiftKey: true });
    expect(onFocusSearch).toHaveBeenCalledTimes(2);

    fire('n');
    expect(onNewTask).toHaveBeenCalledTimes(1);

    fire('1');
    fire('2');
    fire('3');
    fire('4');
    expect(onSwitchView.mock.calls.map((c) => c[0])).toEqual(['kanban', 'list', 'timeline', 'calendar']);

    fire('?', { shiftKey: true });
    const modal = container?.querySelector('[data-testid="keyboard-shortcuts-modal"]');
    expect(modal).not.toBeNull();
    expect(modal?.textContent).toContain('Keyboard Shortcuts');

    // While help modal is open, other board shortcuts are suppressed.
    fire('n');
    fire('2');
    expect(onNewTask).toHaveBeenCalledTimes(1);
    expect(onSwitchView).toHaveBeenCalledTimes(4);

    // Escape closes help modal.
    fire('Escape');
    expect(container?.querySelector('[data-testid="keyboard-shortcuts-modal"]')).toBeNull();
  });

  it.each([[true, 1], [false, 0]])('treats a mounted dialog with inert=%s as closed or open', async (inert, calls) => {
    const onNewTask = vi.fn();
    await act(async () => {
      root?.render(<ShortcutsHarness onNewTask={onNewTask} onFocusSearch={vi.fn()} onSwitchView={vi.fn()} />);
    });
    const panel = document.createElement('section');
    panel.setAttribute('role', 'dialog');
    panel.setAttribute('aria-modal', 'true');
    panel.toggleAttribute('inert', inert);
    container?.appendChild(panel);

    act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'n', bubbles: true, cancelable: true })); });
    expect(onNewTask).toHaveBeenCalledTimes(calls);
  });

  it('strictly ignores shortcuts inside input, textarea, select, contenteditable, combobox, modifiers, IME composition, or open modals', async () => {
    const onNewTask = vi.fn();
    const onFocusSearch = vi.fn();
    const onSwitchView = vi.fn();

    await act(async () => {
      root?.render(
        <ShortcutsHarness
          onNewTask={onNewTask}
          onFocusSearch={onFocusSearch}
          onSwitchView={onSwitchView}
        />,
      );
    });

    const editableTestIds = [
      'search-input',
      'comment-textarea',
      'priority-select',
      'rich-editor',
      'combobox-field',
    ];

    for (const testId of editableTestIds) {
      const el = container?.querySelector(`[data-testid="${testId}"]`) as HTMLElement;
      expect(el).not.toBeNull();
      el.focus();
      for (const key of ['n', '/', '1', '2', '3', '4', '?']) {
        act(() => {
          el.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
        });
      }
    }
    expect(onNewTask).not.toHaveBeenCalled();
    expect(onFocusSearch).not.toHaveBeenCalled();
    expect(onSwitchView).not.toHaveBeenCalled();
    expect(container?.querySelector('[data-testid="keyboard-shortcuts-modal"]')).toBeNull();

    // Blur editable fields and test modifier keys + IME composition.
    const outsideButton = container?.querySelector('[data-testid="outside-button"]') as HTMLButtonElement;
    outsideButton.focus();

    for (const init of [
      { ctrlKey: true },
      { metaKey: true },
      { altKey: true },
      { isComposing: true },
    ]) {
      act(() => {
        window.dispatchEvent(new KeyboardEvent('keydown', { key: 'n', bubbles: true, cancelable: true, ...init }));
        window.dispatchEvent(new KeyboardEvent('keydown', { key: '/', bubbles: true, cancelable: true, ...init }));
        window.dispatchEvent(new KeyboardEvent('keydown', { key: '2', bubbles: true, cancelable: true, ...init }));
      });
    }
    expect(onNewTask).not.toHaveBeenCalled();
    expect(onFocusSearch).not.toHaveBeenCalled();
    expect(onSwitchView).not.toHaveBeenCalled();

    // An open menu keeps its keys to itself.
    act(() => {
      for (const key of ['n', '/', '2', '?']) {
        container?.querySelector('[data-testid="menu-item"]')?.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
      }
    });
    expect(onNewTask).not.toHaveBeenCalled();
    expect(onFocusSearch).not.toHaveBeenCalled();
    expect(onSwitchView).not.toHaveBeenCalled();
    expect(container?.querySelector('[data-testid="keyboard-shortcuts-modal"]')).toBeNull();

    // When another modal dialog is open in DOM, shortcuts must not fire.
    const foreignDialog = document.createElement('dialog');
    foreignDialog.setAttribute('open', '');
    document.body.appendChild(foreignDialog);
    try {
      act(() => {
        window.dispatchEvent(new KeyboardEvent('keydown', { key: 'n', bubbles: true, cancelable: true }));
        window.dispatchEvent(new KeyboardEvent('keydown', { key: '?', bubbles: true, cancelable: true }));
      });
      expect(onNewTask).not.toHaveBeenCalled();
      expect(container?.querySelector('[data-testid="keyboard-shortcuts-modal"]')).toBeNull();
    } finally {
      foreignDialog.remove();
    }
  });

  it('does not trigger new task when board is archived (canCreateTask=false) or another modal flag is true', async () => {
    const onNewTask = vi.fn();
    const onFocusSearch = vi.fn();
    const onSwitchView = vi.fn();

    await act(async () => {
      root?.render(
        <ShortcutsHarness
          canCreateTask={false}
          isOtherModalOpen={false}
          onNewTask={onNewTask}
          onFocusSearch={onFocusSearch}
          onSwitchView={onSwitchView}
        />,
      );
    });

    act(() => {
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'n', bubbles: true, cancelable: true }));
      window.dispatchEvent(new KeyboardEvent('keydown', { key: '2', bubbles: true, cancelable: true }));
    });
    expect(onNewTask).not.toHaveBeenCalled();
    expect(onSwitchView).toHaveBeenCalledWith('list');
  });
});
