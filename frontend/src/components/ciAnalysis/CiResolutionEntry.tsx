import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { useNavigate } from 'react-router-dom';
import { getTaskDetail, listWorkspaceMembers } from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useI18n } from '../../i18n/I18nProvider';
import type { MessageKey } from '../../i18n/messages.vi';
import { ApiError } from '../../types/board';
import type { CiResolution } from '../../types/gitci';
import { Badge, LoadingSpinner } from '../common/UiPrimitives';

/** The server names people by id only. This many pages of 20 members are searched for a name. */
const MEMBER_PAGE_LIMIT = 10;

export type NameOf = (userId: string | null) => string;

/** Names of the people in these texts. Someone is a former member only when the whole member list was read. */
export function useMemberNames(workspaceId: string, items: readonly CiResolution[]): NameOf {
  const { t } = useI18n();
  const { request, user } = useAuth();
  const [names, setNames] = useState<ReadonlyMap<string, string>>(() => new Map());
  const [complete, setComplete] = useState(false);
  const wanted = [...new Set(items.flatMap((item) => [item.confirmedBy, item.approvedBy]))]
    .filter((id): id is string => id !== null && id !== user?.id && !names.has(id)).sort().join(',');

  useEffect(() => {
    if (!wanted || complete) return undefined;
    const controller = new AbortController();
    void (async () => {
      const found = new Map<string, string>();
      let last = false;
      for (let page = 0; page < MEMBER_PAGE_LIMIT && !last && wanted.split(',').some((id) => !found.has(id)); page += 1) {
        const members = await listWorkspaceMembers(request, workspaceId, '', page, controller.signal);
        for (const member of members.items) found.set(member.userId, member.fullName);
        last = page + 1 >= members.totalPages;
      }
      if (controller.signal.aborted) return;
      setNames((current) => new Map([...current, ...found]));
      setComplete(last);
      // Without the list the texts stay readable and say "a member".
    })().catch(() => undefined);
    return () => controller.abort();
  }, [complete, request, wanted, workspaceId]);

  return (userId) => {
    if (userId === null) return t('ciAnalysis.solvedFormer');
    if (userId === user?.id) return user.fullName;
    return names.get(userId) ?? t(complete ? 'ciAnalysis.solvedFormer' : 'ciAnalysis.solvedSomeone');
  };
}

export interface ResolutionNotice {
  tone: 'done' | 'error';
  text: string;
}

const CODE_MESSAGES: Record<string, MessageKey> = {
  CI_RESOLUTION_CHANGED: 'ciAnalysis.solvedChanged',
  CI_RESOLUTION_APPROVED: 'ciAnalysis.solvedAlreadyApproved',
  CI_FAILURE_NOT_GROUPED: 'ciAnalysis.solvedNotGrouped',
  CI_RESOLUTION_NOT_YOURS: 'ciAnalysis.solvedNoRight',
  WORKSPACE_ADMIN_REQUIRED: 'ciAnalysis.solvedNoRight',
};

/** One write at a time. When the server knows better than this page, `onStale` reads it again. */
export function useResolutionWrites(onStale: () => void) {
  const { t } = useI18n();
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<ResolutionNotice | null>(null);
  const busyRef = useRef(false);
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => { alive.current = false; };
  }, []);

  /** `work` answers with the message for its success. Its result is dropped when the card has gone. */
  const run = async <T,>(work: () => Promise<T>, done: (result: T) => MessageKey) => {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    setNotice(null);
    try {
      const result = await work();
      if (alive.current) setNotice({ tone: 'done', text: t(done(result)) });
    } catch (reason) {
      if (!alive.current) return;
      const status = reason instanceof ApiError ? reason.status : 0;
      const known = CODE_MESSAGES[problemCode(reason) ?? ''];
      const text = known ? t(known)
        : status === 429 ? t('ciAnalysis.rateLimited', { seconds: retryAfterSeconds(reason) ?? 60 })
          : t(status === 400 ? 'ciAnalysis.solvedInvalid' : status === 404 ? 'ciAnalysis.solvedGone' : 'ciAnalysis.solvedWriteFailed');
      setNotice({ tone: 'error', text });
      if (known || status === 404) onStale();
    } finally {
      busyRef.current = false;
      if (alive.current) setBusy(false);
    }
  };
  return { busy, notice, run };
}

/** The result of the last write. It takes the focus, because the button that was used may be gone. */
export function ResolutionNoticeLine({ notice }: { notice: ResolutionNotice | null }) {
  const ref = useRef<HTMLParagraphElement>(null);
  useEffect(() => { if (notice) ref.current?.focus(); }, [notice]);
  if (!notice) return null;
  return (
    <p ref={ref} tabIndex={-1} role={notice.tone === 'error' ? 'alert' : 'status'}
      className={`text-xs outline-none ${notice.tone === 'error' ? 'text-[var(--destructive)]' : 'text-[var(--df-ink-muted)]'}`}>
      {notice.text}
    </p>
  );
}

