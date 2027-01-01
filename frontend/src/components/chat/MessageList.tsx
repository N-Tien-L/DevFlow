import { useEffect, useRef, type ReactNode } from 'react';
import clsx from 'clsx';
import { Link } from 'react-router-dom';
import type { ApiRequest } from '../../api/boardApi';
import type { ColumnResponse } from '../../types/board';
import type { ChatMessage, ProposedTask } from '../../types/chat';
import { useI18n } from '../../i18n/I18nProvider';
import { AlertCircleIcon, RefreshIcon, SparklesIcon } from '../common/Icons';
import type { AssistantAction } from '../../types/ai';
import { AssistantCard } from './AssistantCards';
import { MarkdownRenderer } from './MarkdownRenderer';
import { TaskProposalCard } from './TaskProposalCard';

interface MessageListProps {
  messages: ChatMessage[];
  columns: ColumnResponse[];
  columnsLoading: boolean;
  boardName: string | null;
  request: ApiRequest;
  canSend: boolean;
  onPrompt: (text: string) => void;
  onRetry: (text: string) => void;
  /** Set when the panel is about a task: it takes the place of the sample questions. */
  intro?: ReactNode;
  footer?: ReactNode;
  /** Reviews proposed tasks in the planner instead of the card here. */
  onReview?: (proposals: ProposedTask[]) => void;
  onRetryAction: (action: AssistantAction) => void;
  onDiscard: (messageId: string) => void;
  /** Goes on with a checklist for a task that holds only its title. */
  onUseTitle: (messageId: string) => void;
  onAddDescription: () => void;
  onRevise: (messageId: string, instruction: string, draft: string) => void;
}

const SAMPLE_PROMPTS = [
  'chat.sample.open',
  'chat.sample.overdue',
  'chat.sample.split',
] as const;

function AssistantMessage({
  message,
  columns,
  columnsLoading,
  boardName,
  request,
  canRetry,
  onRetry,
  onReview,
  onRetryAction,
  onDiscard,
  onUseTitle,
  onAddDescription,
  onRevise,
}: {
  message: ChatMessage;
  columns: ColumnResponse[];
  columnsLoading: boolean;
  boardName: string | null;
  request: ApiRequest;
  canRetry: boolean;
  onRetry: (text: string) => void;
  onReview?: (proposals: ProposedTask[]) => void;
  onRetryAction: (action: AssistantAction) => void;
  onDiscard: (messageId: string) => void;
  /** Goes on with a checklist for a task that holds only its title. */
  onUseTitle: (messageId: string) => void;
  onAddDescription: () => void;
  onRevise: (messageId: string, instruction: string, draft: string) => void;
}) {
  const { t } = useI18n();
  const streaming = message.status === 'streaming';
  const failed = message.status === 'error';
  return (
    <li className="flex items-start gap-2" aria-busy={streaming}>
      <span className="mt-0.5 grid size-7 shrink-0 place-items-center rounded-lg bg-indigo-600 text-white" aria-hidden="true">
        <SparklesIcon className="size-3.5" />
      </span>
      <div className={clsx('min-w-0', message.card ? 'flex-1' : 'max-w-[88%]')}>
        <p className="sr-only">{t('chat.assistantSays')}</p>
        <div
          className={clsx(
            'rounded-2xl rounded-tl-md border px-3.5 py-2.5 shadow-2xs',
            failed ? 'border-rose-200 bg-rose-50 text-rose-900' : 'border-slate-200/90 bg-white',
          )}
        >
          {failed ? (
            <div className="flex items-start gap-2 text-sm leading-6">
              <AlertCircleIcon className="mt-1 size-4 shrink-0 text-rose-600" />
              <span>{message.content}</span>
            </div>
          ) : message.content ? (
            <MarkdownRenderer content={message.content} />
          ) : streaming ? (
            <span className="flex items-center gap-1 py-2" aria-label={t('chat.composing')}>
              <span className="size-1.5 animate-bounce rounded-full bg-slate-400 [animation-delay:-0.3s]" />
              <span className="size-1.5 animate-bounce rounded-full bg-slate-400 [animation-delay:-0.15s]" />
              <span className="size-1.5 animate-bounce rounded-full bg-slate-400" />
            </span>
          ) : null}

          {message.status === 'cancelled' && (
            <p className="mt-1 text-[11px] font-medium text-slate-500">{t('chat.stopped')}</p>
          )}

          {message.offline && (
            <p className="mt-1 text-[11px] font-medium text-slate-500">
              {t('chat.offlineAnswer')}
            </p>
          )}

          {message.proposals && message.proposals.length > 0 && onReview && (
            <button type="button" onClick={() => onReview(message.proposals!)} className="df-tool df-tool-primary mt-2 !min-h-9 !px-3.5 !text-sm font-semibold">
              {t('planning.review', { count: message.proposals.length })}
            </button>
          )}
          {message.proposals && message.proposals.length > 0 && !onReview && (
            <TaskProposalCard
              proposals={message.proposals}
              columns={columns}
              columnsLoading={columnsLoading}
              boardName={boardName}
              request={request}
            />
          )}

          {message.needsDetail && message.target && (
            <div className="mt-2 flex flex-wrap gap-2">
              <Link to={`/boards/${message.target.projectId}?task=${message.target.taskId}`} onClick={onAddDescription}
                className="df-tool df-tool-primary !min-h-9 !px-3.5 !text-sm font-semibold">
                {t('assistant.addDescription')}
              </Link>
              <button type="button" onClick={() => onUseTitle(message.id)} disabled={!canRetry}
                className="df-tool !min-h-9 !px-3.5 !text-sm font-semibold disabled:opacity-50">
                {t('assistant.useTitle')}
              </button>
            </div>
          )}

          {failed && message.retryAction && (
            <button
              type="button"
              onClick={() => onRetryAction(message.retryAction!)}
              disabled={!canRetry}
              className="mt-2 inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-rose-200 bg-white px-2.5 text-xs font-semibold text-rose-700 transition hover:bg-rose-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-50"
            >
              <RefreshIcon className="size-3.5" />
              <span>{t('common.retry')}</span>
            </button>
          )}

          {failed && message.retryText && (
            <button
              type="button"
              onClick={() => onRetry(message.retryText ?? '')}
              disabled={!canRetry}
              className="mt-2 inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-rose-200 bg-white px-2.5 text-xs font-semibold text-rose-700 transition hover:bg-rose-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-50"
            >
              <RefreshIcon className="size-3.5" />
              <span>{t('common.retry')}</span>
            </button>
          )}
        </div>
        {message.card && message.target && (
          <AssistantCard
            card={message.card}
            target={message.target}
            request={request}
            busy={!canRetry}
            revised={message.revised}
            onDiscard={() => onDiscard(message.id)}
            onRevise={(instruction, draft) => onRevise(message.id, instruction, draft)}
          />
        )}
        <span className="mt-1 block text-[11px] text-[var(--df-ink-muted)]">{message.timestamp}</span>
      </div>
    </li>
  );
}

