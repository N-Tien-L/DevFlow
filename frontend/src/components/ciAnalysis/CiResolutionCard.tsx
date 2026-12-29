import { useCallback, useEffect, useId, useRef, useState } from 'react';
import { approveCiResolution, fetchCiFailureResolution, saveCiResolution, withdrawCiResolution } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { useI18n } from '../../i18n/I18nProvider';
import { ApiError } from '../../types/board';
import { CI_RESOLUTIONS_OFF, type CiFailureResolution, type CiResolution } from '../../types/gitci';
import type { FailedCiState } from '../board/TaskGitActivitySection';
import { taskPanelClass, taskPanelHeadingClass } from '../board/taskPanel';
import { HistoryIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { CiResolutionEntry, ResolutionNoticeLine, useMemberNames, useResolutionWrites, WithdrawButton } from './CiResolutionEntry';

const MIN_LENGTH = 10;
const MAX_LENGTH = 1000;

interface CiResolutionCardProps {
  workspaceId: string;
  taskId: string;
  /** False for an archived card or board: the texts stay readable. */
  canEdit: boolean;
  failedCi: FailedCiState;
  /** Whether leaving now would lose a text that differs from the stored one. */
  onDirtyChange?(dirty: boolean): void;
}

/**
 * How a failure was solved, and how others of its group were. DevFlow remembers and people decide: nothing here is
 * written or used by the AI.
 */
export function CiResolutionCard({ failedCi, ...props }: CiResolutionCardProps) {
  const { sessionGeneration, user } = useAuth();
  const failureId = (failedCi.status === 'ready' && failedCi.failureId) || null;
  const [shown, setShown] = useState(failureId);
  const [writing, setWriting] = useState(false);
  // A newer run must not take away a text that somebody is writing about this one.
  if (shown !== failureId && !writing) setShown(failureId);
  if (!shown) return null;
  return <FailureResolution key={JSON.stringify([sessionGeneration, user?.id, props.workspaceId, shown])} {...props} failureId={shown} onWriting={setWriting} />;
}

function FailureResolution({ workspaceId, taskId, canEdit, failureId, onWriting, onDirtyChange }: Omit<CiResolutionCardProps, 'failedCi'> & {
  failureId: string;
  onWriting(writing: boolean): void;
}) {
  const { t } = useI18n();
  const { request, user } = useAuth();
  const titleId = useId();
  const [data, setData] = useState<CiFailureResolution | null>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'failed' | 'hidden'>('loading');
  /** What is being written; null while the form is closed or untouched. */
  const [text, setText] = useState<string | null>(null);
  const controllerRef = useRef<AbortController | null>(null);
  const fieldRef = useRef<HTMLTextAreaElement>(null);
  const editRef = useRef<HTMLButtonElement>(null);

  const read = useCallback(() => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setState('loading');
    fetchCiFailureResolution(request, workspaceId, failureId, controller.signal).then(
      (answer) => {
        if (controller.signal.aborted) return;
        if (answer === CI_RESOLUTIONS_OFF) {
          setState('hidden');
          return;
        }
        setData(answer);
        setState('ready');
      },
      (reason: unknown) => {
        // 404: the failure is gone, or this server does not know the feature.
        if (!controller.signal.aborted) setState(reason instanceof ApiError && reason.status === 404 ? 'hidden' : 'failed');
      },
    );
  }, [failureId, request, workspaceId]);
  useEffect(() => {
    read();
    return () => controllerRef.current?.abort();
  }, [read]);

  const { busy, notice, run } = useResolutionWrites(read);
  const own = data?.own ?? null;
  const similar = data?.similar ?? [];
  const nameOf = useMemberNames(workspaceId, own ? [own, ...similar] : similar);
  const unsaved = text !== null && text.trim() !== '';
  const hidden = state === 'hidden' && !unsaved;
  useEffect(() => { onWriting(unsaved && !hidden); }, [hidden, onWriting, unsaved]);
  const dirty = unsaved && text.trim() !== own?.summary;
  useEffect(() => {
    if (!dirty) return;
    onDirtyChange?.(true);
    return () => onDirtyChange?.(false);
  }, [dirty, onDirtyChange]);

  if (hidden || (!data && state === 'loading')) return null;

  const setOwn = (next: CiResolution | null) => setData((current) => current && { ...current, own: next });
  const canApprove = canEdit && Boolean(data?.canApprove);
  const mine = own?.confirmedBy != null && own.confirmedBy === user?.id;
  const mayWrite = canEdit && state !== 'hidden' && Boolean(data?.grouped) &&
    (!own || (own.status === 'PENDING' && (mine || canApprove)));
  const length = [...(text ?? '').trim()].length;

  // The button that was pressed goes away, so the focus moves to what takes its place.
  const startEdit = (stored: string) => {
    setText(stored);
    requestAnimationFrame(() => fieldRef.current?.focus());
  };
  const cancelEdit = () => {
    setText(null);
    requestAnimationFrame(() => editRef.current?.focus());
  };

  const save = () => void run(async () => {
    const summary = (text ?? '').trim();
    const saved = await saveCiResolution(request, workspaceId, failureId, own ? { summary, version: own.version } : { summary });
    setOwn(saved);
    setText(null);
    return saved.summary.replace(/\s+/g, ' ') === summary.replace(/\s+/g, ' ');
  }, (same) => (same ? 'ciAnalysis.solvedSaved' : 'ciAnalysis.solvedCleaned'));
  const approve = (item: CiResolution) => void run(async () => {
    setOwn(await approveCiResolution(request, workspaceId, failureId, item.version));
  }, () => 'ciAnalysis.solvedApprovedNow');
  const withdraw = (item: CiResolution) => void run(async () => {
    await withdrawCiResolution(request, workspaceId, item.failureId, item.version);
    setData((current) => current && {
      ...current,
      own: current.own?.failureId === item.failureId ? null : current.own,
      similar: current.similar.filter((other) => other.failureId !== item.failureId),
    });
    // At most three are shown, so another one may move up.
    if (item !== own) read();
  }, () => 'ciAnalysis.solvedRemoved');

  return (
    <section aria-labelledby={titleId} data-testid="ci-resolution-card" className={`space-y-4 ${taskPanelClass}`}>
      {data && (data.grouped || similar.length > 0) && (
        <div className="space-y-3">
          <div className="space-y-0.5">
            <h3 id={titleId} className={`flex items-center gap-2 ${taskPanelHeadingClass}`}>
              <HistoryIcon className="size-4 shrink-0 text-[var(--df-ink-muted)]" />{t('ciAnalysis.solvedSimilar')}
            </h3>
            <p className="text-xs text-[var(--df-ink-muted)]">{t(similar.length > 0 ? 'ciAnalysis.solvedSimilarHint' : 'ciAnalysis.solvedNone')}</p>
          </div>
          {similar.map((item) => (
            <CiResolutionEntry key={item.failureId} item={item} nameOf={nameOf} showSource currentTaskId={taskId}>
              {canApprove && <WithdrawButton approved disabled={busy} onWithdraw={() => withdraw(item)} />}
            </CiResolutionEntry>
          ))}
        </div>
      )}

      <div className="space-y-3">
        <h3 id={data && (data.grouped || similar.length > 0) ? undefined : titleId} className={taskPanelHeadingClass}>{t('ciAnalysis.solvedOwn')}</h3>
        {state === 'failed' && (
          <div role="alert" className="flex flex-wrap items-center gap-3 text-xs text-[var(--destructive)]">
            {t('ciAnalysis.solvedLoadFailed')}
            <button type="button" className="df-tool" onClick={read}>{t('common.retry')}</button>
          </div>
        )}
        <ResolutionNoticeLine notice={notice} />
        {own && (
          <CiResolutionEntry item={own} nameOf={nameOf} showSource={false}>
            {canApprove || (canEdit && mine && own.status === 'PENDING') ? (
              <>
                {mayWrite && text === null && (
                  <button ref={editRef} type="button" className="df-tool" disabled={busy} onClick={() => startEdit(own.summary)}>{t('ciAnalysis.solvedEdit')}</button>
                )}
                {canApprove && own.status === 'PENDING' && (
                  <button type="button" className="df-tool df-tool-primary" disabled={busy || text !== null} onClick={() => approve(own)}>{t('ciAnalysis.solvedApprove')}</button>
                )}
                <WithdrawButton key={own.status} approved={own.status === 'APPROVED'} disabled={busy} onWithdraw={() => withdraw(own)} />
              </>
            ) : undefined}
          </CiResolutionEntry>
        )}
        {data && !data.grouped && !own && (
          <div className="flex flex-wrap items-center gap-3 text-xs text-[var(--df-ink-muted)]">
            <p className="min-w-0">{t('ciAnalysis.solvedNotGrouped')}</p>
            {canEdit && <button type="button" className="df-tool" disabled={state === 'loading'} onClick={read}>{t('ciAnalysis.solvedCheckAgain')}</button>}
          </div>
        )}
        {data?.grouped && !own && !canEdit && <p className="text-xs text-[var(--df-ink-muted)]">{t('ciAnalysis.solvedNoOwn')}</p>}
        {mayWrite && (!own || text !== null) && (
          // Not a form of its own: the task dialog is one, and forms must not be nested.
          <div className="space-y-2">
            <label className="block text-xs font-medium" htmlFor={`${titleId}-text`}>{t('ciAnalysis.solvedField')}</label>
            <textarea ref={fieldRef} id={`${titleId}-text`} rows={4} value={text ?? ''} readOnly={busy} aria-describedby={`${titleId}-hint`}
              className="df-field block w-full resize-y py-2" onChange={(event) => setText(event.target.value)} />
            <div id={`${titleId}-hint`} className="space-y-0.5 text-xs text-[var(--df-ink-muted)]">
              <p>{t('ciAnalysis.solvedPrivacy')} {t('ciAnalysis.solvedOwnHint')}</p>
              <p className={length > MAX_LENGTH ? 'text-[var(--destructive)]' : undefined}>{t('ciAnalysis.solvedLength', { count: length, max: MAX_LENGTH, min: MIN_LENGTH })}</p>
            </div>
            <div className="flex flex-wrap gap-2">
              <button type="button" className="df-tool df-tool-primary" disabled={busy || length < MIN_LENGTH || length > MAX_LENGTH} onClick={save}>
                {busy && <LoadingSpinner className="size-3.5" />}{t('ciAnalysis.solvedSave')}
              </button>
              {own && <button type="button" className="df-tool" disabled={busy} onClick={cancelEdit}>{t('common.cancel')}</button>}
            </div>
          </div>
        )}
        {!mayWrite && unsaved && (
          <div className="space-y-2">
            <label className="block text-xs font-medium" htmlFor={`${titleId}-unsaved`}>{t('ciAnalysis.solvedUnsaved')}</label>
            <textarea id={`${titleId}-unsaved`} rows={4} readOnly value={text ?? ''} className="df-field block w-full resize-y py-2" />
            <button type="button" className="df-tool" onClick={() => setText(null)}>{t('ciAnalysis.solvedDiscard')}</button>
          </div>
        )}
      </div>
    </section>
  );
}
