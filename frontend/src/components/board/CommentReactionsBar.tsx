import { useEffect, useMemo, useRef, useState } from 'react';
import clsx from 'clsx';
import { addCommentReaction, removeCommentReaction } from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useCountdown } from '../../hooks/useCountdown';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import {
  ApiError,
  type CommentReactionEmoji,
  type CommentReactionSummary,
} from '../../types/board';

export const COMMENT_REACTION_OPTIONS: readonly {
  emoji: CommentReactionEmoji;
  glyph: string;
  labelKey: MessageKey;
}[] = [
  { emoji: 'THUMBS_UP', glyph: '👍', labelKey: 'reactions.emoji.THUMBS_UP' },
  { emoji: 'HEART', glyph: '❤️', labelKey: 'reactions.emoji.HEART' },
  { emoji: 'LAUGH', glyph: '😂', labelKey: 'reactions.emoji.LAUGH' },
  { emoji: 'HOORAY', glyph: '🎉', labelKey: 'reactions.emoji.HOORAY' },
  { emoji: 'ROCKET', glyph: '🚀', labelKey: 'reactions.emoji.ROCKET' },
  { emoji: 'EYES', glyph: '👀', labelKey: 'reactions.emoji.EYES' },
];

interface CommentReactionsBarProps {
  taskId: string;
  commentId: string;
  reactions: readonly CommentReactionSummary[];
  disabled?: boolean;
  onUpdated(commentId: string, nextReactions: CommentReactionSummary[]): void;
}

export function CommentReactionsBar({
  taskId,
  commentId,
  reactions,
  disabled = false,
  onUpdated,
}: CommentReactionsBarProps) {
  const { request } = useAuth();
  const { t } = useI18n();
  const cooldown = useCountdown();
  const { start: startCooldown } = cooldown;
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const mountedRef = useRef(true);
  const targetKey = `${taskId}:${commentId}`;
  const activeTargetRef = useRef(targetKey);
  activeTargetRef.current = targetKey;
  const busyRef = useRef(false);
  const controllerRef = useRef<AbortController | null>(null);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      controllerRef.current?.abort();
      controllerRef.current = null;
      busyRef.current = false;
    };
  }, []);

  useEffect(() => {
    controllerRef.current?.abort();
    controllerRef.current = null;
    busyRef.current = false;
    setBusy(false);
    setError(null);
    startCooldown(0);
  }, [targetKey, startCooldown]);

  const byEmoji = useMemo(() => {
    const map = new Map<CommentReactionEmoji, CommentReactionSummary>();
    for (const item of reactions) {
      if (item.count > 0) {
        map.set(item.emoji, item);
      }
    }
    return map;
  }, [reactions]);

  const formatReactionError = (reason: unknown): string => {
    const code = problemCode(reason);
    if (code === 'TASK_ARCHIVED' || code === 'BOARD_ARCHIVED') {
      return t('reactions.error.archived');
    }
    if (code === 'RATE_LIMIT_EXCEEDED' || (reason instanceof ApiError && reason.status === 429)) {
      const seconds = retryAfterSeconds(reason) ?? 5;
      cooldown.start(seconds);
      return t('reactions.error.rateLimited', { seconds });
    }
    if (reason instanceof ApiError && reason.status === 404) {
      return t('reactions.error.notFound');
    }
    if (reason instanceof ApiError && reason.status === 401) {
      return t('reactions.error.unauthorized');
    }
    return t('reactions.error.generic');
  };

  const handleToggle = async (emoji: CommentReactionEmoji) => {
    if (disabled || cooldown.active || busyRef.current) {
      return;
    }
    const requestTarget = activeTargetRef.current;
    const currentlyReacted = Boolean(byEmoji.get(emoji)?.reactedByMe);
    busyRef.current = true;
    setBusy(true);
    setError(null);

    const controller = new AbortController();
    controllerRef.current = controller;

    try {
      const response = currentlyReacted
        ? await removeCommentReaction(request, taskId, commentId, emoji, controller.signal)
        : await addCommentReaction(request, taskId, commentId, emoji, controller.signal);
      if (controller.signal.aborted || !mountedRef.current || activeTargetRef.current !== requestTarget) {
        return;
      }
      onUpdated(commentId, response.reactions);
    } catch (reason) {
      if (controller.signal.aborted || !mountedRef.current || activeTargetRef.current !== requestTarget) {
        return;
      }
      setError(formatReactionError(reason));
    } finally {
      if (controllerRef.current === controller) {
        controllerRef.current = null;
        busyRef.current = false;
        if (mountedRef.current && activeTargetRef.current === requestTarget) {
          setBusy(false);
        }
      }
    }
  };

  return (
    <div className="mt-2" data-testid={`comment-reactions-${commentId}`}>
      <div
        role="group"
        aria-label={t('reactions.ariaLabel')}
        className="flex flex-wrap items-center gap-1"
      >
        {COMMENT_REACTION_OPTIONS.map((option) => {
          const summary = byEmoji.get(option.emoji);
          const count = summary?.count ?? 0;
          const reacted = Boolean(summary?.reactedByMe);
          const label = t(option.labelKey);
          const ariaLabel = reacted
            ? t('reactions.removeAria', { label, count })
            : count > 0
              ? t('reactions.toggleCountAria', { label, count })
              : t('reactions.addAria', { label });

          return (
            <button
              key={option.emoji}
              type="button"
              data-testid={`reaction-chip-${commentId}-${option.emoji}`}
              aria-pressed={reacted}
              aria-label={ariaLabel}
              title={label}
              disabled={disabled || cooldown.active || busy}
              onClick={() => void handleToggle(option.emoji)}
              className={clsx(
                'inline-flex min-h-6 items-center gap-1 rounded-full border px-2 text-xs font-medium transition focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11 pointer-coarse:px-3 disabled:cursor-not-allowed disabled:opacity-55',
                reacted
                  ? 'border-[var(--df-brand)] bg-[var(--df-tint)] text-[var(--df-on-tint)]'
                  : 'border-[var(--df-border)] text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)]',
              )}
            >
              <span aria-hidden="true">{option.glyph}</span>
              <span className="tabular-nums" data-testid={count > 0 ? `reaction-count-${commentId}-${option.emoji}` : undefined}>
                {count}
              </span>
            </button>
          );
        })}
      </div>
      {error && (
        <p className="mt-1 text-[11px] font-medium text-rose-700" role="alert" data-testid={`reaction-error-${commentId}`}>
          {error}
        </p>
      )}
    </div>
  );
}
