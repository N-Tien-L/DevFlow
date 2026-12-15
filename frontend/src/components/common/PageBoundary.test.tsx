// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it, vi } from 'vitest';
import { PageBoundary } from './PageBoundary';

function BrokenPage(): never {
  throw new Error('private response data');
}

it('offers recovery without exposing internal errors and resets on navigation', async () => {
  const host = document.createElement('div');
  const root = createRoot(host, { onCaughtError: () => {} });
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  try {
    await act(async () => root.render(<PageBoundary key="a"><BrokenPage /></PageBoundary>));
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('Tải lại');
    expect(host.textContent).not.toContain('private response data');
    expect(host.querySelector('a')?.getAttribute('href')).toBe('/workspaces');
    await act(async () => root.render(<PageBoundary key="b">OK</PageBoundary>));
    expect(host.textContent).toBe('OK');
  } finally {
    await act(async () => root.unmount());
    vi.unstubAllGlobals();
  }
});
