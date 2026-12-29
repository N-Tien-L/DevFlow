import { useEffect, useId, useRef, useState } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import { TaskAiFixSection } from '../board/TaskAiFixSection';
import type { FailedCiState } from '../board/TaskGitActivitySection';
import { taskPanelClass } from '../board/taskPanel';
import { SparklesIcon } from '../common/Icons';

const WAITING: FailedCiState = { status: 'loading' };

/**
 * The AI part of a failure. The server counts every request against the quota, also one that finds no summary,
 * and has no way to read a stored one for free. So nothing is asked before a click, and again for a new failed run.
 */
export function CiTaskAnalysis({ workspaceId, taskId, canEdit, failedCi, onChecklistChanged }: {
  workspaceId: string;
  taskId: string;
  canEdit: boolean;
  failedCi: FailedCiState;
  onChecklistChanged?: () => void;
}) {
  const { t } = useI18n();
  const titleId = useId();
  const runKey = failedCi.status === 'ready' ? failedCi.runKey : null;
  const [asked, setAsked] = useState<string | null>(null);
  const [mounted, setMounted] = useState<string | null>(null);
  const resultRef = useRef<HTMLDivElement>(null);

  // The section asks when its runs change. It gets them one step after it mounted, because strict mode mounts twice.
  useEffect(() => {
    setMounted(asked);
    if (asked !== null) resultRef.current?.focus();
  }, [asked]);

  // Without the runs the section offers its own button and asks nothing by itself.
  if (failedCi.status === 'unavailable') {
    return <TaskAiFixSection workspaceId={workspaceId} taskId={taskId} canEdit={canEdit} failedCi={failedCi}
      onChecklistChanged={onChecklistChanged} />;
  }
  if (runKey === null) return null;
  if (asked !== runKey) {
    return (
      <section aria-labelledby={titleId} className={`space-y-3 ${taskPanelClass}`}>
        <h2 id={titleId} className="flex items-center gap-2 text-base font-bold">
          <SparklesIcon className="size-5 text-[var(--df-brand)]" />{t('ciAnalysis.analysis')}
        </h2>
        <p className="text-xs text-[var(--df-ink-muted)]">{t('ciAnalysis.analysisHint')}</p>
        <button type="button" className="df-tool df-tool-primary" onClick={() => setAsked(runKey)}>
          <SparklesIcon className="size-4" />{t('ciAnalysis.analyse')}
        </button>
      </section>
    );
  }
  return (
    <div ref={resultRef} tabIndex={-1} className="min-w-0 outline-none">
      <TaskAiFixSection key={runKey} workspaceId={workspaceId} taskId={taskId} canEdit={canEdit}
        failedCi={mounted === runKey ? failedCi : WAITING} onChecklistChanged={onChecklistChanged} />
    </div>
  );
}
