// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { I18nProvider } from '../i18n/I18nProvider';
import ForgotPasswordPage from '../pages/ForgotPasswordPage';
import LoginPage from '../pages/LoginPage';
import { AuthProvider } from './AuthProvider';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let root: Root;
let host: HTMLDivElement;
beforeEach(() => {
  vi.stubGlobal('fetch', vi.fn(async () => new Response('{}', { status: 500, headers: { 'Content-Type': 'application/json' } })));
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

it('hands the typed e-mail to the next sign-in page once and leaves none in the browser history', async () => {
  const router = createMemoryRouter([
    { path: '/login', element: <LoginPage /> },
    { path: '/forgot-password', element: <ForgotPasswordPage /> },
    { path: '/workspaces', element: <p>Workspaces</p> },
  ], { initialEntries: ['/login?returnTo=%2Fmy-tasks'] });
  await act(async () => root.render(
    <I18nProvider initialLocale="en"><AuthProvider><RouterProvider router={router} /></AuthProvider></I18nProvider>,
  ));
  const email = () => host.querySelector<HTMLInputElement>('input[type="email"]')!;
  const follow = (href: string) => act(async () => host.querySelector<HTMLAnchorElement>(`a[href="${href}"]`)!.click());
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(email(), 'an@devflow.test');
    email().dispatchEvent(new Event('input', { bubbles: true }));
  });

  await follow('/forgot-password');
  expect(email().value).toBe('an@devflow.test');
  expect(JSON.stringify(router.state.location.state)).not.toContain('an@');
  await follow('/login');
  expect(email().value).toBe('an@devflow.test');
  expect(JSON.stringify(router.state.location.state)).not.toContain('an@');

  // Someone else signs in here and then goes back.
  await act(async () => router.navigate('/workspaces'));
  await act(async () => router.navigate(-1));
  expect(router.state.location.pathname).toBe('/login');
  expect(email().value).toBe('');
  await act(async () => router.navigate(-1));
  expect(router.state.location.pathname).toBe('/forgot-password');
  expect(email().value).toBe('');
  await act(async () => router.navigate(-1));
  expect(router.state.location.search).toBe('?returnTo=%2Fmy-tasks');
});
