import { useEffect, useRef } from 'react';
import type { BoardViewMode } from '../types/board';

const EDITABLE_TAGS = new Set(['INPUT', 'TEXTAREA', 'SELECT']);
const EDITABLE_ROLES = new Set(['textbox', 'combobox', 'searchbox']);

function isElementEditable(element: Element | null): boolean {
  if (!(element instanceof HTMLElement)) {
    return false;
  }
  if (EDITABLE_TAGS.has(element.tagName)) {
    return true;
  }
  if (element.isContentEditable) {
    return true;
  }
  const contentEditableAttr = element.getAttribute('contenteditable');
  if (contentEditableAttr !== null && contentEditableAttr.toLowerCase() !== 'false') {
    return true;
  }
  if (element.closest('[contenteditable]:not([contenteditable="false"])') !== null) {
    return true;
  }
  const role = element.getAttribute('role');
  if (role !== null && EDITABLE_ROLES.has(role.toLowerCase())) {
    return true;
  }
  if (element.closest('[role="textbox"], [role="combobox"], [role="searchbox"]') !== null) {
    return true;
  }
  return false;
}

/** Returns true when keyboard focus or event target resides inside a text/form input control. */
export function isEditableEventTarget(target: EventTarget | null): boolean {
  if (target instanceof Element && isElementEditable(target)) {
    return true;
  }
  if (typeof document !== 'undefined' && isElementEditable(document.activeElement)) {
    return true;
  }
  return false;
}

/** Returns true when any open <dialog> or modal overlay is currently active in the DOM. */
export function hasOpenModalOverlay(): boolean {
  if (typeof document === 'undefined') {
    return false;
  }
  // The closed AI chat panel stays mounted as an inert dialog, and must not count as open.
  return Array.from(document.querySelectorAll('dialog[open], [role="dialog"][aria-modal="true"]'))
    .some((element) => element.closest('[inert]') === null);
}

export interface UseBoardShortcutsOptions {
  enabled: boolean;
  canCreateTask: boolean;
  helpOpen: boolean;
  isOtherModalOpen: boolean;
  onNewTask(): void;
  onFocusSearch(): void;
  onSwitchView(view: BoardViewMode): void;
  onToggleHelp(): void;
  onCloseHelp(): void;
}

/**
 * Registers input-safe global keyboard shortcuts for BoardPage:
 * - `n`: open Create Task modal (active, non-archived board)
 * - `/`: focus board filter search input
 * - `1`–`4`: switch board views (Kanban, List, Timeline, Calendar)
 * - `?`: toggle keyboard shortcuts help modal
 * - `Escape`: close keyboard shortcuts help modal
 */
export function useBoardShortcuts({
  enabled,
  canCreateTask,
  helpOpen,
  isOtherModalOpen,
  onNewTask,
  onFocusSearch,
  onSwitchView,
  onToggleHelp,
  onCloseHelp,
}: UseBoardShortcutsOptions): void {
  const optionsRef = useRef({
    enabled,
    canCreateTask,
    helpOpen,
    isOtherModalOpen,
    onNewTask,
    onFocusSearch,
    onSwitchView,
    onToggleHelp,
    onCloseHelp,
  });
  optionsRef.current = {
    enabled,
    canCreateTask,
    helpOpen,
    isOtherModalOpen,
    onNewTask,
    onFocusSearch,
    onSwitchView,
    onToggleHelp,
    onCloseHelp,
  };

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      const current = optionsRef.current;
      if (!current.enabled) return;
      if (event.defaultPrevented || event.isComposing || event.keyCode === 229) return;
      if (event.ctrlKey || event.metaKey || event.altKey) return;

      if (event.key === 'Escape') {
        if (current.helpOpen) {
          event.preventDefault();
          current.onCloseHelp();
        }
        return;
      }

      if (isEditableEventTarget(event.target)) {
        return;
      }

      // An open menu owns the keyboard until it closes.
      if (event.target instanceof Element && event.target.closest('[role="menu"]')) {
        return;
      }

      if (current.isOtherModalOpen) {
        return;
      }

      if (current.helpOpen) {
        if (event.key === '?') {
          event.preventDefault();
          current.onToggleHelp();
        }
        return;
      }

      if (hasOpenModalOverlay()) {
        return;
      }

      if (event.key === '?') {
        event.preventDefault();
        current.onToggleHelp();
        return;
      }

      if (event.key === '/') {
        event.preventDefault();
        current.onFocusSearch();
        return;
      }

      if (event.shiftKey) {
        return;
      }

      switch (event.key) {
        case 'n':
        case 'N':
          if (current.canCreateTask) {
            event.preventDefault();
            current.onNewTask();
          }
          break;
        case '1':
          event.preventDefault();
          current.onSwitchView('kanban');
          break;
        case '2':
          event.preventDefault();
          current.onSwitchView('list');
          break;
        case '3':
          event.preventDefault();
          current.onSwitchView('timeline');
          break;
        case '4':
          event.preventDefault();
          current.onSwitchView('calendar');
          break;
        default:
          break;
      }
    };

    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, []);
}
