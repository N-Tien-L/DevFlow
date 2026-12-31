import { useCallback, useEffect, useRef, useState } from 'react';
import type { ApiRequest } from '../api/boardApi';
import {
  GITHUB_APP_RETURN_STORAGE_KEY,
  beginGitHubAppInstallation,
  clearGitHubAppReturnContext,
  fetchGitHubAppInstallations,
  fetchGitHubAppRepositories,
  readGitHubAppReturnContext,
  recoverGitHubAppReturn,
  redirectToGitHubAppUrl,
  rollbackGitHubAppConnectionToManual,
  saveGitHubAppConnection,
  type GitHubAppNavigate,
} from '../api/githubAppApi';
import {
  problemCode,
  retryAfterSeconds as problemRetryAfterSeconds,
} from '../api/problemDetail';
import { ApiError } from '../types/board';
import {
  GITHUB_CONNECTION_STATUSES,
  isSafeCallbackUrl,
  type GitHubConnectionStatus,
  type GitHubRepositoryConnection,
} from '../types/gitci';
import {
  isGitHubAppUuid,
  isPositiveGitHubAppId,
  type GitHubAppConnectionSelection,
  type GitHubAppInstallation,
  type GitHubAppManualConnection,
  type GitHubAppRepository,
} from '../types/githubApp';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const APP_STATUS_RE = /^[A-Z][A-Z0-9_]{0,39}$/;
const MANAGER_ERROR = 'Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý GitHub App.';
const SCOPE_ERROR = 'Phiên làm việc hiện tại không hợp lệ. Hãy tải lại trang.';

export type RepositoryConnectionMode = 'MANUAL' | 'APP';

export interface RepositoryConnection extends Omit<GitHubRepositoryConnection, 'status'> {
  status: string;
  connectionMode: RepositoryConnectionMode;
  appAccess: string | null;
  removalPending: boolean;
  draftEnabled: boolean;
}

interface BusyState {
  starting: boolean;
  installations: boolean;
  repositories: boolean;
  saving: boolean;
  rollback: boolean;
}

interface UseGitHubAppConnectionOptions {
  request: ApiRequest;
  workspaceId: string;
  actorId: string;
  canManage: boolean;
  navigate?: GitHubAppNavigate;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isNonNegativeInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function isManualStatus(value: unknown): value is GitHubConnectionStatus {
  return typeof value === 'string' &&
    (GITHUB_CONNECTION_STATUSES as readonly string[]).includes(value);
}

function isSafeAppCallbackUrl(raw: unknown): raw is string {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > 2048) return false;
  try {
    const parsed = new URL(raw);
    return parsed.protocol === 'https:' &&
      parsed.username === '' &&
      parsed.password === '' &&
      parsed.search === '' &&
      parsed.hash === '' &&
      parsed.pathname === '/api/v1/gitci/webhook/github-app';
  } catch {
    return false;
  }
}

function readMode(raw: Record<string, unknown>): RepositoryConnectionMode | null {
  if (raw.connectionMode === 'APP' || raw.connectionMode === 'MANUAL') {
    return raw.connectionMode;
  }
  if (raw.connectionMode !== undefined && raw.connectionMode !== null) return null;
  if (typeof raw.status === 'string' && !isManualStatus(raw.status)) return 'APP';
  if (typeof raw.appAccess === 'string') return 'APP';
  if (isSafeAppCallbackUrl(raw.callbackUrl)) return 'APP';
  return 'MANUAL';
}

