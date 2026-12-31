// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { DraftPrPreview as DraftPrPreviewData } from '../../types/draftPr';
import { DraftPrConfirmation } from './DraftPrConfirmation';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function preview(): DraftPrPreviewData {
  return {
    id: '11111111-1111-4111-8111-111111111111',
    digest: 'a'.repeat(64),
    diff: '--- a/file.ts\n+++ b/file.ts\n',
    files: ['file.ts'],
    branch: 'draft/fix-file',
    baseSha: 'b'.repeat(40),
    expiresAt: new Date(Date.now() + 15 * 60_000).toISOString(),
  };
}

describe('DraftPrConfirmation', () => {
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

  it('shows the CI warning and calls only the chosen explicit action', async () => {
    const onConfirm = vi.fn();
    const onCancel = vi.fn();
    await act(async () => {
      root?.render(
        <DraftPrConfirmation
          preview={preview()}
          repositoryName="acme/app"
          busy={false}
          disabled={false}
          onConfirm={onConfirm}
          onCancel={onCancel}
        />,
      );
    });

    expect(container!.textContent).toContain('GitHub Actions/CI');
    expect(container!.textContent).toContain('Nhánh đích');
    expect(container!.textContent).not.toContain('Nhánh mới');
    expect(container!.textContent).toContain('Chỉ bấm xác nhận nếu bạn đã xem đúng nội dung diff');
    expect(onConfirm).not.toHaveBeenCalled();
    expect(onCancel).not.toHaveBeenCalled();

    await act(async () => button('Xác nhận tạo Draft PR')!.click());
    expect(onConfirm).toHaveBeenCalledTimes(1);
    expect(onCancel).not.toHaveBeenCalled();

    await act(async () => button('Hủy bản xem trước')!.click());
    expect(onCancel).toHaveBeenCalledTimes(1);
  });

  it('disables both actions while busy or blocked', async () => {
    await act(async () => {
      root?.render(
        <DraftPrConfirmation
          preview={preview()}
          repositoryName="acme/app"
          busy
          disabled
          onConfirm={vi.fn()}
          onCancel={vi.fn()}
        />,
      );
    });

    expect(button('Xác nhận tạo Draft PR')!.disabled).toBe(true);
    expect(button('Hủy bản xem trước')!.disabled).toBe(true);
  });
});
