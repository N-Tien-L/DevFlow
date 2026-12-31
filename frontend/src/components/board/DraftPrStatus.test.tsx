// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { DraftPrPublishView } from '../../types/draftPr';
import { DraftPrStatus } from './DraftPrStatus';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function operation(overrides: Partial<DraftPrPublishView> = {}): DraftPrPublishView {
  return {
    operationId: '22222222-2222-4222-8222-222222222222',
    previewId: '11111111-1111-4111-8111-111111111111',
    stage: 'PR_PENDING',
    pullRequestNumber: null,
    pullRequestUrl: null,
    succeeded: false,
    ...overrides,
  };
}

describe('DraftPrStatus', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
  });

  function button(label: string) {
    return Array.from(container!.querySelectorAll<HTMLButtonElement>('button'))
      .find((item) => item.textContent?.trim() === label);
  }

  it('renders a verified draft link with safe rel attributes', async () => {
    await act(async () => {
      root?.render(
        <DraftPrStatus
          operation={operation({
            stage: 'SUCCEEDED',
            pullRequestNumber: 12,
            pullRequestUrl: 'https://github.com/acme/app/pull/12',
            succeeded: true,
          })}
          polling={false}
          busy={false}
          hasSubmitted={false}
          canCheckStatus={false}
          showResume={false}
          canResume={false}
          onCheckStatus={vi.fn()}
          onResume={vi.fn()}
        />,
      );
    });

    const link = container!.querySelector<HTMLAnchorElement>('a');
    expect(link).not.toBeNull();
    expect(link!.href).toBe('https://github.com/acme/app/pull/12');
    expect(link!.target).toBe('_blank');
    expect(link!.rel).toContain('noopener');
    expect(link!.rel).toContain('noreferrer');
  });

  it('keeps the verified PR link and warns when the observed base drifted', async () => {
    await act(async () => {
      root?.render(
        <DraftPrStatus
          operation={operation({
            stage: 'SUCCEEDED',
            pullRequestNumber: 12,
            pullRequestUrl: 'https://github.com/acme/app/pull/12',
            succeeded: true,
            baseDrift: true,
          })}
          polling={false}
          busy={false}
          hasSubmitted={false}
          canCheckStatus={false}
          showResume={false}
          canResume={false}
          onCheckStatus={vi.fn()}
          onResume={vi.fn()}
        />,
      );
    });

    const link = container!.querySelector<HTMLAnchorElement>('a');
    expect(link?.href).toBe('https://github.com/acme/app/pull/12');
    expect(container!.querySelector('[role="alert"]')?.textContent).toContain('Nhánh cơ sở');
  });

  it('never renders an unverified or non-GitHub URL as a link', async () => {
    await act(async () => {
      root?.render(
        <DraftPrStatus
          operation={operation({
            stage: 'SUCCEEDED',
            pullRequestNumber: 12,
            pullRequestUrl: 'https://evil.example/acme/app/pull/12',
            succeeded: true,
          })}
          polling={false}
          busy={false}
          hasSubmitted={false}
          canCheckStatus={false}
          showResume={false}
          canResume={false}
          onCheckStatus={vi.fn()}
          onResume={vi.fn()}
        />,
      );
    });

    expect(container!.querySelector('a')).toBeNull();
    expect(container!.textContent).toContain('chưa có liên kết GitHub đã xác minh');
  });

  it('offers explicit status check and resume for a checked safe stage', async () => {
    const onCheckStatus = vi.fn();
    const onResume = vi.fn();
    await act(async () => {
      root?.render(
        <DraftPrStatus
          operation={operation({ stage: 'REF_READY' })}
          polling={false}
          busy={false}
          hasSubmitted
          canCheckStatus
          showResume
          canResume
          onCheckStatus={onCheckStatus}
          onResume={onResume}
        />,
      );
    });

    expect(container!.textContent).toContain('Đã tạo nhánh');
    await act(async () => button('Kiểm tra trạng thái')!.click());
    await act(async () => button('Tiếp tục xuất bản')!.click());
    expect(onCheckStatus).toHaveBeenCalledTimes(1);
    expect(onResume).toHaveBeenCalledTimes(1);
  });

  it('shows polling and a pending state without claiming success', async () => {
    await act(async () => {
      root?.render(
        <DraftPrStatus
          operation={operation()}
          polling
          busy={false}
          hasSubmitted
          canCheckStatus
          showResume={false}
          canResume={false}
          onCheckStatus={vi.fn()}
          onResume={vi.fn()}
        />,
      );
    });

    expect(container!.textContent).toContain('Đang theo dõi trạng thái xuất bản');
    expect(container!.querySelector('a')).toBeNull();
  });
});
