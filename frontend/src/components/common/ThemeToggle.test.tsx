// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it } from 'vitest';
import { ThemeToggle } from './ThemeToggle';

it('keeps an explicit appearance across navigation', () => {
  const host = document.createElement('div');
  const root = createRoot(host);
  const initial = document.documentElement.classList.contains('dark');
  try {
    act(() => root.render(<ThemeToggle />));
    act(() => host.querySelector('button')!.click());
    expect(document.documentElement.classList.contains('dark')).toBe(!initial);
    expect(localStorage.getItem('devflow.appearance')).toBe(initial ? 'light' : 'dark');
    act(() => root.render(null));
    act(() => root.render(<ThemeToggle />));
    expect(host.querySelector('button')?.getAttribute('aria-pressed')).toBe(String(!initial));
  } finally {
    act(() => root.unmount());
    localStorage.removeItem('devflow.appearance');
    document.documentElement.classList.toggle('dark', initial);
  }
});
