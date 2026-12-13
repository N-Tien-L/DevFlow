// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { BoardExportMenu } from './BoardExportMenu';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 15)));

describe('BoardExportMenu', () => {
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
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  function mockAuth(token = 'jwt-valid-token') {
    const getValidAccessToken = vi.fn(async () => token);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'member@devflow.vn', fullName: 'Member', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken,
      request: vi.fn(),
    });
    return getValidAccessToken;
  }

  it('downloads authenticated CSV and PDF blobs and defers object URL revocation', async () => {
    vi.useFakeTimers();
    const getToken = mockAuth('jwt-export-123');
    const createObjectURL = vi.fn(() => 'blob:export-url');
    const revokeObjectURL = vi.fn();
    vi.stubGlobal('URL', { ...URL, createObjectURL, revokeObjectURL });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);

    const fetchSpy = vi.spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(new Response(new Blob(['\uFEFFa,b'], { type: 'text/csv' }), {
        status: 200,
        headers: {
          'Content-Type': 'text/csv;charset=UTF-8',
          'Content-Disposition': 'attachment; filename="board-sprint.csv"',
        },
      }))
      .mockResolvedValueOnce(new Response(new Blob(['%PDF-1.4'], { type: 'application/pdf' }), {
        status: 200,
        headers: {
          'Content-Type': 'application/pdf',
          'Content-Disposition': 'attachment; filename="board-sprint.pdf"',
        },
      }));

    await act(async () => {
      root?.render(<BoardExportMenu boardId="board-9" />);
    });

    // Open menu and toggle includeArchived, then export CSV.
    const trigger = container?.querySelector<HTMLButtonElement>('button[aria-haspopup="menu"]');
    await act(async () => { trigger?.click(); });
    const checkbox = container?.querySelector<HTMLInputElement>('input[type="checkbox"]');
    await act(async () => { checkbox?.click(); });

    const csvItem = Array.from(container?.querySelectorAll<HTMLButtonElement>('button[role="menuitem"]') ?? [])
      .find((b) => b.textContent?.includes('Xuất CSV'));
    await act(async () => { csvItem?.click(); });
    await act(async () => { await vi.advanceTimersByTimeAsync(20); });

    expect(getToken).toHaveBeenCalledTimes(1);
    expect(fetchSpy).toHaveBeenNthCalledWith(
      1,
      '/api/v1/boards/board-9/export/csv?includeArchived=true',
      expect.objectContaining({
        headers: expect.objectContaining({ Authorization: 'Bearer jwt-export-123' }),
      }),
    );
    expect(createObjectURL).toHaveBeenCalledTimes(1);
    expect(clickSpy).toHaveBeenCalledTimes(1);
    expect(revokeObjectURL).not.toHaveBeenCalled();

    await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:export-url');

    // Re-open menu and export PDF.
    await act(async () => { trigger?.click(); });
    const pdfItem = Array.from(container?.querySelectorAll<HTMLButtonElement>('button[role="menuitem"]') ?? [])
      .find((b) => b.textContent?.includes('Xuất PDF'));
    await act(async () => { pdfItem?.click(); });
    await act(async () => { await vi.advanceTimersByTimeAsync(20); });

    expect(fetchSpy).toHaveBeenNthCalledWith(
      2,
      '/api/v1/boards/board-9/export/pdf?includeArchived=true',
      expect.objectContaining({
        headers: expect.objectContaining({ Authorization: 'Bearer jwt-export-123' }),
      }),
    );
    expect(revokeObjectURL).toHaveBeenCalledTimes(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
    expect(revokeObjectURL).toHaveBeenCalledTimes(2);
  });

  it('displays localized Vietnamese error notice on 429 rate limit without leaking raw English', async () => {
    mockAuth();
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        JSON.stringify({ status: 429, code: 'RATE_LIMIT_EXCEEDED', detail: 'Too many board changes.' }),
        {
          status: 429,
          headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '12' },
        },
      ),
    );

    await act(async () => {
      root?.render(<BoardExportMenu boardId="board-9" />);
    });
    const trigger = container?.querySelector<HTMLButtonElement>('button[aria-haspopup="menu"]');
    await act(async () => { trigger?.click(); });
    const pdfItem = Array.from(container?.querySelectorAll<HTMLButtonElement>('button[role="menuitem"]') ?? [])
      .find((b) => b.textContent?.includes('Xuất PDF'));
    await act(async () => { pdfItem?.click(); });
    await settle();

    expect(container?.textContent).toContain('12 giây');
    expect(container?.textContent).not.toContain('Too many board changes');
  });
});
