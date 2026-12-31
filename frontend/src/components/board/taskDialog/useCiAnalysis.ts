import { useCallback, useEffect, useRef, useState } from 'react';
import { fetchCiAnalysis, requestCiAnalysis } from '../../../api/aiApi';
import { retryAfterSeconds } from '../../../api/problemDetail';
import { useAuth } from '../../../auth/AuthProvider';
import { useCountdown } from '../../../hooks/useCountdown';
import type { CiAnalysis } from '../../../types/ai';
import { ApiError } from '../../../types/board';

export const ANALYSIS_POLL_MS = 5_000;
export const ANALYSIS_POLL_LIMIT_MS = 5 * 60_000;

const isPending = (analysis: CiAnalysis | null) => analysis?.state === 'WAITING' || analysis?.state === 'RUNNING';

/**
 * Reads the stored analysis, again every five seconds while it is being made. Only `ask` calls the model.
 */
export function useCiAnalysis(taskId: string, enabled: boolean, refreshKey: string) {
  const { request } = useAuth();
  const [analysis, setAnalysis] = useState<CiAnalysis | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [asking, setAsking] = useState(false);
  const [askError, setAskError] = useState<unknown>(null);
  const [attempt, setAttempt] = useState(0);
  const [stalled, setStalled] = useState(false);
  const pendingSince = useRef<number | null>(null);
  const sequence = useRef(0);
  const askController = useRef<AbortController | null>(null);
  const wait = useCountdown();

  useEffect(() => () => askController.current?.abort(), []);

  const adopt = useCallback((next: CiAnalysis) => {
    if (isPending(next)) pendingSince.current ??= Date.now();
    else pendingSince.current = null;
    setStalled(pendingSince.current !== null && Date.now() - pendingSince.current >= ANALYSIS_POLL_LIMIT_MS);
    setAnalysis(next);
  }, []);

  const read = useCallback(async (signal: AbortSignal) => {
    const mine = ++sequence.current;
    try {
      const next = await fetchCiAnalysis(request, taskId, signal);
      if (signal.aborted || mine !== sequence.current) return;
      adopt(next);
      setError(null);
    } catch (reason) {
      if (signal.aborted || mine !== sequence.current) return;
      setError(reason);
    }
  }, [adopt, request, taskId]);

  useEffect(() => {
    if (!enabled) return undefined;
    const controller = new AbortController();
    void read(controller.signal);
    return () => controller.abort();
  }, [attempt, enabled, read, refreshKey]);

  useEffect(() => {
    if (!enabled || !isPending(analysis) || stalled) return undefined;
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      if (pendingSince.current !== null && Date.now() - pendingSince.current >= ANALYSIS_POLL_LIMIT_MS) setStalled(true);
      else void read(controller.signal);
    }, ANALYSIS_POLL_MS);
    return () => { window.clearTimeout(timer); controller.abort(); };
    // A failed poll changes `error` only, and the next one is planned from it.
  }, [analysis, enabled, error, read, stalled]);

  const reload = useCallback(() => {
    pendingSince.current = null;
    setStalled(false);
    setError(null);
    setAttempt((value) => value + 1);
  }, []);

  const ask = useCallback(async () => {
    if (askController.current || wait.active) return;
    const controller = new AbortController();
    askController.current = controller;
    setAsking(true);
    setAskError(null);
    // An earlier read must not put the old state back.
    sequence.current += 1;
    try {
      const next = await requestCiAnalysis(request, taskId, controller.signal);
      if (controller.signal.aborted) return;
      pendingSince.current = null;
      setError(null);
      adopt(next);
    } catch (reason) {
      if (controller.signal.aborted) return;
      setAskError(reason);
      if (reason instanceof ApiError && reason.status === 429) wait.start(retryAfterSeconds(reason) ?? 60);
    } finally {
      askController.current = null;
      if (!controller.signal.aborted) setAsking(false);
    }
  }, [adopt, request, taskId, wait]);

  return { analysis, error, asking, askError, waitSeconds: wait.active ? wait.remaining : 0, stalled, reload, ask };
}
