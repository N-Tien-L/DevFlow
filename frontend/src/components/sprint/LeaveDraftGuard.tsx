import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, type ComponentProps } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import { LeaveGuard } from '../board/LeaveGuard';
import { AlertTriangleIcon } from '../common/Icons';

type GuardProps = ComponentProps<typeof LeaveGuard>;
type Held = Parameters<GuardProps['onBlocked']>[0];

function LeaveQuestion({ onStay, onLeave }: { onStay(): void; onLeave(): void }) {
  const { t } = useI18n();
  const id = useId();
  const dialogRef = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const dialog = dialogRef.current;
    dialog?.showModal();
    // Closing gives the focus back to where it was, but only while the dialog is still in the page.
    return () => dialog?.close();
  }, []);
  return (
    <dialog
      ref={dialogRef}
      role="alertdialog"
      aria-labelledby={`${id}-title`}
      aria-describedby={`${id}-text`}
      onCancel={(event) => { event.preventDefault(); onStay(); }}
      className="devflow-dialog m-auto w-[calc(100vw-32px)] max-w-sm rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 text-[var(--df-ink)] shadow-2xl"
    >
      <div className="flex items-start gap-3">
        <AlertTriangleIcon className="mt-0.5 size-5 shrink-0 text-[var(--warning)]" />
        <div>
          <h2 id={`${id}-title`} className="text-base font-bold">{t('taskDetail.discardUnsavedChanges')}</h2>
          <p id={`${id}-text`} className="mt-1.5 text-sm leading-5 text-[var(--df-ink-muted)]">{t('taskDetail.yourChangesToTheTask')}</p>
        </div>
      </div>
      <div className="mt-5 flex flex-wrap justify-end gap-2">
        <button type="button" autoFocus onClick={onStay} className="df-tool min-h-10!">{t('taskDetail.keepEditing')}</button>
        <button type="button" onClick={onLeave} className="df-tool min-h-10! text-[var(--destructive)]!">{t('taskDetail.discardChanges')}</button>
      </div>
    </dialog>
  );
}

/** Asks before a link, Back or Forward leaves the page with something that is typed but not saved. */
export function LeaveDraftGuard({ draft, param }: {
  draft: boolean;
  /** The search parameter that names what is open, when the form goes away with it. */
  param?: string;
}) {
  const [held, setHeld] = useState<Held | null>(null);
  // Any other change of the search keeps the form. An address that is replaced is the page's own doing.
  const blocks = useCallback<GuardProps['blocks']>(({ currentLocation, nextLocation, historyAction }) => (
    draft && historyAction !== 'REPLACE' && (currentLocation.pathname !== nextLocation.pathname ||
      (param !== undefined && new URLSearchParams(currentLocation.search).get(param) !== new URLSearchParams(nextLocation.search).get(param)))
  ), [draft, param]);

  useEffect(() => {
    // A save finished while the question was open, so nothing is left to lose.
    if (!held || draft) return;
    setHeld(null);
    held.proceed();
  }, [draft, held]);

  // Only one guard counts at a time, so this one is gone when the task dialog brings its own.
  if (!draft && !held) return null;
  return (
    <>
      <LeaveGuard blocks={blocks} onBlocked={setHeld} />
      {held && <LeaveQuestion onStay={() => { setHeld(null); held.reset(); }} onLeave={() => { setHeld(null); held.proceed(); }} />}
    </>
  );
}
