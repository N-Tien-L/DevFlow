import { InlineCode } from '../common/InlineCode';
import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { reportAnswerOutcome, type AnswerOutcome } from '../../api/aiApi';
import { createTaskChecklistItem, createTaskComment, getBoard, getTaskDetail, type ApiRequest } from '../../api/boardApi';
import { fetchCiTeamFix, fetchTaskCiStatus, saveCiTeamFix } from '../../api/gitciApi';
import { problemCode } from '../../api/problemDetail';
import { useI18n } from '../../i18n/I18nProvider';
import { useAssistantStore } from '../../stores/assistantStore';
import type { AssistantActionResult } from '../../types/ai';
import type { ActionTarget } from '../../types/chat';
import type { CiFix, CiTeamFixState, TaskCiStatus } from '../../types/gitci';
import { copyText } from '../board/aiFixCommand';
import { cardText } from './chatHistory';

const CHECKLIST_TITLE_MAX = 255;
const COMMENT_MAX = 5000;

const primary = 'df-tool df-tool-primary !min-h-9 !px-3.5 !text-sm font-semibold';
const quiet = 'min-h-9 rounded-md px-3 text-sm font-semibold text-[var(--df-ink-muted)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-50 pointer-coarse:min-h-11';
const field = 'df-field w-full !py-2 text-sm';
const note = 'text-xs text-[var(--df-ink-muted)]';
const problem = 'text-sm text-rose-700';

export interface CardProps {
  card: AssistantActionResult;
  target: ActionTarget;
  request: ApiRequest;
  busy: boolean;
  /** The card answers a change that the person asked for, so saving it counts as changed. */
  revised?: boolean;
  onDiscard(): void;
  onRevise(instruction: string, draft: string): void;
}

/** Nothing on a card is stored before the person confirms it. */
export function AssistantCard(props: CardProps) {
  const readOnly = useReadOnly(props.request, props.target);
  if (props.card.kind === 'CHECKLIST') return <ChecklistCard {...props} readOnly={readOnly} />;
  if (props.card.kind === 'FIX') return <FixCard {...props} readOnly={readOnly} />;
  if (props.card.kind === 'COMMENT') return <CommentCard {...props} readOnly={readOnly} />;
  return <TextCard {...props} />;
}

/** `null` while it is not known. When it cannot be read, the server still refuses a write. */
function useReadOnly(request: ApiRequest, target: ActionTarget): boolean | null {
  const [readOnly, setReadOnly] = useState<boolean | null>(null);
  useEffect(() => {
    const controller = new AbortController();
    Promise.all([getTaskDetail(request, target.taskId, controller.signal), getBoard(request, target.projectId, controller.signal)])
      .then(([task, board]) => { if (!controller.signal.aborted) setReadOnly(Boolean(task.archived || board.archived)); })
      .catch(() => { if (!controller.signal.aborted) setReadOnly(false); });
    return () => controller.abort();
  }, [request, target.projectId, target.taskId]);
  return readOnly;
}

function Frame({ title, readOnly, copy, onDiscard, children, actions }: {
  title: string;
  readOnly?: boolean | null;
  copy: string;
  onDiscard?: () => void;
  children: ReactNode;
  actions?: ReactNode;
}) {
  const { t } = useI18n();
  const titleId = useId();
  const [copied, setCopied] = useState(false);
  const [manual, setManual] = useState<string | null>(null);
  const run = async () => {
    setCopied(false);
    setManual(null);
    const result = await copyText(copy);
    if (result.status === 'copied') setCopied(true);
    else setManual(result.text);
  };
  return (
    <section aria-labelledby={titleId} className="mt-2 space-y-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-3.5 text-[var(--df-ink)]">
      <h3 id={titleId} className="text-sm font-bold">{title}</h3>
      {children}
      {readOnly && <p className={note}>{t('assistant.readOnly')}</p>}
      <div className="flex flex-wrap items-center gap-2">
        {actions}
        <button type="button" className={quiet} onClick={() => void run()}>{t('assistant.copy')}</button>
        {onDiscard && <button type="button" className={quiet} onClick={onDiscard}>{t('assistant.discard')}</button>}
      </div>
      {copied && <p role="status" className={note}>{t('assistant.copied')}</p>}
      {manual !== null && (
        <label className="block text-xs text-[var(--df-ink-secondary)]">
          {t('assistant.copyByHand')}
          <textarea readOnly rows={4} value={manual} onFocus={(event) => event.target.select()} className={`${field} mt-1 font-mono text-xs`} />
        </label>
      )}
    </section>
  );
}

