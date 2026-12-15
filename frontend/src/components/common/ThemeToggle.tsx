import { useState } from 'react';
import { setAppearance } from './appearance';

export function ThemeToggle() {
  const [dark, setDark] = useState(() => document.documentElement.classList.contains('dark'));
  return (
    <button
      type="button"
      className="inline-grid size-10 shrink-0 place-items-center rounded-lg text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)]"
      aria-label="Giao diện tối"
      aria-pressed={dark}
      title={dark ? 'Chuyển sang giao diện sáng' : 'Chuyển sang giao diện tối'}
      onClick={() => {
        setAppearance(!dark);
        setDark(!dark);
      }}
    >
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" aria-hidden="true">
        {dark ? <><circle cx="12" cy="12" r="4" /><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5M18 18l1.5 1.5M5 19l1.5-1.5M18 6l1.5-1.5" /></>
          : <path d="M21 13A9 9 0 1 1 11 3a7 7 0 0 0 10 10Z" />}
      </svg>
    </button>
  );
}