function UserMessage({ message }: { message: ChatMessage }) {
  const { t } = useI18n();
  return (
    <li className="flex justify-end">
      <div className="flex max-w-[85%] flex-col items-end">
        <p className="sr-only">{t('chat.youSay')}</p>
        <div className="rounded-2xl rounded-tr-md bg-[var(--df-tint)] px-3.5 py-2 text-sm leading-6 text-[var(--df-on-tint)]">
          <p className="whitespace-pre-wrap break-words">{message.content}</p>
        </div>
        <span className="mt-1 text-[11px] text-[var(--df-ink-muted)]">{message.timestamp}</span>
      </div>
    </li>
  );
}

export function MessageList({
  messages,
  columns,
  columnsLoading,
  boardName,
  request,
  canSend,
  onPrompt,
  onRetry,
  onReview,
  intro,
  footer,
  onRetryAction,
  onDiscard,
  onUseTitle,
  onAddDescription,
  onRevise,
}: MessageListProps) {
  const { t } = useI18n();
  const containerRef = useRef<HTMLDivElement>(null);
  const stickToBottomRef = useRef(true);

  useEffect(() => {
    const element = containerRef.current;
    if (element && stickToBottomRef.current) element.scrollTop = element.scrollHeight;
  }, [messages, footer]);

  return (
    <div
      ref={containerRef}
      onScroll={() => {
        const element = containerRef.current;
        if (element) stickToBottomRef.current = element.scrollHeight - element.scrollTop - element.clientHeight < 80;
      }}
      className="devflow-scroll min-h-0 flex-1 overflow-y-auto overscroll-contain bg-[var(--df-canvas)] px-4 py-5 sm:px-5"
    >
      {messages.length === 0 && intro ? null : messages.length === 0 ? (
        <div className="flex flex-col gap-3">
          <div className="pb-4 pt-1 sm:pt-5">
            <p className="text-lg font-bold tracking-tight text-[var(--df-ink)]">{t('chat.emptyTitle')}</p>
            <p className="mt-2 text-sm leading-6 text-[var(--df-ink-secondary)]">
              {t('chat.emptyBody')}
            </p>
          </div>
          <p className="text-[11px] font-semibold text-[var(--df-ink-secondary)]">{t('chat.samplesTitle')}</p>
          <div className="grid gap-2">
            {SAMPLE_PROMPTS.map((key) => t(key)).map((prompt) => (
              <button
                key={prompt}
                type="button"
                onClick={() => onPrompt(prompt)}
                disabled={!canSend}
                className="min-h-11 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2.5 text-left text-[13px] font-semibold text-slate-800 transition hover:border-indigo-300 hover:bg-indigo-50/50 hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-60"
              >
                {prompt}
              </button>
            ))}
          </div>
        </div>
      ) : (
        <div role="log" aria-live="polite" aria-relevant="additions text" aria-label={t('chat.log')}>
          <ol className="space-y-3.5">
            {messages.map((message) =>
              message.role === 'user' ? (
                <UserMessage key={message.id} message={message} />
              ) : (
                <AssistantMessage
                  key={message.id}
                  message={message}
                  columns={columns}
                  columnsLoading={columnsLoading}
                  boardName={boardName}
                  request={request}
                  canRetry={canSend}
                  onRetry={onRetry}
                  onReview={onReview}
                  onRetryAction={onRetryAction}
                  onDiscard={onDiscard}
                  onUseTitle={onUseTitle}
                  onAddDescription={onAddDescription}
                  onRevise={onRevise}
                />
              ),
            )}
          </ol>
        </div>
      )}
      {(intro || footer) && (
        <div className={clsx('space-y-3', messages.length > 0 && 'mt-3.5')}>
          {intro}
          {footer}
        </div>
      )}
    </div>
  );
}
