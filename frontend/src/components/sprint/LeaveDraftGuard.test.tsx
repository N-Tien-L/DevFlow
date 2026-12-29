// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { createMemoryRouter, Link, RouterProvider } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LeaveDraftGuard } from './LeaveDraftGuard';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

describe('LeaveDraftGuard', () => {
  let root: Root;
  let container: HTMLDivElement;
  let router: ReturnType<typeof createMemoryRouter>;

  beforeEach(async () => {
    // As in a browser: nothing in a closed dialog takes the focus, and closing gives it back only while the dialog is in the page.
    const before = new WeakMap<Element, Element | null>();
    const focus = HTMLElement.prototype.focus;
    vi.spyOn(HTMLElement.prototype, 'focus').mockImplementation(function (this: HTMLElement) {
      if (!this.closest('dialog:not([open])')) focus.call(this);
    });
    HTMLDialogElement.prototype.showModal = function () {
      before.set(this, document.activeElement);
      this.setAttribute('open', '');
      this.querySelector('button')?.focus();
    };
    HTMLDialogElement.prototype.close = function () {
      this.removeAttribute('open');
      if (this.isConnected) (before.get(this) as HTMLElement | null)?.focus();
    };
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
    router = createMemoryRouter([
      { path: '/other', element: <p>Other</p> },
      { path: '/sprint', element: <><input id="date" /><Link to="/other">Leave</Link><LeaveDraftGuard draft /></> },
    ], { initialEntries: ['/other', '/sprint'] });
    await act(async () => root.render(<RouterProvider router={router} />));
    await settle();
  });
  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.restoreAllMocks();
    Reflect.deleteProperty(HTMLDialogElement.prototype, 'showModal');
    Reflect.deleteProperty(HTMLDialogElement.prototype, 'close');
  });

  const dialog = () => container.querySelector('dialog');
  const stay = {
    'the button': () => dialog()!.querySelector('button')!.click(),
    Escape: () => dialog()!.dispatchEvent(new Event('cancel', { cancelable: true })),
  };

  it.each([
    ['a link', 'the button'], ['a link', 'Escape'], ['Back', 'the button'], ['Back', 'Escape'],
  ] as const)('gives the focus back after %s was answered with %s', async (way, answer) => {
    const from = container.querySelector<HTMLElement>(way === 'Back' ? '#date' : 'a')!;
    from.focus();
    await act(async () => { if (way === 'Back') void router.navigate(-1); else from.click(); });
    await settle();
    expect(dialog()!.contains(document.activeElement)).toBe(true);
    await act(async () => { stay[answer](); });
    await settle();
    expect(dialog()).toBeNull();
    expect(router.state.location.pathname).toBe('/sprint');
    expect(document.activeElement).toBe(from);
  });
});
