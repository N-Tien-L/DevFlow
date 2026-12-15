// @vitest-environment jsdom
import { act, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it } from 'vitest';
import type { BoardViewMode } from '../../types/board';
import { BoardViewSwitcher } from './BoardViewSwitcher';

function Switcher() {
  const [view, setView] = useState<BoardViewMode>('list');
  return <BoardViewSwitcher value={view} onChange={setView} />;
}

it('provides one tab stop and wraps keyboard navigation through all four views', () => {
  const host = document.body.appendChild(document.createElement('div'));
  const root = createRoot(host);
  try {
    act(() => root.render(<Switcher />));
    const tabs = Array.from(host.querySelectorAll('button'));
    expect(tabs.filter(tab => tab.tabIndex === 0)).toEqual([tabs[1]]);
    tabs[1].focus();
    for (const [key, index] of [['End', 3], ['ArrowRight', 0], ['ArrowLeft', 3], ['Home', 0]] as const) {
      act(() => { document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true })); });
      expect(document.activeElement).toBe(tabs[index]);
      expect(tabs[index].getAttribute('aria-selected')).toBe('true');
    }
  } finally {
    act(() => root.unmount());
    host.remove();
  }
});
