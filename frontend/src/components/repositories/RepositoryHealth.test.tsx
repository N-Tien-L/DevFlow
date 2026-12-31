// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, describe, expect, it } from 'vitest';
import type { RepositoryConnection } from '../../hooks/useGitHubAppConnection';
import { RepositoryHealth } from './RepositoryHealth';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const BASE: RepositoryConnection = {
  id: '33333333-3333-4333-8333-333333333333',
  workspaceId: '11111111-1111-4111-8111-111111111111',
  boardId: '22222222-2222-4222-8222-222222222222',
  repository: 'devflow/app',
  repositoryUrl: 'https://github.com/devflow/app',
  callbackUrl: 'https://devflow.example.com/api/v1/gitci/webhook/github?repositoryId=33333333-3333-4333-8333-333333333333',
  status: 'VERIFIED',
  verified: true,
  managedSecret: true,
  lastDeliveryAt: '2026-12-12T10:00:00Z',
  recentFailureCount: 1,
  previousSecretValidUntil: null,
  connectionMode: 'MANUAL',
  appAccess: null,
  removalPending: false,
  draftEnabled: false,
};

let root: Root | null = null;
let container: HTMLDivElement;

function mount(connection: RepositoryConnection) {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  return act(async () => root?.render(<RepositoryHealth connection={connection} />));
}

function rerender(connection: RepositoryConnection) {
  return act(async () => root?.render(<RepositoryHealth connection={connection} />));
}

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
});

describe('RepositoryHealth', () => {
  it('shows manual delivery health without revealing any stored secret', async () => {
    await mount(BASE);

    expect(container.textContent).toContain('Webhook thủ công');
    expect(container.textContent).toContain('Đã xác minh');
    expect(container.textContent).toContain('Lần gửi gần nhất');
    expect(container.textContent).toContain('Lỗi xử lý trong 24 giờ');
    expect(container.textContent).toContain(BASE.callbackUrl!);
    expect(container.textContent).toContain('Secret do DevFlow quản lý');
    expect(container.textContent).not.toContain('C'.repeat(43));
  });

  it('distinguishes suspended GitHub App access and shows the App webhook endpoint', async () => {
    await mount({
      ...BASE,
      callbackUrl: 'https://devflow.example.com/api/v1/gitci/webhook/github-app',
      status: 'SUSPENDED',
      verified: false,
      managedSecret: false,
      connectionMode: 'APP',
      appAccess: 'SUSPENDED',
    });

    expect(container.textContent).toContain('GitHub App');
    expect(container.textContent).toContain('Tạm ngưng');
    expect(container.textContent).not.toContain('SUSPENDED');
    expect(container.textContent).toContain('/api/v1/gitci/webhook/github-app');
    expect(container.textContent).not.toContain('Thêm webhook riêng');
  });

  it('keeps residual access warnings separate from manual delivery status and clears only when verified', async () => {
    const pending = {
      ...BASE,
      removalPending: true,
    };
    await mount(pending);

    expect(container.textContent).toContain('Đã xác minh');
    expect(container.textContent).toContain('Quyền truy cập GitHub App có thể vẫn còn');
    expect(container.textContent).toContain('Gỡ quyền truy cập repository này');
    expect(container.textContent).toContain('làm mới trạng thái kết nối');

    await rerender({ ...pending, removalPending: false });
    expect(container.textContent).not.toContain('Quyền truy cập GitHub App có thể vẫn còn');
    expect(container.textContent).toContain('Đã xác minh');
  });

  it('separates active installation access from the first verified App repository delivery', async () => {
    const cutover: RepositoryConnection = {
      ...BASE,
      connectionMode: 'APP',
      status: 'ACTIVE',
      appAccess: 'ACTIVE',
      verified: false,
      lastDeliveryAt: null,
      recentFailureCount: 0,
    };
    await mount(BASE);
    await rerender(cutover);
    expect(container.textContent).toContain('Đang hoạt động');
    expect(container.textContent).toContain('Chưa nhận sự kiện GitHub App đã xác minh');
    await rerender({ ...cutover, verified: true, lastDeliveryAt: BASE.lastDeliveryAt });
    expect(container.textContent).toContain('Đang hoạt động');
    expect(container.textContent).toContain('Đã nhận sự kiện GitHub App đã xác minh');
    expect(container.textContent).not.toContain('Chưa nhận sự kiện GitHub App đã xác minh');
  });
});
