// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as authApi from '../api/authApi';
import * as authModule from '../auth/AuthProvider';
import { I18nProvider } from '../i18n/I18nProvider';
import EmailVerificationPage from './EmailVerificationPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  vi.spyOn(authModule, 'useAuth').mockReturnValue({ user: null } as ReturnType<typeof authModule.useAuth>);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  window.localStorage.clear();
  window.history.replaceState(null, '', '/');
  vi.restoreAllMocks();
});

async function open() {
  window.history.replaceState(null, '', `/verify-email?token=${'a'.repeat(43)}`);
  await act(async () => root.render(
    <I18nProvider><MemoryRouter initialEntries={['/verify-email']}><EmailVerificationPage /></MemoryRouter></I18nProvider>,
  ));
}

async function submit(password: string) {
  const input = container.querySelector<HTMLInputElement>('input[autocomplete="new-password"]')!;
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, password);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
  await act(async () => container.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
  return input;
}

it('keeps a weak password on the page, focuses the field and shows which rules are unmet', async () => {
  const verify = vi.spyOn(authApi, 'verifyEmail').mockResolvedValue(undefined as never);
  await open();
  const input = await submit('weak');
  expect(verify).not.toHaveBeenCalled();
  expect(input.getAttribute('aria-invalid')).toBe('true');
  expect(document.activeElement).toBe(input);
  expect(container.textContent).toContain('chưa đạt');
});

it('sends an accepted password once and offers sign-in', async () => {
  const verify = vi.spyOn(authApi, 'verifyEmail').mockResolvedValue(undefined as never);
  await open();
  await submit('Devflow123');
  expect(verify).toHaveBeenCalledTimes(1);
  expect(verify.mock.calls[0].slice(0, 2)).toEqual(['a'.repeat(43), 'Devflow123']);
  expect(container.querySelector('a[href="/login"]')).not.toBeNull();
});

it('changes the language of a public page and remembers it', async () => {
  await open();
  await act(async () => container.querySelector<HTMLButtonElement>('[data-testid="locale-btn-en"]')?.click());
  expect(document.documentElement.lang).toBe('en');
  expect(window.localStorage.getItem('devflow.locale')).toBe('en');
});
