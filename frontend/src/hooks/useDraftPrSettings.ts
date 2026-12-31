import { useCallback, useEffect, useRef, useState } from 'react';
import type { ApiRequest } from '../api/boardApi';
import {
  fetchDraftPrSettings,
  updateDraftPrSettings,
} from '../api/draftPrApi';
import {
  problemCode,
  retryAfterSeconds as problemRetryAfterSeconds,
} from '../api/problemDetail';
import { ApiError } from '../types/board';
import type { DraftPrSettings } from '../types/draftPr';

const DEFAULT_SETTINGS: DraftPrSettings = {
  enabled: false,
  available: false,
  optInRevision: 0,
};

interface UseDraftPrSettingsOptions {
  request: ApiRequest;
  workspaceId: string;
  repositoryId: string;
  canManage: boolean;
}

interface MappedDraftError {
  message: string;
  retryAfterSeconds?: number;
}

function appendRetry(message: string, retryAfterSeconds?: number): string {
  return retryAfterSeconds && retryAfterSeconds > 0
    ? `${message} Thử lại sau ${retryAfterSeconds} giây.`
    : message;
}

function mapDraftPrError(reason: unknown): MappedDraftError {
  const status = reason instanceof ApiError ? reason.status : 0;
  const code = problemCode(reason) ?? '';
  const retryAfter = problemRetryAfterSeconds(reason);
  const boundedRetry = retryAfter && retryAfter > 0 ? retryAfter : undefined;

  if (status === 403 || code === 'DRAFT_PR_ACCESS_DENIED' || code === 'WORKSPACE_ADMIN_REQUIRED') {
    return {
      message: 'Bạn không có quyền quản lý cài đặt draft PR cho repository này.',
    };
  }
  if (status === 429 || code.includes('RATE_LIMIT')) {
    return {
      message: appendRetry('Dịch vụ draft PR đang giới hạn yêu cầu. Chưa có thay đổi nào được lưu.', boundedRetry),
      retryAfterSeconds: boundedRetry,
    };
  }
  if (status === 409 || code === 'DRAFT_PR_STALE') {
    return {
      message: 'Trạng thái kết nối đã thay đổi. Hãy tải lại cài đặt trước khi thử lại.',
    };
  }
  if (status === 404 || code === 'DRAFT_PR_DISABLED') {
    return {
      message: 'Draft PR chưa khả dụng cho repository này.',
    };
  }
  if (status >= 500 || status === 0) {
    return {
      message: appendRetry('Dịch vụ draft PR tạm thời không khả dụng. Chưa có thay đổi nào được lưu.', boundedRetry),
      retryAfterSeconds: boundedRetry,
    };
  }
  return {
    message: 'Không thể tải hoặc lưu cài đặt draft PR. Hãy thử lại sau.',
  };
}

export function useDraftPrSettings({
  request,
  workspaceId,
  repositoryId,
  canManage,
}: UseDraftPrSettingsOptions) {
  const [settings, setSettings] = useState<DraftPrSettings>(DEFAULT_SETTINGS);
  const [loaded, setLoaded] = useState(false);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [errorKind, setErrorKind] = useState<'load' | 'update' | null>(null);
  const [retryAfterSeconds, setRetryAfterSeconds] = useState<number | null>(null);
  const [reloadToken, setReloadToken] = useState(0);

  const scopeKey = `${workspaceId}|${repositoryId}|${canManage}`;
  const scopeRef = useRef(scopeKey);
  scopeRef.current = scopeKey;
  const savingRef = useRef(false);
  const mutationRef = useRef<AbortController | null>(null);

  useEffect(() => {
    savingRef.current = false;
    mutationRef.current?.abort();
    mutationRef.current = null;
    setSaving(false);
    setRetryAfterSeconds(null);
    return () => {
      mutationRef.current?.abort();
      mutationRef.current = null;
    };
  }, [scopeKey]);

  useEffect(() => {
    if (!canManage || !workspaceId || !repositoryId) return undefined;
    const scope = scopeRef.current;
    const controller = new AbortController();
    setSettings(DEFAULT_SETTINGS);
    setLoaded(false);
    setLoading(true);
    setError(null);
    setErrorKind(null);
    setRetryAfterSeconds(null);

    (async () => {
      try {
        const next = await fetchDraftPrSettings(
          request,
          workspaceId,
          repositoryId,
          controller.signal,
        );
        if (controller.signal.aborted || scopeRef.current !== scope) return;
        setSettings(next);
        setLoaded(true);
        setRetryAfterSeconds(null);
      } catch (reason) {
        if (controller.signal.aborted || scopeRef.current !== scope) return;
        const mapped = mapDraftPrError(reason);
        setError(mapped.message);
        setErrorKind('load');
        setRetryAfterSeconds(mapped.retryAfterSeconds ?? null);
        setLoaded(true);
      } finally {
        if (!controller.signal.aborted && scopeRef.current === scope) {
          setLoading(false);
        }
      }
    })();

    return () => controller.abort();
  }, [canManage, reloadToken, repositoryId, request, workspaceId]);

  useEffect(() => {
    if (retryAfterSeconds === null || retryAfterSeconds <= 0) return undefined;
    const timer = setTimeout(() => {
      setRetryAfterSeconds((value) =>
        value !== null && value > 1 ? value - 1 : null);
    }, 1000);
    return () => clearTimeout(timer);
  }, [retryAfterSeconds]);

  const update = useCallback(async (nextEnabled: boolean): Promise<boolean> => {
    if (!canManage || !loaded || savingRef.current) return false;
    if (retryAfterSeconds !== null && retryAfterSeconds > 0) return false;
    if (nextEnabled && !settings.available) return false;
    if (settings.enabled === nextEnabled) return true;

    savingRef.current = true;
    setSaving(true);
    setError(null);
    setErrorKind(null);
    const scope = scopeRef.current;
    const controller = new AbortController();
    mutationRef.current?.abort();
    mutationRef.current = controller;

    try {
      const next = await updateDraftPrSettings(
        request,
        workspaceId,
        repositoryId,
        nextEnabled,
        controller.signal,
      );
      if (controller.signal.aborted || scopeRef.current !== scope) return false;
      setSettings(next);
      setRetryAfterSeconds(null);
      return true;
    } catch (reason) {
      if (controller.signal.aborted || scopeRef.current !== scope) return false;
      const mapped = mapDraftPrError(reason);
      setError(mapped.message);
      setErrorKind('update');
      setRetryAfterSeconds(mapped.retryAfterSeconds ?? null);
      return false;
    } finally {
      if (mutationRef.current === controller) mutationRef.current = null;
      if (scopeRef.current === scope) {
        savingRef.current = false;
        setSaving(false);
      }
    }
  }, [
    canManage,
    loaded,
    repositoryId,
    request,
    retryAfterSeconds,
    settings.available,
    settings.enabled,
    workspaceId,
  ]);

  const reload = useCallback(() => {
    if (!canManage || loading || savingRef.current) return;
    if (retryAfterSeconds !== null && retryAfterSeconds > 0) return;
    setReloadToken((value) => value + 1);
  }, [canManage, loading, retryAfterSeconds]);

  return {
    settings,
    loaded,
    loading,
    saving,
    error,
    errorKind,
    retryAfterSeconds,
    update,
    reload,
  };
}

export type DraftPrSettingsController = ReturnType<typeof useDraftPrSettings>;
