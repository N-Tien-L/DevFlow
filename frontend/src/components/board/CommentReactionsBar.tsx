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
  const [busyEmojis, setBusyEmojis] = useState<ReadonlySet<CommentReactionEmoji>>(() => new Set());
  const [error, setError] = useState<string | null>(null);

  const mountedRef = useRef(true);
  const targetKey = `${taskId}:${commentId}`;
  const activeTargetRef = useRef(targetKey);
  activeTargetRef.current = targetKey;
  const busyEmojisRef = useRef<Set<CommentReactionEmoji>>(new Set());
  const controllersRef = useRef<Set<AbortController>>(new Set());

  useEffect(() => {
    mountedRef.current = true;
    const controllers = controllersRef.current;
    const busySet = busyEmojisRef.current;
    return () => {
      mountedRef.current = false;
      for (const controller of controllers) {
        controller.abort();
      }
      controllers.clear();
      busySet.clear();
    };
  }, []);

  useEffect(() => {
    for (const controller of controllersRef.current) {
      controller.abort();
    }
    controllersRef.current.clear();
    busyEmojisRef.current.clear();
    setBusyEmojis(new Set());
    setError(null);
  }, [targetKey]);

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
    if (disabled || cooldown.active || busyEmojisRef.current.has(emoji)) {
      return;
    }
    const requestTarget = activeTargetRef.current;
    const currentlyReacted = Boolean(byEmoji.get(emoji)?.reactedByMe);
    busyEmojisRef.current.add(emoji);
    setBusyEmojis(new Set(busyEmojisRef.current));
    setError(null);

    const controller = new AbortController();
    controllersRef.current.add(controller);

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
      controllersRef.current.delete(controller);
      busyEmojisRef.current.delete(emoji);
      if (mountedRef.current && activeTargetRef.current === requestTarget) {
        setBusyEmojis(new Set(busyEmojisRef.current));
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
          const isBusy = busyEmojis.has(option.emoji);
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
              disabled={disabled || cooldown.active || isBusy}
              onClick={() => void handleToggle(option.emoji)}
              className={clsx(
                'inline-flex min-h-7 items-center gap-1 rounded-full border px-2 py-0.5 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-55',
                reacted
                  ? 'border-indigo-300 bg-indigo-50 text-indigo-800 hover:bg-indigo-100/80'
                  : count > 0
                    ? 'border-slate-200 bg-white text-slate-700 hover:border-slate-300 hover:bg-slate-50'
                    : 'border-transparent bg-slate-100/70 text-slate-500 hover:border-slate-200 hover:bg-white hover:text-slate-800',
              )}
            >
              <span aria-hidden="true">{option.glyph}</span>
              {count > 0 && (
                <span className="tabular-nums text-[11px]" data-testid={`reaction-count-${commentId}-${option.emoji}`}>
                  {count}
                </span>
              )}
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