function parseConnection(raw: unknown): RepositoryConnection | null {
  if (!isRecord(raw)) return null;
  const mode = readMode(raw);
  if (!mode) return null;
  if (
    typeof raw.id !== 'string' || !UUID_RE.test(raw.id) ||
    typeof raw.workspaceId !== 'string' || !UUID_RE.test(raw.workspaceId) ||
    (raw.boardId != null && typeof raw.boardId !== 'string') ||
    typeof raw.repository !== 'string' || raw.repository.length === 0 || raw.repository.length > 140 ||
    typeof raw.repositoryUrl !== 'string' || !raw.repositoryUrl.startsWith('https://github.com/') ||
    typeof raw.verified !== 'boolean' ||
    typeof raw.managedSecret !== 'boolean' ||
    !isNonNegativeInt(raw.recentFailureCount)
  ) {
    return null;
  }

  const status = raw.status;
  if (mode === 'MANUAL') {
    if (!isManualStatus(status)) return null;
  } else if (typeof status !== 'string' || !APP_STATUS_RE.test(status)) {
    return null;
  }

  const lastDeliveryAt = raw.lastDeliveryAt == null
    ? null
    : typeof raw.lastDeliveryAt === 'string' ? raw.lastDeliveryAt : null;
  const previousSecretValidUntil = raw.previousSecretValidUntil == null
    ? null
    : typeof raw.previousSecretValidUntil === 'string' ? raw.previousSecretValidUntil : null;

  const removalPending = raw.removalPending === undefined ? false : raw.removalPending;
  const draftEnabled = raw.draftEnabled === undefined ? false : raw.draftEnabled;
  if (typeof removalPending !== 'boolean' || typeof draftEnabled !== 'boolean') return null;

  let appAccess: string | null = null;
  if (raw.appAccess != null) {
    if (typeof raw.appAccess !== 'string' || !APP_STATUS_RE.test(raw.appAccess)) return null;
    appAccess = raw.appAccess;
  } else if (mode === 'APP' && typeof status === 'string') {
    appAccess = status;
  }

  let callbackUrl: string | null = null;
  if (mode === 'APP') {
    callbackUrl = isSafeAppCallbackUrl(raw.callbackUrl) ? raw.callbackUrl : null;
  } else {
    callbackUrl = isSafeCallbackUrl(raw.callbackUrl) ? raw.callbackUrl : null;
  }

  return {
    id: raw.id,
    workspaceId: raw.workspaceId,
    boardId: typeof raw.boardId === 'string' ? raw.boardId : null,
    repository: raw.repository,
    repositoryUrl: raw.repositoryUrl,
    callbackUrl,
    status,
    verified: raw.verified,
    managedSecret: raw.managedSecret,
    lastDeliveryAt,
    recentFailureCount: raw.recentFailureCount,
    previousSecretValidUntil,
    connectionMode: mode,
    appAccess,
    removalPending,
    draftEnabled,
  };
}

/** Validates the complete raw response while preserving fields stripped by the legacy parser. */
export function parseRepositoryConnections(raw: unknown): RepositoryConnection[] {
  if (!isRecord(raw) || !Array.isArray(raw.repositories)) return [];
  const parsed: RepositoryConnection[] = [];
  for (const item of raw.repositories) {
    const connection = parseConnection(item);
    if (connection) parsed.push(connection);
  }
  return parsed;
}

function extendManualConnection(connection: GitHubRepositoryConnection): RepositoryConnection {
  return {
    ...connection,
    connectionMode: 'MANUAL',
    appAccess: null,
    removalPending: false,
    draftEnabled: false,
  };
}

interface MappedGitHubAppError {
  message: string;
  retryAfterSeconds?: number;
  configurationUnavailable?: boolean;
}

function appendRetry(message: string, retryAfterSeconds?: number): string {
  return retryAfterSeconds && retryAfterSeconds > 0
    ? `${message} Thử lại sau ${retryAfterSeconds} giây.`
    : message;
}

