// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it, vi } from 'vitest';
import type { ApiRequest } from '../../api/boardApi';
import { ArchivedCardsDrawer } from './ArchivedCardsDrawer';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

it('retries failed loads, pages, opens read-only detail and preserves cards after a failed restore', async () => {
  HTMLDialogElement.prototype.showModal ??= function () { this.setAttribute('open', ''); };
  const container = document.createElement('div');
  document.body.append(container);
  const root = createRoot(container);
  const onOpenCard = vi.fn();
  const onChanged = vi.fn();
  let failLoad = true;
  let malformed = false;
  let lastPageEmpty = false;
  const request = vi.fn(async (path: string, init?: RequestInit) => {
    if (init?.method === 'DELETE') throw new Error('Không thể khôi phục');
    if (failLoad) throw new Error('Không thể tải');
    if (malformed) return [];
    const page = path.includes('page=1') ? 1 : 0;
    if (lastPageEmpty && page === 1) {
      return { items: [], page, size: 20, totalElements: 20, totalPages: 1, restoreAllowed: true };
    }
    return {
      items: [{ id: 'card-' + page, title: 'Thẻ ' + page, columnId: 'column', archivedAt: '2026-12-12T10:00:00Z', version: 2 }],
      page, size: 20, totalElements: lastPageEmpty ? 20 : 21, totalPages: lastPageEmpty ? 1 : 2, restoreAllowed: true,
    };
  });
  const click = async (name: string) => {
    const button = Array.from(container.querySelectorAll('button')).find((el) => el.textContent?.trim() === name);
    expect(button).toBeDefined();
    await act(async () => button?.click());
  };
  const render = (refreshVersion: number) => act(async () => root.render(
    <ArchivedCardsDrawer boardId="board" refreshVersion={refreshVersion} canRestore
      request={request as unknown as ApiRequest} onChanged={onChanged} onClose={vi.fn()} onOpenCard={onOpenCard} />,
  ));
  try {
    await render(0);
    expect(container.textContent).toContain('Không thể tải');
    failLoad = false;
    malformed = true;
    await click('Thử lại');
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('Không thể tải kho lưu trữ');
    malformed = false;
    await click('Thử lại');
    await click('Trang sau');
    await click('Thẻ 1');
    expect(onOpenCard).toHaveBeenCalledWith('card-1');
    await click('Khôi phục');
    expect(container.textContent).toContain('Không thể khôi phục');
    expect(container.textContent).toContain('Thẻ 1');
    expect(onChanged).not.toHaveBeenCalled();
    lastPageEmpty = true;
    await render(1);
    expect(container.textContent).toContain('Thẻ 0');
    expect(container.textContent).not.toContain('Thẻ 1');
  } finally {
    act(() => root.unmount());
    container.remove();
  }
});