function ChecklistCard({ card, target, request, busy, revised, onDiscard, onRevise, readOnly }: CardProps & { readOnly: boolean | null }) {
  const { t } = useI18n();
  const [items, setItems] = useState(() => (card.items ?? []).map((text) => ({ text, checked: true, saved: false })));
  const [saving, setSaving] = useState(false);
  const [failed, setFailed] = useState(false);
  const [revising, setRevising] = useState(false);
  const [instruction, setInstruction] = useState('');
  const pending = items.filter((item) => item.checked && !item.saved && item.text.trim());
  const saved = items.filter((item) => item.saved);

  const change = (index: number, patch: Partial<{ text: string; checked: boolean; saved: boolean }>) =>
    setItems((previous) => previous.map((item, at) => (at === index ? { ...item, ...patch } : item)));

  // A report is only a figure for the team, so its failure is nobody's concern.
  const report = (outcome: AnswerOutcome) => {
    if (card.answerId) void reportAnswerOutcome(request, target.workspaceId, card.answerId, outcome).catch(() => {});
  };

  const save = async () => {
    if (saving || readOnly !== false) return;
    setSaving(true);
    setFailed(false);
    try {
      // One after the other keeps the order, and a failure leaves the rest for a retry.
      for (const [index, item] of items.entries()) {
        if (!item.checked || item.saved || !item.text.trim()) continue;
        await createTaskChecklistItem(request, target.taskId, item.text);
        change(index, { saved: true });
      }
      const asProposed = !revised && items.every((item, index) => item.checked && item.text === card.items?.[index]);
      report(asProposed ? 'ACCEPTED' : 'CHANGED');
    } catch {
      setFailed(true);
    } finally {
      setSaving(false);
    }
  };

  const draft = items.filter((item) => item.checked).map((item) => item.text).join('\n');
  return (
    <Frame title={t('assistant.checklistTitle')} readOnly={readOnly} copy={draft}
      onDiscard={saved.length ? undefined : () => { report('REJECTED'); onDiscard(); }}
      actions={(
        <>
          {(pending.length > 0 || saved.length === 0) && (
            <button type="button" className={primary} disabled={saving || readOnly !== false || pending.length === 0} onClick={() => void save()}>
              {t('assistant.saveItems', { count: pending.length, key: target.taskKey })}
            </button>
          )}
          <button type="button" className={quiet} aria-expanded={revising} disabled={busy || saving} onClick={() => setRevising((value) => !value)}>
            {t('assistant.revise')}
          </button>
        </>
      )}>
      <ul className="space-y-1">
        {items.map((item, index) => (
          <li key={index} className="flex items-center gap-2">
            <input type="checkbox" className="size-4 shrink-0 accent-[var(--df-brand)]" checked={item.checked} disabled={item.saved || saving}
              aria-label={t('assistant.includeItem', { number: index + 1 })} onChange={(event) => change(index, { checked: event.target.checked })} />
            {/* A long item wraps instead of being cut off on a narrow screen. */}
            <textarea rows={Math.max(1, Math.ceil(item.text.length / 34))} value={item.text} maxLength={CHECKLIST_TITLE_MAX}
              disabled={item.saved || saving} aria-label={t('assistant.itemLabel', { number: index + 1 })}
              onChange={(event) => change(index, { text: event.target.value.replace(/\n/g, ' ') })}
              className="min-w-0 flex-1 resize-none rounded-md border border-transparent bg-transparent px-1.5 py-1 text-sm leading-6 [field-sizing:content] hover:border-[var(--df-border)] focus:border-[var(--df-brand)] focus:outline-none pointer-coarse:min-h-11" />
          </li>
        ))}
      </ul>
      {revising && (
        <div className="flex flex-wrap items-end gap-2">
          <label className="min-w-0 flex-1 text-xs text-[var(--df-ink-secondary)]">
            {t('assistant.reviseLabel')}
            <input type="text" value={instruction} maxLength={300} onChange={(event) => setInstruction(event.target.value)} className={`${field} mt-1`} />
          </label>
          <button type="button" className={primary} disabled={busy || !instruction.trim()}
            onClick={() => {
              setRevising(false);
              // The new answer replaces this one, unless this one was already used.
              if (!saved.length) report('CHANGED');
              onRevise(instruction.trim(), draft);
            }}>
            {t('assistant.reviseSend')}
          </button>
        </div>
      )}
      <div aria-live="polite">
        {failed && (
          <p role="alert" className={problem}>
            {saved.length ? t('assistant.itemsPartly', { items: saved.map((item) => item.text).join(', ') }) : t('assistant.itemsNone')}
          </p>
        )}
        {!failed && !saving && saved.length > 0 && <p className={note}>{t('assistant.itemsSaved', { count: saved.length, key: target.taskKey })}</p>}
      </div>
    </Frame>
  );
}

