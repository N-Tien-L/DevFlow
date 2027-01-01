import { useCallback, useEffect, useRef, useState } from 'react';
import { fetchDeadlineRisks } from '../api/askApi';
import type { ApiRequest } from '../api/boardApi';
import type { RiskLabel } from '../types/risk';

/** The labels change slowly and every board reader asks, so one read per 30 seconds is enough. */
export const RISK_REFRESH_INTERVAL_MS = 30_000;

/**
 * Deadline-risk labels of the loaded board. It asks once after the board loaded and again after a task change,
 * at most once per 30 seconds (a later change waits for the remaining time). Any failure, including 404 when
 * the feature is off, shows no label and no message.
 */
export function useBoardRiskLabels({
  request,
  workspaceId,
  boardId,
  sessionGeneration,
  enabled,
  revision,
}: {
  request: ApiRequest;
  workspaceId: string;
  boardId?: string;
  sessionGeneration: number;
  enabled: boolean;
  revision: string;
}): ReadonlyMap<string, RiskLabel> {
  const [labelsByTaskId, setLabelsByTaskId] = useState<ReadonlyMap<string, RiskLabel>>(() => new Map());
  const contextGenerationRef = useRef(0);
  const lastFetchAtRef = useRef(0);
  const lastRevisionRef = useRef<string | null>(null);
  const timerRef = useRef<number | undefined>(undefined);
  const controllerRef = useRef<AbortController | null>(null);
  const enabledRef = useRef(enabled);
  enabledRef.current = enabled;

  const clearTimer = useCallback(() => {
    if (timerRef.current !== undefined) {
      window.clearTimeout(timerRef.current);
      timerRef.current = undefined;
    }
  }, []);

  const abort = useCallback(() => {
    controllerRef.current?.abort();
    controllerRef.current = null;
  }, []);

  const fetchNow = useCallback(() => {
    if (!enabledRef.current || !workspaceId || !boardId) return;
    clearTimer();
    abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    const generation = contextGenerationRef.current;
    lastFetchAtRef.current = Date.now();
    const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone || undefined;
    fetchDeadlineRisks(request, { workspaceId, boardId, timeZone }, controller.signal).then(
      (risks) => {
        if (controller.signal.aborted || generation !== contextGenerationRef.current) return;
        const next = new Map<string, RiskLabel>();
        for (const item of risks.items) next.set(item.taskId, item);
        setLabelsByTaskId(next);
      },
      () => {
        if (controller.signal.aborted || generation !== contextGenerationRef.current) return;
        setLabelsByTaskId(new Map());
      },
    );
  }, [abort, boardId, clearTimer, request, workspaceId]);

  useEffect(() => {
    contextGenerationRef.current += 1;
    abort();
    clearTimer();
    lastFetchAtRef.current = 0;
    lastRevisionRef.current = null;
    setLabelsByTaskId(new Map());
  }, [abort, boardId, clearTimer, enabled, sessionGeneration, workspaceId]);

  useEffect(() => {
    if (!enabled || !workspaceId || !boardId) return;
    if (lastRevisionRef.current === revision && lastFetchAtRef.current !== 0) return;
    lastRevisionRef.current = revision;
    const wait = RISK_REFRESH_INTERVAL_MS - (Date.now() - lastFetchAtRef.current);
    if (wait <= 0) {
      fetchNow();
      return;
    }
    clearTimer();
    timerRef.current = window.setTimeout(() => {
      timerRef.current = undefined;
      fetchNow();
    }, wait);
  }, [boardId, clearTimer, enabled, fetchNow, revision, workspaceId]);

  useEffect(() => () => {
    abort();
    clearTimer();
  }, [abort, clearTimer]);

  return labelsByTaskId;
}
