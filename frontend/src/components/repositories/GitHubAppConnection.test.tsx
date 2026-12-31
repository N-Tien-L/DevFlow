// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { GitHubAppConnectionController } from '../../hooks/useGitHubAppConnection';
import { GitHubAppConnection } from './GitHubAppConnection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let root: Root | null = null;
let container: HTMLDivElement;

function controllerStub(overrides: Partial<GitHubAppConnectionController> = {}) {
  return {
    installations: [],
    repositories: [],
    installationsLoaded: false,
    repositoriesLoaded: false,
    loadingInstallations: false,
    loadingRepositories: false,
    startingInstallation: false,
    saving: false,
    retryAfterSeconds: null,
    appUnavailable: false,
    error: null,
    notice: null,
    loadAuthorizedInstallations: vi.fn(async () => undefined),
    loadRepositories: vi.fn(async () => undefined),
    clearRepositories: vi.fn(),
    startInstallation: vi.fn(async () => undefined),
    saveConnection: vi.fn(async () => true),
    ...overrides,
  } as unknown as GitHubAppConnectionController;
}

async function mount(controller: GitHubAppConnectionController, canManage = true) {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () =>
    root?.render(
      <GitHubAppConnection
        controller={controller}
        boards={[]}
        canManage={canManage}
        upgradeTarget={null}
        onCancelUpgrade={vi.fn()}
      />,
    ));
}

function buttonNamed(label: string) {
  const button = Array.from(container.querySelectorAll('button')).find((element) =>
    element.textContent?.includes(label));
  if (!button) throw new Error(`No button ${label}`);
  return button;
}

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
});

describe('GitHubAppConnection', () => {
  it('is absent for non-managers', async () => {
    await mount(controllerStub(), false);
    expect(container.textContent).toBe('');
    expect(container.querySelector('button')).toBeNull();
  });

  it('offers install, existing-installation and explicit authorized-installation actions', async () => {
    const controller = controllerStub();
    await mount(controller);

    await act(async () => buttonNamed('Tải installation đã cấp quyền').click());
    await act(async () => buttonNamed('Cài đặt GitHub App').click());
    await act(async () => buttonNamed('Dùng installation hiện có').click());

    expect(controller.loadAuthorizedInstallations).toHaveBeenCalledTimes(1);
    expect(controller.startInstallation).toHaveBeenNthCalledWith(1, false);
    expect(controller.startInstallation).toHaveBeenNthCalledWith(2, true);
  });

  it('explains pending approval or cancellation when no authorized installation is available', async () => {
    await mount(controllerStub({ installationsLoaded: true, installations: [] }));
    expect(container.textContent).toContain('Chưa có installation');
    expect(container.textContent).toContain('đang chờ tổ chức phê duyệt');
    expect(container.textContent).toContain('đã hủy');
  });

  it('hides App onboarding and explains HTTPS configuration failure when unavailable', async () => {
    await mount(controllerStub({
      appUnavailable: true,
      error: 'GitHub App chưa khả dụng vì cấu hình HTTPS công khai chưa hợp lệ.',
    }));

    expect(container.textContent).toContain('HTTPS');
    expect(() => buttonNamed('Cài đặt GitHub App')).toThrow();
    expect(() => buttonNamed('Tải installation đã cấp quyền')).toThrow();
  });
});