interface FixLoad {
  status: TaskCiStatus;
  state: CiTeamFixState | null;
}

function FixCard({ card, target, request, onDiscard, readOnly }: CardProps & { readOnly: boolean | null }) {
  const { t } = useI18n();
  const [sign, setSign] = useState(card.fix?.sign ?? '');
  const [cause, setCause] = useState(card.fix?.cause ?? '');
  const [summary, setSummary] = useState(card.fix?.summary ?? '');
  const [reference, setReference] = useState(card.fix?.reference ?? '');
  const [load, setLoad] = useState<FixLoad | null>(null);
  const [loadFailed, setLoadFailed] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<'assistant.fixChanged' | 'assistant.notGrouped' | 'assistant.fixInvalid' | 'assistant.saveFailed' | null>(null);
  const [saved, setSaved] = useState<CiFix | null>(null);
  const controllerRef = useRef<AbortController>(undefined);

  const read = useCallback(async () => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setLoadFailed(false);
    try {
      const status = await fetchTaskCiStatus(request, target.workspaceId, target.taskId, controller.signal);
      const state = status.failureId
        ? await fetchCiTeamFix(request, target.workspaceId, status.failureId, controller.signal)
        : null;
      if (!controller.signal.aborted) setLoad({ status, state });
    } catch {
      if (!controller.signal.aborted) setLoadFailed(true);
    }
  }, [request, target.taskId, target.workspaceId]);

  useEffect(() => {
    void read();
    return () => controllerRef.current?.abort();
  }, [read]);

  const failureId = load?.status.failureId ?? null;
  const blocked = !load ? null
    : !failureId || load.status.state === 'NONE' ? 'assistant.noFailure' as const
      : load.state && !load.state.enabled ? 'assistant.fixDisabled' as const
        : load.state && !load.state.grouped ? 'assistant.notGrouped' as const
          : null;
  const length = [...summary.trim()].length;
  const valid = length >= 10 && length <= 1000 && [...sign.trim()].length <= 200 && [...cause.trim()].length <= 500
    && [...reference.trim()].length <= 200;

  const save = async () => {
    if (saving || !failureId || !valid || blocked || readOnly !== false) return;
    setSaving(true);
    setError(null);
    try {
      const version = load?.state?.fix?.version;
      setSaved(await saveCiTeamFix(request, target.workspaceId, failureId, {
        summary: summary.trim(),
        ...(sign.trim() ? { sign: sign.trim() } : {}),
        ...(cause.trim() ? { cause: cause.trim() } : {}),
        ...(reference.trim() ? { reference: reference.trim() } : {}),
        ...(version === undefined ? {} : { version }),
      }));
      useAssistantStore.getState().fixSaved();
    } catch (reason) {
      const code = problemCode(reason);
      if (code === 'CI_RESOLUTION_CHANGED') {
        // The typed text stays; only the version that the next save names is read again.
        await read();
        setError('assistant.fixChanged');
      } else {
        setError(code === 'CI_FAILURE_NOT_GROUPED' ? 'assistant.notGrouped'
          : code === 'VALIDATION_FAILED' ? 'assistant.fixInvalid' : 'assistant.saveFailed');
      }
    } finally {
      setSaving(false);
    }
  };

  const input = (label: string, value: string, set: (value: string) => void, max: number, rows = 1) => (
    <label className="block text-xs font-semibold text-[var(--df-ink-secondary)]">
      {label}
      {rows > 1
        ? <textarea rows={rows} value={value} maxLength={max} readOnly={Boolean(saved)} aria-invalid={[...value].length > max || undefined}
            onChange={(event) => set(event.target.value)} className={`${field} mt-1 font-normal`} />
        : <input type="text" value={value} maxLength={max} readOnly={Boolean(saved)} aria-invalid={[...value].length > max || undefined}
            onChange={(event) => set(event.target.value)} className={`${field} mt-1 font-normal`} />}
    </label>
  );

  return (
    <Frame title={t('assistant.fixTitle')} readOnly={readOnly} onDiscard={saved ? undefined : onDiscard}
      copy={cardText({ ...card, fix: { sign, cause, summary, reference } })}
      actions={!saved && (
        <button type="button" className={primary} disabled={saving || !load || !valid || Boolean(blocked) || readOnly !== false} onClick={() => void save()}>
          {t('assistant.saveFix')}
        </button>
      )}>
      {input(t('assistant.sign'), sign, setSign, 200)}
      {input(t('assistant.causeField'), cause, setCause, 500, 2)}
      {input(t('assistant.fixField'), summary, setSummary, 1000, 3)}
      {input(t('assistant.referenceField'), reference, setReference, 200)}
      <div aria-live="polite" className="space-y-1">
        {!saved && load?.state?.fix && <p className={`${note} break-words`}>{t('assistant.existingFix', { summary: load.state.fix.summary })}</p>}
        {!saved && load && !blocked && <p className={note}>{t(load.status.state === 'FIXED' ? 'assistant.willVerify' : 'assistant.notYetVerified')}</p>}
        {blocked && <p className={note}>{t(blocked)}</p>}
        {loadFailed && (
          <p role="alert" className={problem}>
            {t('assistant.fixLoadFailed')} <button type="button" className="underline" onClick={() => void read()}>{t('common.retry')}</button>
          </p>
        )}
        {error && <p role="alert" className={problem}>{t(error)}</p>}
        {saved && (
          <p className="text-sm text-emerald-700">
            {t('assistant.fixSaved')} {t(saved.verified ? 'assistant.savedVerified' : 'assistant.notYetVerified')}
          </p>
        )}
      </div>
    </Frame>
  );
}

