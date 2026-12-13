// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type TaskAttachment, type TaskAttachmentListResponse } from '../../types/board';
import { TaskAttachmentsSection, attachmentErrorMessage, formatBytes } from './TaskAttachmentsSection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = (ms = 25) => act(() => new Promise<void>((resolve) => setTimeout(resolve, ms)));

const TASK_ID = '11111111-1111-4111-8111-111111111111';
const ATT_IMAGE: TaskAttachment = {
  id: '22222222-2222-4222-8222-222222222222',
  taskId: TASK_ID,
  filename: 'diagram.png',
  contentType: 'image/png',
  byteSize: 2048,
  uploaderId: 'user-1',
  createdAt: '2026-12-13T04:00:00Z',
  image: true,
};
const ATT_PDF: TaskAttachment = {
  id: '33333333-3333-4333-8333-333333333333',
  taskId: TASK_ID,
  filename: 'spec.pdf',
  contentType: 'application/pdf',
  byteSize: 4096,
  uploaderId: 'user-1',
  createdAt: '2026-12-13T04:05:00Z',
  image: false,
};

describe('TaskAttachmentsSection', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  const originalFetch = globalThis.fetch;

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
    globalThis.fetch = originalFetch;
    vi.restoreAllMocks();
  });

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(async () => 'token'),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    return request;
  }

  it('lists attachments, renders inline preview only for verified images, downloads, and deletes', async () => {
    const listResponse: TaskAttachmentListResponse = {
      items: [ATT_IMAGE, ATT_PDF],
      workspaceUsedBytes: 6144,
      workspaceQuotaBytes: 10 * 1024 * 1024,
      maxFileBytes: 10 * 1024 * 1024,
      maxAttachmentsPerTask: 20,
    };
    const request = mockAuth(async (path, init) => {
      if (path === `/api/v1/tasks/${TASK_ID}/attachments` && (!init?.method || init.method === 'GET')) {
        return listResponse;
      }
      if (path === `/api/v1/attachments/${ATT_IMAGE.id}/download?disposition=inline`) {
        return {
          attachmentId: ATT_IMAGE.id,
          downloadUrl: 'http://localhost:9000/devflow-attachments/img-inline?X-Amz-Signature=ok',
          expiresAt: '2026-12-13T04:10:00Z',
          contentType: 'image/png',
          filename: 'diagram.png',
          byteSize: 2048,
        };
      }
      if (path === `/api/v1/attachments/${ATT_PDF.id}/download?disposition=attachment`) {
        return {
          attachmentId: ATT_PDF.id,
          downloadUrl: 'http://localhost:9000/devflow-attachments/spec.pdf?X-Amz-Signature=ok',
          expiresAt: '2026-12-13T04:10:00Z',
          contentType: 'application/pdf',
          filename: 'spec.pdf',
          byteSize: 4096,
        };
      }
      if (path === `/api/v1/attachments/${ATT_PDF.id}` && init?.method === 'DELETE') {
        return undefined;
      }
      throw new Error(`Unexpected path ${path}`);
    });

    const onCountChanged = vi.fn();
    await act(async () => {
      root?.render(
        <TaskAttachmentsSection taskId={TASK_ID} canEdit onCountChanged={onCountChanged} />,
      );
    });
    await settle();
    await settle();

    expect(container?.textContent).toContain('diagram.png');
    expect(container?.textContent).toContain('spec.pdf');
    expect(container?.querySelector('[data-testid="workspace-quota-usage"]')?.textContent)
      .toContain('6.0 KB / 10.0 MB');
    expect(onCountChanged).toHaveBeenCalledWith(2);

    // Inline preview image rendered ONLY for verified raster image
    const previewImages = container?.querySelectorAll('img');
    expect(previewImages).toHaveLength(1);
    expect(previewImages?.[0]?.getAttribute('src')).toContain('img-inline');

    // Click thumbnail opens expanded image preview
    const previewButton = container?.querySelector<HTMLButtonElement>('button[aria-label="Xem trước ảnh diagram.png"]');
    await act(async () => {
      previewButton?.click();
    });
    expect(container?.querySelector('[data-testid="attachment-image-preview"]')).not.toBeNull();

    // Download triggers presigned GET endpoint
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const downloadPdfBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Tải xuống spec.pdf"]');
    await act(async () => {
      downloadPdfBtn?.click();
    });
    await settle();
    expect(clickSpy).toHaveBeenCalledTimes(1);
    expect(request).toHaveBeenCalledWith(`/api/v1/attachments/${ATT_PDF.id}/download?disposition=attachment`, {
      signal: expect.any(AbortSignal),
    });

    // Delete with confirmation removes attachment and updates count
    const deletePdfBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa spec.pdf"]');
    await act(async () => {
      deletePdfBtn?.click();
    });
    const confirmBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent === 'Xác nhận');
    await act(async () => {
      confirmBtn?.click();
    });
    await settle();
    expect(container?.textContent).not.toContain('spec.pdf');
    expect(onCountChanged).toHaveBeenLastCalledWith(1);
  });

  it('uploads file via presign -> direct PUT -> confirm and renders ProblemDetail quota/type errors', async () => {
    const fetchMock = vi.fn(async () => new Response(null, { status: 200 }));
    globalThis.fetch = fetchMock as unknown as typeof fetch;

    let failPresignWith: ApiError | null = null;
    mockAuth(async (path, init) => {
      if (path === `/api/v1/tasks/${TASK_ID}/attachments` && (!init?.method || init.method === 'GET')) {
        return {
          items: [],
          workspaceUsedBytes: 0,
          workspaceQuotaBytes: 1024 * 1024,
          maxFileBytes: 1024 * 1024,
          maxAttachmentsPerTask: 20,
        };
      }
      if (path === `/api/v1/tasks/${TASK_ID}/attachments/presign` && init?.method === 'POST') {
        if (failPresignWith) throw failPresignWith;
        return {
          attachmentId: ATT_IMAGE.id,
          uploadUrl: 'http://localhost:9000/devflow-attachments/put-url?sig=1',
          expiresAt: '2026-12-13T04:10:00Z',
          requiredHeaders: { 'Content-Type': 'image/png' },
          sanitizedFilename: 'diagram.png',
          contentType: 'image/png',
          byteSize: 16,
        };
      }
      if (path === `/api/v1/tasks/${TASK_ID}/attachments` && init?.method === 'POST') {
        return { ...ATT_IMAGE, byteSize: 16 };
      }
      if (path.includes('/download?disposition=inline')) {
        return {
          attachmentId: ATT_IMAGE.id,
          downloadUrl: 'http://localhost:9000/devflow-attachments/preview',
          expiresAt: '2026-12-13T04:10:00Z',
          contentType: 'image/png',
          filename: 'diagram.png',
          byteSize: 16,
        };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskAttachmentsSection taskId={TASK_ID} canEdit />);
    });
    await settle();

    const fileInput = container?.querySelector<HTMLInputElement>('input[type="file"]');
    expect(fileInput).not.toBeNull();
    expect(fileInput?.tabIndex).toBe(-1);
    const pngFile = new File([new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4, 5, 6, 7, 8])],
      'diagram.png', { type: 'image/png' });
    Object.defineProperty(fileInput, 'files', { value: [pngFile], configurable: true });
    await act(async () => {
      fileInput?.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();
    await settle();

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [putUrl, putInit] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(putUrl).toContain('put-url');
    expect(putInit.method).toBe('PUT');
    expect((putInit.headers as Record<string, string>)['Content-Type']).toBe('image/png');
    expect((putInit.headers as Record<string, string>).Authorization).toBeUndefined();
    expect(container?.textContent).toContain('diagram.png');

    // Quota exceeded ProblemDetail shows clear user-facing error
    failPresignWith = new ApiError('Quota exceeded', 409, {
      status: 409,
      code: 'WORKSPACE_STORAGE_QUOTA_EXCEEDED',
      detail: 'Workspace storage quota exceeded',
    });
    const anotherFile = new File(['hello'], 'notes.txt', { type: 'text/plain' });
    Object.defineProperty(fileInput, 'files', { value: [anotherFile], configurable: true });
    await act(async () => {
      fileInput?.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();
    expect(container?.querySelector('[data-testid="attachment-error"]')?.textContent)
      .toContain('Workspace đã hết dung lượng lưu trữ');
  });

  it('hides upload and delete controls when read-only (canEdit=false)', async () => {
    mockAuth(async (path) => {
      if (path === `/api/v1/tasks/${TASK_ID}/attachments`) {
        return {
          items: [ATT_PDF],
          workspaceUsedBytes: 4096,
          workspaceQuotaBytes: 1024 * 1024,
          maxFileBytes: 1024 * 1024,
          maxAttachmentsPerTask: 20,
        };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskAttachmentsSection taskId={TASK_ID} canEdit={false} />);
    });
    await settle();

    expect(container?.querySelector('input[type="file"]')).toBeNull();
    expect(container?.querySelector('button[aria-label^="Xóa "]')).toBeNull();
    expect(container?.querySelector('button[aria-label="Tải xuống spec.pdf"]')).not.toBeNull();
  });

  it('maps ProblemDetail error codes and formats byte sizes cleanly', () => {
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(2048)).toBe('2.0 KB');
    expect(formatBytes(5 * 1024 * 1024)).toBe('5.0 MB');

    expect(attachmentErrorMessage(new ApiError('x', 400, { code: 'EXECUTABLE_FILE_REJECTED' })))
      .toContain('Tệp thực thi');
    expect(attachmentErrorMessage(new ApiError('x', 400, { code: 'MIME_TYPE_MISMATCH' })))
      .toContain('không khớp');
    expect(attachmentErrorMessage(new ApiError('x', 413, { code: 'FILE_TOO_LARGE' }), 10 * 1024 * 1024))
      .toContain('10.0 MB');
    expect(attachmentErrorMessage(new ApiError('x', 429, { code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 12 })))
      .toContain('12 giây');
    expect(attachmentErrorMessage(new ApiError('x', 503, { code: 'STORAGE_UNAVAILABLE' })))
      .toContain('tạm thời không khả dụng');
    expect(attachmentErrorMessage(new ApiError('x', 400, { code: 'INVALID_FILENAME' })))
      .toContain('Tên tệp không hợp lệ');
    expect(attachmentErrorMessage(new ApiError('x', 409, { code: 'BOARD_BUSY' })))
      .toContain('Bảng đang được cập nhật');
    expect(attachmentErrorMessage(new ApiError('x', 409, { code: 'UPLOAD_CONFLICT' })))
      .toContain('đã thay đổi');
  });

  it('fetches inline previews for 3 image attachments exactly once each without abort/refetch storm', async () => {
    const images: TaskAttachment[] = [
      { ...ATT_IMAGE, id: 'img-1', filename: 'one.png' },
      { ...ATT_IMAGE, id: 'img-2', filename: 'two.png' },
      { ...ATT_IMAGE, id: 'img-3', filename: 'three.png' },
    ];
    let inlineCalls = 0;
    const inlineSignals: AbortSignal[] = [];

    mockAuth(async (path, init) => {
      if (path === `/api/v1/tasks/${TASK_ID}/attachments` && (!init?.method || init.method === 'GET')) {
        return {
          items: images,
          workspaceUsedBytes: 6144,
          workspaceQuotaBytes: 1024 * 1024,
          maxFileBytes: 1024 * 1024,
          maxAttachmentsPerTask: 20,
        };
      }
      if (path.endsWith('/download?disposition=inline')) {
        inlineCalls += 1;
        if (init?.signal) inlineSignals.push(init.signal);
        const id = path.split('/')[4];
        const delayMs = id === 'img-1' ? 5 : id === 'img-2' ? 20 : 35;
        await new Promise((resolve) => setTimeout(resolve, delayMs));
        return {
          attachmentId: id,
          downloadUrl: `http://localhost:9000/devflow-attachments/${id}?sig=ok`,
          expiresAt: '2026-12-13T04:10:00Z',
          contentType: 'image/png',
          filename: `${id}.png`,
          byteSize: 2048,
        };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskAttachmentsSection taskId={TASK_ID} canEdit />);
    });
    await settle(90);

    expect(inlineCalls).toBe(3);
    expect(inlineSignals.every((signal) => !signal.aborted)).toBe(true);
    expect(container?.querySelectorAll('img')).toHaveLength(3);
  });

  it('clears expandedImage when that attachment is deleted and resets state + aborts in-flight download on task switch', async () => {
    const TASK_ID_2 = '99999999-9999-4999-8999-999999999999';
    const ATT_IMAGE_2: TaskAttachment = {
      ...ATT_IMAGE,
      id: '44444444-4444-4444-8444-444444444444',
      filename: 'second.png',
    };

    let resolveSlowDownload: ((value: unknown) => void) | null = null;
    let downloadSignal: AbortSignal | undefined;

    mockAuth(async (path, init) => {
      if (path === `/api/v1/tasks/${TASK_ID}/attachments` && (!init?.method || init.method === 'GET')) {
        return {
          items: [ATT_IMAGE, ATT_IMAGE_2],
          workspaceUsedBytes: 4096,
          workspaceQuotaBytes: 1024 * 1024,
          maxFileBytes: 1024 * 1024,
          maxAttachmentsPerTask: 20,
        };
      }
      if (path === `/api/v1/tasks/${TASK_ID_2}/attachments` && (!init?.method || init.method === 'GET')) {
        return {
          items: [],
          workspaceUsedBytes: 4096,
          workspaceQuotaBytes: 1024 * 1024,
          maxFileBytes: 1024 * 1024,
          maxAttachmentsPerTask: 20,
        };
      }
      if (path.endsWith('/download?disposition=inline')) {
        const id = path.split('/')[4];
        return {
          attachmentId: id,
          downloadUrl: `http://localhost:9000/devflow-attachments/${id}?inline=1`,
          expiresAt: '2026-12-13T04:10:00Z',
          contentType: 'image/png',
          filename: `${id}.png`,
          byteSize: 2048,
        };
      }
      if (path === `/api/v1/attachments/${ATT_IMAGE.id}` && init?.method === 'DELETE') {
        return undefined;
      }
      if (path === `/api/v1/attachments/${ATT_IMAGE_2.id}/download?disposition=attachment`) {
        downloadSignal = init?.signal ?? undefined;
        return new Promise((resolve) => {
          resolveSlowDownload = resolve;
        });
      }
      throw new Error(`Unexpected path ${path}`);
    });

    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);

    await act(async () => {
      root?.render(<TaskAttachmentsSection taskId={TASK_ID} canEdit />);
    });
    await settle();
    await settle();

    // Open expanded preview for ATT_IMAGE, then delete ATT_IMAGE -> preview must clear
    const openBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xem trước ảnh diagram.png"]');
    await act(async () => {
      openBtn?.click();
    });
    expect(container?.querySelector('[data-testid="attachment-image-preview"]')).not.toBeNull();

    const deleteBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa diagram.png"]');
    await act(async () => {
      deleteBtn?.click();
    });
    const confirmBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent === 'Xác nhận');
    await act(async () => {
      confirmBtn?.click();
    });
    await settle();
    expect(container?.querySelector('[data-testid="attachment-image-preview"]')).toBeNull();

    // Open preview + confirm delete + start slow download for ATT_IMAGE_2, then switch taskId
    const openSecondBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xem trước ảnh second.png"]');
    await act(async () => {
      openSecondBtn?.click();
    });
    expect(container?.querySelector('[data-testid="attachment-image-preview"]')).not.toBeNull();

    const downloadSecondBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Tải xuống second.png"]');
    await act(async () => {
      downloadSecondBtn?.click();
    });
    expect(downloadSignal).toBeDefined();
    expect(downloadSignal?.aborted).toBe(false);

    // Switch to TASK_ID_2 before slow download resolves
    await act(async () => {
      root?.render(<TaskAttachmentsSection taskId={TASK_ID_2} canEdit />);
    });
    await settle();

    expect(downloadSignal?.aborted).toBe(true);
    expect(container?.querySelector('[data-testid="attachment-image-preview"]')).toBeNull();
    expect(container?.querySelector('[data-testid="attachment-error"]')).toBeNull();

    // Resolve stale download promise after task switch -> must NOT trigger anchor click
    await act(async () => {
      resolveSlowDownload?.({
        attachmentId: ATT_IMAGE_2.id,
        downloadUrl: 'http://localhost:9000/devflow-attachments/stale.png',
        expiresAt: '2026-12-13T04:10:00Z',
        contentType: 'image/png',
        filename: 'second.png',
        byteSize: 2048,
      });
    });
    await settle();
    expect(clickSpy).not.toHaveBeenCalled();
  });

  it('ignores stale in-flight delete completion after switching taskId', async () => {
    const TASK_ID_2 = '88888888-8888-4888-8888-888888888888';
    const ATT_TASK_2: TaskAttachment = {
      ...ATT_PDF,
      id: '77777777-7777-4777-8777-777777777777',
      taskId: TASK_ID_2,
      filename: 'task2-spec.pdf',
      byteSize: 1024,
    };

    let resolveStaleDelete: (() => void) | null = null;
    mockAuth(async (path, init) => {
      if (path === `/api/v1/tasks/${TASK_ID}/attachments` && (!init?.method || init.method === 'GET')) {
        return {
          items: [ATT_PDF],
          workspaceUsedBytes: 5120,
          workspaceQuotaBytes: 1024 * 1024,
          maxFileBytes: 1024 * 1024,
          maxAttachmentsPerTask: 20,
        };
      }
      if (path === `/api/v1/tasks/${TASK_ID_2}/attachments` && (!init?.method || init.method === 'GET')) {
        return {
          items: [ATT_TASK_2],
          workspaceUsedBytes: 5120,
          workspaceQuotaBytes: 1024 * 1024,
          maxFileBytes: 1024 * 1024,
          maxAttachmentsPerTask: 20,
        };
      }
      if (path === `/api/v1/attachments/${ATT_PDF.id}` && init?.method === 'DELETE') {
        return new Promise<void>((resolve) => {
          resolveStaleDelete = resolve;
        });
      }
      throw new Error(`Unexpected path ${path}`);
    });

    const onCountChanged = vi.fn();
    await act(async () => {
      root?.render(<TaskAttachmentsSection taskId={TASK_ID} canEdit onCountChanged={onCountChanged} />);
    });
    await settle();

    // Start delete on TASK_ID while keeping the DELETE request in flight
    const deleteBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa spec.pdf"]');
    await act(async () => {
      deleteBtn?.click();
    });
    const confirmBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent === 'Xác nhận');
    await act(async () => {
      confirmBtn?.click();
    });
    expect(resolveStaleDelete).not.toBeNull();

    // Switch to TASK_ID_2 before TASK_ID delete resolves
    await act(async () => {
      root?.render(<TaskAttachmentsSection taskId={TASK_ID_2} canEdit onCountChanged={onCountChanged} />);
    });
    await settle();
    expect(container?.textContent).toContain('task2-spec.pdf');
    expect(container?.querySelector('[data-testid="workspace-quota-usage"]')?.textContent)
      .toContain('5.0 KB / 1.0 MB');
    const callsBeforeResolve = onCountChanged.mock.calls.length;

    // Resolve the stale delete from TASK_ID -> TASK_ID_2 UI and quota must remain untouched
    await act(async () => {
      resolveStaleDelete?.();
    });
    await settle();

    expect(container?.textContent).toContain('task2-spec.pdf');
    expect(container?.querySelector('[data-testid="workspace-quota-usage"]')?.textContent)
      .toContain('5.0 KB / 1.0 MB');
    expect(onCountChanged.mock.calls.length).toBe(callsBeforeResolve);
    expect(container?.querySelector('[data-testid="attachment-error"]')).toBeNull();
  });
});