function mapGitHubAppError(reason: unknown): MappedGitHubAppError {
  const status = reason instanceof ApiError ? reason.status : 0;
  const code = problemCode(reason) ?? '';
  const retryAfter = problemRetryAfterSeconds(reason);
  const boundedRetry = retryAfter && retryAfter > 0 ? retryAfter : undefined;

  if (
    code === 'GITHUB_APP_DISABLED' ||
    code.includes('CALLBACK_URL_UNAVAILABLE') ||
    code.includes('HTTPS')
  ) {
    return {
      message: 'GitHub App chưa khả dụng vì cấu hình HTTPS công khai chưa hợp lệ. Hãy dùng webhook thủ công.',
      configurationUnavailable: true,
    };
  }
  if (code === 'GITHUB_MANUAL_RECOVERY_UNAVAILABLE') {
    return {
      message: 'Chưa thể chuyển về webhook thủ công vì thiếu cấu hình URL công khai hợp lệ.',
    };
  }
  if (code === 'WORKSPACE_ADMIN_REQUIRED' || status === 403) {
    return {
      message: 'Quyền truy cập GitHub App bị từ chối hoặc đã thay đổi. Hãy bắt đầu lại cài đặt.',
    };
  }
  if (status === 429 || code.includes('RATE_LIMIT')) {
    return {
      message: appendRetry('GitHub đang giới hạn yêu cầu. Chưa có thay đổi nào được thực hiện.', boundedRetry),
      retryAfterSeconds: boundedRetry,
    };
  }
  if (code === 'GITHUB_CONNECTION_CONFLICT') {
    return {
      message: 'Repository hoặc board đã được kết nối. Hãy kiểm tra lại lựa chọn hiện tại.',
    };
  }
  if (status === 409 || status === 410 || code === 'GITHUB_APP_RESTART_REQUIRED' || code.includes('INVALID') || code.includes('STALE')) {
    return {
      message: 'Yêu cầu cài đặt đã hết hạn hoặc không còn hợp lệ. Hãy bắt đầu lại cài đặt.',
    };
  }
  if (status >= 500 || status === 0) {
    return {
      message: appendRetry('GitHub tạm thời không khả dụng. Chưa có thay đổi nào được thực hiện.', boundedRetry),
      retryAfterSeconds: boundedRetry,
    };
  }
  return {
    message: 'Không thể hoàn tất thao tác GitHub App. Hãy thử lại từ đầu nếu phiên đã hết hạn.',
  };
}

function shouldClearReturnContext(reason: unknown): boolean {
  const status = reason instanceof ApiError ? reason.status : 0;
  const code = problemCode(reason) ?? '';
  return status === 400 || status === 401 || status === 403 || status === 404 ||
    status === 409 || status === 410 ||
    /INVALID|STALE|DENIED|CANCEL|EXPIRED/.test(code);
}

function hasStoredReturnContext(): boolean {
  try {
    return typeof window !== 'undefined' &&
      Boolean(window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY));
  } catch {
    return false;
  }
}