function CommentCard({ card, target, request, onDiscard, readOnly }: CardProps & { readOnly: boolean | null }) {
  const { t } = useI18n();
  const [text, setText] = useState(card.text ?? '');
  const [state, setState] = useState<'idle' | 'saving' | 'saved' | 'failed'>('idle');
  const length = [...text.trim()].length;
  const post = async () => {
    if (state === 'saving' || readOnly !== false) return;
    setState('saving');
    try {
      await createTaskComment(request, target.taskId, text.trim());
      setState('saved');
    } catch {
      setState('failed');
    }
  };
  return (
    <Frame title={t('assistant.commentTitle')} readOnly={readOnly} copy={text} onDiscard={state === 'saved' ? undefined : onDiscard}
      actions={state !== 'saved' && (
        <button type="button" className={primary} disabled={state === 'saving' || readOnly !== false || length === 0 || length > COMMENT_MAX}
          onClick={() => void post()}>
          {t('assistant.postComment')}
        </button>
      )}>
      <textarea rows={5} value={text} maxLength={COMMENT_MAX} readOnly={state === 'saved'} aria-label={t('assistant.commentLabel')}
        onChange={(event) => setText(event.target.value)} className={field} />
      <div aria-live="polite">
        {state === 'failed' && <p role="alert" className={problem}>{t('assistant.saveFailed')}</p>}
        {state === 'saved' && <p className={note}>{t('assistant.commentPosted', { key: target.taskKey })}</p>}
      </div>
    </Frame>
  );
}

function TextCard({ card, onDiscard }: CardProps) {
  const { t } = useI18n();
  return (
    <Frame title={t('assistant.textTitle')} copy={card.text ?? ''} onDiscard={onDiscard}>
      <p className="whitespace-pre-wrap break-words text-sm leading-6"><InlineCode text={card.text ?? ''} /></p>
    </Frame>
  );
}
