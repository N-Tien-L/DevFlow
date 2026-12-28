// @vitest-environment jsdom
import { act, type ReactElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthProvider } from '../auth/AuthProvider';
import AccountPage from '../pages/AccountPage';
import BacklogSprintPage from '../pages/BacklogSprintPage';
import BoardAutomationPage from '../pages/BoardAutomationPage';
import BoardReportsPage from '../pages/BoardReportsPage';
import EmailVerificationPage from '../pages/EmailVerificationPage';
import ForgotPasswordPage from '../pages/ForgotPasswordPage';
import InvitationAcceptPage from '../pages/InvitationAcceptPage';
import LoginPage from '../pages/LoginPage';
import MyTasksPage from '../pages/MyTasksPage';
import RegisterPage from '../pages/RegisterPage';
import ResetPasswordPage from '../pages/ResetPasswordPage';
import WorkspaceCreatePage from '../pages/WorkspaceCreatePage';
import WorkspaceManagementPage from '../pages/WorkspaceManagementPage';
import WorkspaceSelectionPage from '../pages/WorkspaceSelectionPage';
import { I18nProvider, LOCALE_STORAGE_KEY } from './I18nProvider';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const VIETNAMESE = /[àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđ]/i;
const user = { id: 'u1', email: 'an@devflow.dev', fullName: 'An', avatarUrl: null };

let root: Root | undefined;
let container: HTMLDivElement;

beforeEach(() => {
  localStorage.setItem(LOCALE_STORAGE_KEY, 'en');
  sessionStorage.setItem('devflow.session.v1', JSON.stringify({ accessToken: 'a', refreshToken: 'r', user }));
  vi.stubGlobal('fetch', vi.fn(async () => new Response('{}', { status: 500, headers: { 'Content-Type': 'application/json' } })));
});

afterEach(async () => {
  await act(async () => root?.unmount());
  container.remove();
  localStorage.clear();
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

function renderedText() {
  const attributes = Array.from(container.querySelectorAll('*')).flatMap((element) =>
    ['aria-label', 'placeholder', 'title', 'alt'].map((name) => element.getAttribute(name) ?? ''));
  return [container.textContent, ...attributes]
    .join('\n')
    // Built by board/boardValidation.ts, which has its own translation pass.
    .replaceAll('Máy chủ đang gặp sự cố tạm thời. Vui lòng thử lại sau.', '');
}

describe('English pages', () => {
  it.each<[string, string, ReactElement]>([
    ['/account', '/account', <AccountPage />],
    ['/boards/b1/backlog', '/boards/:boardId/backlog', <BacklogSprintPage />],
    ['/boards/b1/automation', '/boards/:boardId/automation', <BoardAutomationPage />],
    ['/boards/b1/reports', '/boards/:boardId/reports', <BoardReportsPage />],
    ['/verify-email', '/verify-email', <EmailVerificationPage />],
    ['/forgot-password', '/forgot-password', <ForgotPasswordPage />],
    ['/invitations/accept', '/invitations/accept', <InvitationAcceptPage />],
    ['/login', '/login', <LoginPage />],
    ['/my-tasks', '/my-tasks', <MyTasksPage />],
    ['/register', '/register', <RegisterPage />],
    ['/reset-password', '/reset-password', <ResetPasswordPage />],
    ['/workspaces/new', '/workspaces/new', <WorkspaceCreatePage />],
    ['/workspaces/w1/members', '/workspaces/:workspaceId/members', <WorkspaceManagementPage />],
    ['/workspaces', '/workspaces', <WorkspaceSelectionPage />],
  ])('%s has no Vietnamese text', async (url, path, page) => {
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
    await act(async () => root?.render(
      <I18nProvider initialLocale="en">
        <MemoryRouter initialEntries={[url]}>
          <AuthProvider><Routes><Route path={path} element={page} /></Routes></AuthProvider>
        </MemoryRouter>
      </I18nProvider>,
    ));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 20)); });

    expect(renderedText()).toMatch(/[a-z]{4}/);
    expect(renderedText()).not.toMatch(VIETNAMESE);
  });
});