export function useGitHubAppConnection({
  request,
  workspaceId,
  actorId,
  canManage,
  navigate = redirectToGitHubAppUrl,
}: UseGitHubAppConnectionOptions) {
  const [connections, setConnections] = useState<RepositoryConnection[]>([]);
  const [installations, setInstallations] = useState<GitHubAppInstallation[]>([]);
  const [repositories, setRepositories] = useState<GitHubAppRepository[]>([]);
  const [installationsLoaded, setInstallationsLoaded] = useState(false);
  const [repositoriesLoaded, setRepositoriesLoaded] = useState(false);
  const [loadingInstallations, setLoadingInstallations] = useState(false);
  const [loadingRepositories, setLoadingRepositories] = useState(false);
  const [startingInstallation, setStartingInstallation] = useState(false);
  const [saving, setSaving] = useState(false);
  const [rollingBackId, setRollingBackId] = useState<string | null>(null);
  const [retryAfterSeconds, setRetryAfterSecondsState] = useState<number | null>(null);
  const [appUnavailable, setAppUnavailable] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const scopeKey = `${workspaceId}|${actorId}`;
  const scopeRef = useRef(scopeKey);
  scopeRef.current = scopeKey;
  const controllersRef = useRef<Set<AbortController>>(new Set());
  const busyRef = useRef<BusyState>({
    starting: false,
    installations: false,
    repositories: false,
    saving: false,
    rollback: false,
  });

  const trackController = useCallback(() => {
    const controller = new AbortController();
    controllersRef.current.add(controller);
    return controller;
  }, []);

  const releaseController = useCallback((controller: AbortController) => {
    controllersRef.current.delete(controller);
  }, []);

  useEffect(() => {
    const controllers = controllersRef.current;
    busyRef.current = {
      starting: false,
      installations: false,
      repositories: false,
      saving: false,
      rollback: false,
    };
    setConnections([]);
    setInstallations([]);
    setRepositories([]);
    setInstallationsLoaded(false);
    setRepositoriesLoaded(false);
    setLoadingInstallations(false);
    setLoadingRepositories(false);
    setStartingInstallation(false);
    setSaving(false);
    setRollingBackId(null);
    setRetryAfterSecondsState(null);
    setAppUnavailable(false);
    setError(null);
    setNotice(null);
    return () => {
      controllers.forEach((controller) => controller.abort());
      controllers.clear();
    };
  }, [scopeKey]);

  useEffect(() => {
    if (retryAfterSeconds === null || retryAfterSeconds <= 0) return undefined;
    const timer = setTimeout(() => {
      setRetryAfterSecondsState((value) =>
        value !== null && value > 1 ? value - 1 : null);
    }, 1000);
    return () => clearTimeout(timer);
  }, [retryAfterSeconds]);

  const ensureManager = useCallback(() => {
    if (!canManage) {
      setError(MANAGER_ERROR);
      return false;
    }
    if (!isGitHubAppUuid(workspaceId) || !isGitHubAppUuid(actorId)) {
      setError(SCOPE_ERROR);
      return false;
    }
    return true;
  }, [actorId, canManage, workspaceId]);

  const applyFailure = useCallback((reason: unknown) => {
    const mapped = mapGitHubAppError(reason);
    setError(mapped.message);
    setRetryAfterSecondsState(mapped.retryAfterSeconds ?? null);
    if (mapped.configurationUnavailable) setAppUnavailable(true);
  }, []);

  const loadConnections = useCallback(async (signal?: AbortSignal): Promise<RepositoryConnection[]> => {
    const scope = scopeRef.current;
    const internal = signal ? null : trackController();
    const activeSignal = signal ?? internal!.signal;
    try {
      const raw = await request<unknown>(
        `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/repositories`,
        { signal: activeSignal },
      );
      if (activeSignal.aborted || scopeRef.current !== scope) return [];
      const parsed = parseRepositoryConnections(raw);
      if (!isRecord(raw) || !Array.isArray(raw.repositories) || parsed.length !== raw.repositories.length ||
          parsed.some((connection) => connection.workspaceId !== workspaceId)) {
        throw new Error('Máy chủ trả về danh sách kết nối không hợp lệ.');
      }
      setConnections(parsed);
      return parsed;
    } finally {
      if (internal) releaseController(internal);
    }
  }, [releaseController, request, trackController, workspaceId]);

  const addConnection = useCallback((connection: GitHubRepositoryConnection) => {
    const extended = extendManualConnection(connection);
    setConnections((current) => {
      if (current.some((item) => item.id === extended.id)) {
        return current.map((item) => item.id === extended.id ? { ...item, ...extended } : item);
      }
      return [...current, extended];
    });
  }, []);

  const applyConnection = useCallback((connection: GitHubRepositoryConnection) => {
    setConnections((current) =>
      current.map((item) =>
        item.id === connection.id
          ? {
              ...item,
              ...connection,
              connectionMode: item.connectionMode,
              appAccess: item.appAccess,
              removalPending: item.removalPending,
              draftEnabled: item.draftEnabled,
            }
          : item));
  }, []);

  const clearRepositories = useCallback(() => {
    setRepositories([]);
    setRepositoriesLoaded(false);
  }, []);

  const loadAuthorizedInstallations = useCallback(async () => {
    if (!ensureManager()) return;
    if (retryAfterSeconds !== null && retryAfterSeconds > 0) return;
    if (busyRef.current.installations) return;

    busyRef.current.installations = true;
    setLoadingInstallations(true);
    setInstallations([]);
    setInstallationsLoaded(false);
    clearRepositories();
    setError(null);
    setNotice(null);
    const scope = scopeRef.current;
    const controller = trackController();

    try {
      const hadStored = hasStoredReturnContext();
      const context = readGitHubAppReturnContext(actorId);
      if (hadStored && !context) {
        setError('Phiên cài đặt GitHub App đã hết hạn. Hãy bắt đầu lại cài đặt.');
        return;
      }
      if (context && context.intent === 'INSTALL') {
        if (context.workspaceId !== workspaceId) {
          setError('Phiên ủy quyền GitHub thuộc workspace khác. Hãy bắt đầu lại trong workspace này.');
          return;
        }
        try {
          const recovered = await recoverGitHubAppReturn(request, context, controller.signal);
          if (controller.signal.aborted || scopeRef.current !== scope) return;
          if (recovered.redirectUrl) {
            navigate(recovered.redirectUrl);
            return;
          }
          clearGitHubAppReturnContext();
          setNotice('Đã xác minh quyền GitHub App. Có thể chọn installation bên dưới.');
        } catch (reason) {
          if (controller.signal.aborted || scopeRef.current !== scope) return;
          if (shouldClearReturnContext(reason)) clearGitHubAppReturnContext();
          applyFailure(reason);
          return;
        }
      }

      const list = await fetchGitHubAppInstallations(request, workspaceId, controller.signal);
      if (controller.signal.aborted || scopeRef.current !== scope) return;
      setInstallations(list);
      setInstallationsLoaded(true);
      setAppUnavailable(false);
      setRetryAfterSecondsState(null);
    } catch (reason) {
      if (controller.signal.aborted || scopeRef.current !== scope) return;
      applyFailure(reason);
    } finally {
      releaseController(controller);
      if (scopeRef.current === scope) {
        busyRef.current.installations = false;
        setLoadingInstallations(false);
      }
    }
  }, [
    actorId,
    applyFailure,
    clearRepositories,
    ensureManager,
    navigate,
    releaseController,
    request,
    retryAfterSeconds,
    trackController,
    workspaceId,
  ]);

  const loadRepositories = useCallback(async (installationId: number) => {
    if (!ensureManager()) return;
    if (retryAfterSeconds !== null && retryAfterSeconds > 0) return;
    if (!isPositiveGitHubAppId(installationId)) {
      setError('Installation GitHub không hợp lệ.');
      return;
    }
    if (busyRef.current.repositories) return;

    busyRef.current.repositories = true;
    setLoadingRepositories(true);
    clearRepositories();
    setError(null);
    const scope = scopeRef.current;
    const controller = trackController();
    try {
      const list = await fetchGitHubAppRepositories(
        request,
        workspaceId,
        installationId,
        controller.signal,
      );
      if (controller.signal.aborted || scopeRef.current !== scope) return;
      setRepositories(list);
      setRepositoriesLoaded(true);
      setRetryAfterSecondsState(null);
    } catch (reason) {
      if (controller.signal.aborted || scopeRef.current !== scope) return;
      applyFailure(reason);
    } finally {
      releaseController(controller);
      if (scopeRef.current === scope) {
        busyRef.current.repositories = false;
        setLoadingRepositories(false);
      }
    }
  }, [
    applyFailure,
    clearRepositories,
    ensureManager,
    releaseController,
    request,
    retryAfterSeconds,
    trackController,
    workspaceId,
  ]);

  const startInstallation = useCallback(async (existing = false) => {
    if (!ensureManager()) return;
    if (retryAfterSeconds !== null && retryAfterSeconds > 0) return;
    if (busyRef.current.starting) return;

    busyRef.current.starting = true;
    setStartingInstallation(true);
    setError(null);
    setNotice(null);
    const scope = scopeRef.current;
    const controller = trackController();
    try {
      await beginGitHubAppInstallation(
        request,
        { actorId, workspaceId, existing },
        controller.signal,
        navigate,
      );
      if (!controller.signal.aborted && scopeRef.current === scope) {
        setRetryAfterSecondsState(null);
      }
    } catch (reason) {
      if (controller.signal.aborted || scopeRef.current !== scope) return;
      applyFailure(reason);
    } finally {
      releaseController(controller);
      if (scopeRef.current === scope) {
        busyRef.current.starting = false;
        setStartingInstallation(false);
      }
    }
  }, [
    actorId,
    applyFailure,
    ensureManager,
    navigate,
    releaseController,
    request,
    retryAfterSeconds,
    trackController,
    workspaceId,
  ]);

  const saveConnection = useCallback(async (selection: GitHubAppConnectionSelection): Promise<boolean> => {
    if (!ensureManager()) return false;
    if (retryAfterSeconds !== null && retryAfterSeconds > 0) return false;
    if (busyRef.current.saving) return false;

    busyRef.current.saving = true;
    setSaving(true);
    setError(null);
    setNotice(null);
    const scope = scopeRef.current;
    const controller = trackController();
    try {
      const saved = await saveGitHubAppConnection(request, workspaceId, selection, controller.signal);
      if (controller.signal.aborted || scopeRef.current !== scope) return false;
      setInstallations([]);
      setInstallationsLoaded(false);
      clearRepositories();
      setNotice(selection.upgradeRepositoryId
        ? 'Đã nâng cấp sang GitHub App. Bạn có thể gỡ webhook thủ công cũ của repository trên GitHub.'
        : 'Đã lưu kết nối GitHub App.');
      setRetryAfterSecondsState(null);
      try {
        await loadConnections(controller.signal);
      } catch {
        if (!controller.signal.aborted && scopeRef.current === scope) {
          setConnections((current) => current.filter((item) => item.id !== saved.id));
          setError('Đã lưu kết nối nhưng chưa thể tải lại danh sách. Hãy làm mới trạng thái kết nối.');
        }
      }
      return !controller.signal.aborted && scopeRef.current === scope;
    } catch (reason) {
      if (controller.signal.aborted || scopeRef.current !== scope) return false;
      applyFailure(reason);
      return false;
    } finally {
      releaseController(controller);
      if (scopeRef.current === scope) {
        busyRef.current.saving = false;
        setSaving(false);
      }
    }
  }, [
    applyFailure,
    clearRepositories,
    ensureManager,
    loadConnections,
    releaseController,
    request,
    retryAfterSeconds,
    trackController,
    workspaceId,
  ]);

  const rollbackToManual = useCallback(async (repositoryId: string): Promise<GitHubAppManualConnection | null> => {
    if (!ensureManager()) return null;
    if (retryAfterSeconds !== null && retryAfterSeconds > 0) return null;
    if (busyRef.current.rollback) return null;
    if (!isGitHubAppUuid(repositoryId)) {
      setError('Repository không hợp lệ.');
      return null;
    }

    busyRef.current.rollback = true;
    setRollingBackId(repositoryId);
    setError(null);
    setNotice(null);
    const scope = scopeRef.current;
    const controller = trackController();
    try {
      const manual = await rollbackGitHubAppConnectionToManual(
        request,
        workspaceId,
        repositoryId,
        controller.signal,
      );
      if (controller.signal.aborted || scopeRef.current !== scope) return null;
      setConnections((current) =>
        current.map((item) =>
          item.id === repositoryId
            ? {
                ...item,
                callbackUrl: manual.callbackUrl,
                status: 'PENDING',
                verified: false,
                managedSecret: true,
                previousSecretValidUntil: null,
                lastDeliveryAt: null,
                recentFailureCount: 0,
                connectionMode: 'MANUAL',
                appAccess: null,
                removalPending: true,
                draftEnabled: false,
              }
            : item));
      setNotice('Đã chuyển kết nối về webhook thủ công. Hãy lưu secret một lần và làm theo hướng dẫn gỡ quyền App.');
      setRetryAfterSecondsState(null);
      try {
        await loadConnections(controller.signal);
        if (controller.signal.aborted || scopeRef.current !== scope) return null;
        setConnections((current) =>
          current.map((item) =>
            item.id === repositoryId && item.connectionMode === 'MANUAL'
              ? { ...item, lastDeliveryAt: null, recentFailureCount: 0 }
              : item));
      } catch {
        if (controller.signal.aborted || scopeRef.current !== scope) return null;
        setError('Đã chuyển về webhook thủ công nhưng chưa thể tải lại trạng thái mới nhất. Hãy làm mới trạng thái kết nối.');
      }
      return manual;
    } catch (reason) {
      if (controller.signal.aborted || scopeRef.current !== scope) return null;
      applyFailure(reason);
      return null;
    } finally {
      releaseController(controller);
      if (scopeRef.current === scope) {
        busyRef.current.rollback = false;
        setRollingBackId(null);
      }
    }
  }, [
    applyFailure,
    ensureManager,
    loadConnections,
    releaseController,
    request,
    retryAfterSeconds,
    trackController,
    workspaceId,
  ]);

  return {
    connections,
    installations,
    repositories,
    installationsLoaded,
    repositoriesLoaded,
    loadingInstallations,
    loadingRepositories,
    startingInstallation,
    saving,
    rollingBackId,
    retryAfterSeconds,
    appUnavailable,
    error,
    notice,
    loadConnections,
    addConnection,
    applyConnection,
    clearRepositories,
    loadAuthorizedInstallations,
    loadRepositories,
    startInstallation,
    saveConnection,
    rollbackToManual,
  };
}

export type GitHubAppConnectionController = ReturnType<typeof useGitHubAppConnection>;
