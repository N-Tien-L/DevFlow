// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { BoardSummary } from '../../types/board';
import type { RepositoryConnection } from '../../hooks/useGitHubAppConnection';
import { GitHubRepositoryPicker } from './GitHubRepositoryPicker';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const BOARD: BoardSummary = {
  id: '22222222-2222-4222-8222-222222222222',
  workspaceId: '11111111-1111-4111-8111-111111111111',
  name: 'Sprint',
  description: null,
  archived: false,
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-01T00:00:00Z',
};

const UPGRADE_TARGET: RepositoryConnection = {
  id: '33333333-3333-4333-8333-333333333333',
  workspaceId: BOARD.workspaceId,
  boardId: BOARD.id,
  repository: 'devflow/app',
  repositoryUrl: 'https://github.com/devflow/app',
  callbackUrl: 'https://devflow.example.com/api/v1/gitci/webhook/github?repositoryId=33333333-3333-4333-8333-333333333333',
  status: 'VERIFIED',
  verified: true,
  managedSecret: true,
  lastDeliveryAt: null,
  recentFailureCount: 0,
  previousSecretValidUntil: null,
  connectionMode: 'MANUAL',
  appAccess: null,
  removalPending: false,
  draftEnabled: false,
};

let root: Root | null = null;
let container: HTMLDivElement;

function setSelect(select: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')?.set?.call(select, value);
  select.dispatchEvent(new Event('change', { bubbles: true }));
}

async function mount(element: React.ReactNode) {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(element));
}

function selectByLabel(label: string) {
  const select = container.querySelector<HTMLSelectElement>(`select[aria-label="${label}"]`);
  if (!select) throw new Error(`No select ${label}`);
  return select;
}

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
});

describe('GitHubRepositoryPicker', () => {
  it('requires an explicit repository load, then saves the selected installation, repository and board', async () => {
    const onLoadRepositories = vi.fn();
    const onSave = vi.fn();
    await mount(
      <GitHubRepositoryPicker
        installations={[{ id: 123, account: 'acme' }]}
        repositories={[
          { id: 456, name: 'devflow/app' },
          { id: 789, name: 'devflow/web' },
        ]}
        repositoriesLoaded
        boards={[BOARD]}
        loadingRepositories={false}
        saving={false}
        retryAfterSeconds={null}
        upgradeTarget={null}
        onLoadRepositories={onLoadRepositories}
        onClearRepositories={vi.fn()}
        onSave={onSave}
        onCancelUpgrade={vi.fn()}
      />,
    );

    const installation = selectByLabel('Installation GitHub');
    await act(async () => setSelect(installation, '123'));
    await act(async () => {
      const load = Array.from(container.querySelectorAll('button')).find((button) =>
        button.textContent?.includes('Tải repository'));
      load?.click();
    });
    expect(onLoadRepositories).toHaveBeenCalledWith(123);

    await act(async () => setSelect(selectByLabel('Repository'), '456'));
    await act(async () => setSelect(selectByLabel('Board'), BOARD.id));

    const save = Array.from(container.querySelectorAll('button')).find((button) =>
      button.textContent?.includes('Lưu kết nối')) as HTMLButtonElement | undefined;
    expect(save?.disabled).toBe(false);
    await act(async () => save?.click());

    expect(onSave).toHaveBeenCalledWith({
      installationId: 123,
      repositoryId: 456,
      boardId: BOARD.id,
    });
  });

  it('requires explicit confirmation and the same repository name for a manual upgrade', async () => {
    const onSave = vi.fn();
    await mount(
      <GitHubRepositoryPicker
        installations={[{ id: 123, account: 'acme' }]}
        repositories={[
          { id: 456, name: 'devflow/app' },
          { id: 789, name: 'devflow/other' },
        ]}
        repositoriesLoaded
        boards={[BOARD]}
        loadingRepositories={false}
        saving={false}
        retryAfterSeconds={null}
        upgradeTarget={UPGRADE_TARGET}
        onLoadRepositories={vi.fn()}
        onClearRepositories={vi.fn()}
        onSave={onSave}
        onCancelUpgrade={vi.fn()}
      />,
    );

    await act(async () => setSelect(selectByLabel('Installation GitHub'), '123'));
    await act(async () => setSelect(selectByLabel('Repository'), '789'));
    expect(container.textContent).toContain('Chọn đúng repository devflow/app');

    await act(async () => setSelect(selectByLabel('Repository'), '456'));
    const confirm = container.querySelector<HTMLInputElement>('input[type="checkbox"]');
    expect(confirm?.checked).toBe(false);

    const button = Array.from(container.querySelectorAll('button')).find((element) =>
      element.textContent?.includes('Xác nhận nâng cấp')) as HTMLButtonElement | undefined;
    expect(button?.disabled).toBe(true);

    await act(async () => confirm?.click());
    expect(button?.disabled).toBe(false);
    await act(async () => button?.click());

    expect(onSave).toHaveBeenCalledWith({
      installationId: 123,
      repositoryId: 456,
      boardId: BOARD.id,
      upgradeRepositoryId: UPGRADE_TARGET.id,
    });
  });
});
