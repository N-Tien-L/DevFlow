// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { I18nProvider } from '../../i18n/I18nProvider';
import { ApiError, type CommentReactionsResponse, type CommentReactionSummary } from '../../types/board';
import { CommentReactionsBar } from './CommentReactionsBar';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TASK_1 = '11111111-1111-4111-8111-111111111111';
const TASK_2 = '22222222-2222-4222-8222-222222222222';
const COMMENT_1 = '33333333-3333-4333-8333-333333333333';

describe('CommentReactionsBar', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let requestMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    requestMock = vi.fn();

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'alice@devflow.vn', fullName: 'Alice', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: requestMock as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.restoreAllMocks();
  });

  it('toggles add (POST) and remove (DELETE), prevents double-click abort, and updates cleanly', async () => {
    let resolveAdd: ((value: CommentReactionsResponse) => void) | null = null;
    requestMock.mockImplementationOnce((_path: string, init?: RequestInit) => {
      expect(init?.method).toBe('POST');
      expect(init?.body).toBe(JSON.stringify({ emoji: 'THUMBS_UP' }));
      return new Promise<CommentReactionsResponse>((resolve) => {
        resolveAdd = resolve;
      });
    });

    const onUpdated = vi.fn();
    await act(async () => {
      root?.render(
        <StrictMode>
          <I18nProvider initialLocale="vi">
            <CommentReactionsBar
              taskId={TASK_1}
              commentId={COMMENT_1}
              reactions={[]}
              onUpdated={onUpdated}
            />
          </I18nProvider>
        </StrictMode>,
      );
    });

    const thumbsUpBtn = container?.querySelector(`[data-testid="reaction-chip-${COMMENT_1}-THUMBS_UP"]`) as HTMLButtonElement;
    const heartBtn = container?.querySelector(`[data-testid="reaction-chip-${COMMENT_1}-HEART"]`) as HTMLButtonElement;
    expect(thumbsUpBtn).not.toBeNull();
    expect(heartBtn).not.toBeNull();
    expect(thumbsUpBtn.getAttribute('aria-pressed')).toBe('false');

    // Double-click or clicking another emoji on the same comment while in flight is blocked without aborting!
    await act(async () => {
      thumbsUpBtn.click();
      thumbsUpBtn.click();
      heartBtn.click();
    });
    expect(requestMock).toHaveBeenCalledTimes(1);
    const signal = (requestMock.mock.calls[0]?.[1] as RequestInit | undefined)?.signal;
    expect(signal?.aborted).toBe(false);

    const addedSummary: CommentReactionSummary[] = [{ emoji: 'THUMBS_UP', count: 1, reactedByMe: true }];
    await act(async () => {
      resolveAdd?.({ taskId: TASK_1, commentId: COMMENT_1, reactions: addedSummary });
    });
    expect(onUpdated).toHaveBeenCalledWith(COMMENT_1, addedSummary);

    // Re-render with updated reactions and click again to DELETE.
    requestMock.mockResolvedValueOnce({
      taskId: TASK_1,
      commentId: COMMENT_1,
      reactions: [],
    });

    await act(async () => {
      root?.render(
        <StrictMode>
          <I18nProvider initialLocale="vi">
            <CommentReactionsBar
              taskId={TASK_1}
              commentId={COMMENT_1}
              reactions={addedSummary}
              onUpdated={onUpdated}
            />
          </I18nProvider>
        </StrictMode>,
      );
    });

    const reactedBtn = container?.querySelector(`[data-testid="reaction-chip-${COMMENT_1}-THUMBS_UP"]`) as HTMLButtonElement;
    expect(reactedBtn.getAttribute('aria-pressed')).toBe('true');
    expect(container?.querySelector(`[data-testid="reaction-count-${COMMENT_1}-THUMBS_UP"]`)?.textContent).toBe('1');

    await act(async () => {
      reactedBtn.click();
    });
    expect(requestMock).toHaveBeenCalledTimes(2);
    expect(requestMock.mock.calls[1]?.[0]).toContain(`/reactions/THUMBS_UP`);
    expect((requestMock.mock.calls[1]?.[1] as RequestInit | undefined)?.method).toBe('DELETE');
    expect(onUpdated).toHaveBeenLastCalledWith(COMMENT_1, []);
  });

  it('discards stale responses after taskId switch and surfaces localized VI/EN errors without leaking backend text', async () => {
    let resolveStale: ((value: CommentReactionsResponse) => void) | null = null;
    requestMock.mockImplementationOnce(() => new Promise<CommentReactionsResponse>((resolve) => {
      resolveStale = resolve;
    }));

    const onUpdated = vi.fn();
    await act(async () => {
      root?.render(
        <I18nProvider initialLocale="en">
          <CommentReactionsBar
            taskId={TASK_1}
            commentId={COMMENT_1}
            reactions={[]}
            onUpdated={onUpdated}
          />
        </I18nProvider>,
      );
    });

    const heartBtn = container?.querySelector(`[data-testid="reaction-chip-${COMMENT_1}-HEART"]`) as HTMLButtonElement;
    await act(async () => {
      heartBtn.click();
    });

    // Switch taskId while request is in flight.
    await act(async () => {
      root?.render(
        <I18nProvider initialLocale="en">
          <CommentReactionsBar
            taskId={TASK_2}
            commentId={COMMENT_1}
            reactions={[]}
            onUpdated={onUpdated}
          />
        </I18nProvider>,
      );
    });

    // Stale response resolves late -> must NOT call onUpdated.
    await act(async () => {
      resolveStale?.({
        taskId: TASK_1,
        commentId: COMMENT_1,
        reactions: [{ emoji: 'HEART', count: 1, reactedByMe: true }],
      });
    });
    expect(onUpdated).not.toHaveBeenCalled();

    // Error handling: 409 TASK_ARCHIVED surfaces clean localized copy (not raw backend detail).
    requestMock.mockRejectedValueOnce(new ApiError('raw internal backend detail', 409, {
      status: 409,
      code: 'TASK_ARCHIVED',
      detail: 'Restore the card before changing it.',
    }));

    const rocketBtn = container?.querySelector(`[data-testid="reaction-chip-${COMMENT_1}-ROCKET"]`) as HTMLButtonElement;
    await act(async () => {
      rocketBtn.click();
    });
    const errorEl = container?.querySelector(`[data-testid="reaction-error-${COMMENT_1}"]`);
    expect(errorEl?.textContent).toBe('Archived tasks or boards cannot be reacted to.');
    expect(errorEl?.textContent).not.toContain('Restore the card');
  });

  it('clears 429 rate-limit cooldown when switching taskId without remounting', async () => {
    const onUpdated = vi.fn();
    requestMock.mockRejectedValueOnce(new ApiError('Too many requests', 429, {
      status: 429,
      code: 'RATE_LIMIT_EXCEEDED',
      retryAfterSeconds: 30,
    }));

    await act(async () => {
      root?.render(
        <I18nProvider initialLocale="en">
          <CommentReactionsBar
            taskId={TASK_1}
            commentId={COMMENT_1}
            reactions={[]}
            onUpdated={onUpdated}
          />
        </I18nProvider>,
      );
    });

    const chipBefore = container?.querySelector(`[data-testid="reaction-chip-${COMMENT_1}-THUMBS_UP"]`) as HTMLButtonElement;
    await act(async () => {
      chipBefore.click();
    });
    expect(chipBefore.disabled).toBe(true);
    expect(container?.querySelector(`[data-testid="reaction-error-${COMMENT_1}"]`)?.textContent).toContain('30s');

    // Switching taskId clears both error and cooldown immediately.
    await act(async () => {
      root?.render(
        <I18nProvider initialLocale="en">
          <CommentReactionsBar
            taskId={TASK_2}
            commentId={COMMENT_1}
            reactions={[]}
            onUpdated={onUpdated}
          />
        </I18nProvider>,
      );
    });

    const chipAfter = container?.querySelector(`[data-testid="reaction-chip-${COMMENT_1}-THUMBS_UP"]`) as HTMLButtonElement;
    expect(chipAfter.disabled).toBe(false);
    expect(container?.querySelector(`[data-testid="reaction-error-${COMMENT_1}"]`)).toBeNull();
  });
});
