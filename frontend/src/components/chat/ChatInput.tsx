import { forwardRef, useEffect, useRef, useState, type KeyboardEvent } from 'react';
import clsx from 'clsx';
import { useI18n } from '../../i18n/I18nProvider';
import { CHAT_MAX_MESSAGE_LENGTH } from '../../types/chat';
import { ASK_FIELD_CLASS, ASK_SEND_CLASS } from '../ask/askShared';
import { SendIcon, XIcon } from '../common/Icons';

interface ChatInputProps {
  onSend: (message: string) => void;
  onCancel: () => void;
  streaming: boolean;
  /** Sending is not possible right now (still connecting, no workspace); typing stays possible. */
  disabled: boolean;
  disabledReason?: string;
  /** The same look as the question box of the project, with this placeholder. */
  askPlaceholder?: string;
}

export const ChatInput = forwardRef<HTMLTextAreaElement, ChatInputProps>(function ChatInput(
  { onSend, onCancel, streaming, disabled, disabledReason, askPlaceholder },
  ref,
) {
  const { t } = useI18n();
  const [text, setText] = useState('');
  const localRef = useRef<HTMLTextAreaElement | null>(null);
  const trimmed = text.trim();
  const overLimit = text.length > CHAT_MAX_MESSAGE_LENGTH;
  const asAsk = askPlaceholder !== undefined;
  const hint = disabled && disabledReason ? disabledReason : asAsk ? '' : t('chat.enterHint');
  const canSubmit = Boolean(trimmed) && !overLimit && !streaming && !disabled;

  useEffect(() => {
    const element = localRef.current;
    if (!element) return;
    element.style.height = 'auto';
    element.style.height = `${Math.min(element.scrollHeight + 2, 128)}px`;
  }, [text]);

  const submit = () => {
    if (!canSubmit) return;
    onSend(trimmed);
    setText('');
  };

  const handleKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      submit();
    }
  };

  return (
    <div className={clsx(
      'border-t border-[var(--df-border)] bg-[var(--df-surface)] pt-3',
      asAsk ? 'px-3.5 pb-[max(0.875rem,env(safe-area-inset-bottom))]' : 'px-3 pb-[max(0.75rem,env(safe-area-inset-bottom))]',
    )}>
      <label className="sr-only" htmlFor="devflow-chat-input">
        {t('chat.inputLabel')}
      </label>
      <div className="flex items-end gap-2">
        <textarea
          id="devflow-chat-input"
          ref={(element) => {
            localRef.current = element;
            if (typeof ref === 'function') ref(element);
            else if (ref) ref.current = element;
          }}
          value={text}
          rows={1}
          onChange={(event) => setText(event.target.value)}
          onKeyDown={handleKeyDown}
          aria-describedby="devflow-chat-input-hint"
          aria-invalid={overLimit || undefined}
          placeholder={streaming ? t('chat.answering') : askPlaceholder ?? t('chat.placeholder')}
          className={asAsk ? ASK_FIELD_CLASS : 'min-h-10 min-w-0 flex-1 resize-none rounded-xl border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 placeholder:text-[var(--df-ink-muted)] focus:border-indigo-500 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500/30'}
        />
        {streaming ? (
          <button
            type="button"
            onClick={onCancel}
            aria-label={t('chat.stop')}
            className={clsx(asAsk ? 'size-11' : 'size-10', 'grid shrink-0 place-items-center rounded-xl border border-rose-200 bg-rose-50 text-rose-700 transition hover:bg-rose-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500')}
          >
            <XIcon className="size-4" />
          </button>
        ) : asAsk ? (
          <button type="button" onClick={submit} disabled={disabled || overLimit} className={ASK_SEND_CLASS}>{t('ask.send')}</button>
        ) : (
          <button
            type="button"
            onClick={submit}
            disabled={!canSubmit}
            aria-label={t('chat.send')}
            className="grid size-10 shrink-0 place-items-center rounded-xl bg-indigo-600 text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:bg-slate-200 disabled:text-slate-400"
          >
            <SendIcon className="size-4" />
          </button>
        )}
      </div>
      <p id="devflow-chat-input-hint" className={clsx('mt-1.5 flex justify-between gap-2 text-[11px] text-slate-500', !hint && !overLimit && 'hidden')}>
        <span className="min-w-0">{hint}</span>
        <span className={clsx('shrink-0 tabular-nums', overLimit && 'font-semibold text-rose-600')}>
          {text.length}/{CHAT_MAX_MESSAGE_LENGTH}
        </span>
      </p>
    </div>
  );
});