/** Removing a text cannot be undone, so it asks once more in place. */
export function WithdrawButton({ approved, disabled, onWithdraw }: { approved: boolean; disabled: boolean; onWithdraw(): void }) {
  const { t } = useI18n();
  const [asking, setAsking] = useState(false);
  const keepRef = useRef<HTMLButtonElement>(null);
  const openRef = useRef<HTMLButtonElement>(null);
  const label = t(approved ? 'ciAnalysis.solvedWithdraw' : 'ciAnalysis.solvedDelete');
  useEffect(() => { if (asking) keepRef.current?.focus(); }, [asking]);
  const keep = useCallback(() => {
    setAsking(false);
    requestAnimationFrame(() => openRef.current?.focus());
  }, []);

  if (!asking) return <button ref={openRef} type="button" className="df-tool" disabled={disabled} onClick={() => setAsking(true)}>{label}</button>;
  return (
    <div role="group" aria-label={label} className="flex w-full flex-wrap items-center gap-2">
      <p className="min-w-0 text-xs">{t(approved ? 'ciAnalysis.solvedWithdrawAsk' : 'ciAnalysis.solvedDeleteAsk')}</p>
      <button type="button" className="df-tool text-[var(--destructive)]!" disabled={disabled} onClick={onWithdraw}>
        {disabled && <LoadingSpinner className="size-3.5" />}{label}
      </button>
      <button ref={keepRef} type="button" className="df-tool" disabled={disabled} onClick={keep}>{t('ciAnalysis.solvedKeep')}</button>
    </div>
  );
}

/** The linked task can be on another board of the workspace, so its board is read when somebody opens it. */
function OpenTaskButton({ taskId }: { taskId: string }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const navigate = useNavigate();
  const [state, setState] = useState<'idle' | 'opening' | 'failed'>('idle');
  const controllerRef = useRef<AbortController | null>(null);
  useEffect(() => () => controllerRef.current?.abort(), []);

  const open = () => {
    const controller = new AbortController();
    controllerRef.current = controller;
    setState('opening');
    getTaskDetail(request, taskId, controller.signal).then(
      (task) => {
        if (controller.signal.aborted) return;
        setState('idle');
        navigate(`/boards/${task.boardId}?task=${task.id}`);
      },
      () => { if (!controller.signal.aborted) setState('failed'); },
    );
  };
  return (
    <>
      <button type="button" className="df-tool" disabled={state === 'opening'} onClick={open}>
        {state === 'opening' && <LoadingSpinner className="size-3.5" />}{t('ciAnalysis.viewTask')}
      </button>
      {state === 'failed' && <p role="alert" className="text-xs text-[var(--destructive)]">{t('ciAnalysis.solvedOpenTaskFailed')}</p>}
    </>
  );
}

/** One text with its people. A person wrote it, so it is shown as characters: no markup and no links. */
export function CiResolutionEntry({ item, nameOf, showSource, currentTaskId, children }: {
  item: CiResolution;
  nameOf: NameOf;
  /** Where the text comes from. Not needed at the failure itself. */
  showSource: boolean;
  currentTaskId?: string;
  children?: ReactNode;
}) {
  const { t } = useI18n();
  const date = (value: string) => new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium' }).format(new Date(value));
  const { source } = item;
  const run = t('ciAnalysis.solvedRun', { run: source.runId, attempt: source.runAttempt });
  return (
    <article className="min-w-0 space-y-2 rounded-xl border border-[var(--df-border)] p-3 text-sm">
      <Badge tone={item.status === 'APPROVED' ? 'success' : 'warning'}>
        {t(item.status === 'APPROVED' ? 'ciAnalysis.solvedApproved' : 'ciAnalysis.solvedPending')}
      </Badge>
      <p dir="auto" className="whitespace-pre-wrap [overflow-wrap:anywhere]">{item.summary}</p>
      <div className="space-y-0.5 text-xs text-[var(--df-ink-muted)] [overflow-wrap:anywhere]">
        <p>{t('ciAnalysis.solvedConfirmedBy', { name: nameOf(item.confirmedBy), date: date(item.confirmedAt) })}</p>
        {item.approvedAt && <p>{t('ciAnalysis.solvedApprovedBy', { name: nameOf(item.approvedBy), date: date(item.approvedAt) })}</p>}
        {item.approvedBy !== null && item.approvedBy === item.confirmedBy && <p>{t('ciAnalysis.solvedSamePerson')}</p>}
        {showSource && (
          <p>
            {source.repositoryName} · {source.url
              ? <a href={source.url} target="_blank" rel="noopener noreferrer" className="font-medium text-[var(--df-brand)] hover:underline">{run}</a>
              : run} · <span className="font-mono-code">{source.commitSha.slice(0, 7)}</span> · {date(source.occurredAt)}
          </p>
        )}
      </div>
      {(children || (showSource && source.taskId && source.taskId !== currentTaskId)) && (
        <div className="flex flex-wrap items-center gap-2">
          {showSource && source.taskId && source.taskId !== currentTaskId && <OpenTaskButton taskId={source.taskId} />}
          {children}
        </div>
      )}
    </article>
  );
}
