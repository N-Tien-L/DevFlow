const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const OPAQUE_RE = /^[a-zA-Z0-9_-]{43}$/;
const APP_INSTALL_PATH_RE = /^\/apps\/([A-Za-z0-9][A-Za-z0-9_.-]{0,99})\/installations\/new$/;
const OAUTH_PATH = '/login/oauth/authorize';
const APP_CALLBACK_PATH = '/api/v1/gitci/github-app/callback';
const MAX_URL_LENGTH = 2048;
const MAX_LIST_SIZE = 500;

export const GITHUB_APP_RETURN_INTENTS = ['INSTALL', 'DRAFT'] as const;
export type GitHubAppReturnIntent = (typeof GITHUB_APP_RETURN_INTENTS)[number];

export const GITHUB_APP_RETURN_MAX_TTL_MS = 15 * 60_000;

export interface GitHubAppStep {
  workspaceId: string;
  url: string | null;
}

export interface GitHubAppInstallation {
  id: number;
  account: string;
}

export interface GitHubAppRepository {
  id: number;
  name: string;
}

export interface GitHubAppConnectionSelection {
  installationId: number;
  repositoryId: number;
  boardId: string;
  upgradeRepositoryId?: string;
}

export interface GitHubAppSavedConnection {
  id: string;
}

export interface GitHubAppManualConnection {
  id: string;
  callbackUrl: string;
  webhookSecret: string;
}

export interface GitHubAppReturnContext {
  workspaceId: string;
  intent: GitHubAppReturnIntent;
  actor: string;
  expiresAt: number;
  boardId?: string;
  taskId?: string;
}

interface GitHubAppStepParseOptions {
  allowNullUrl?: boolean;
  expectedWorkspaceId?: string;
  expectedOrigin?: string;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function isGitHubAppUuid(value: unknown): value is string {
  return typeof value === 'string' && UUID_RE.test(value);
}

export function isPositiveGitHubAppId(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0;
}

function isOpaque(value: unknown): value is string {
  return typeof value === 'string' && OPAQUE_RE.test(value);
}

function hasOnlyParams(params: URLSearchParams, allowed: readonly string[]): boolean {
  const seen = new Set<string>();
  let valid = true;
  params.forEach((_value, key) => {
    if (!allowed.includes(key) || seen.has(key)) {
      valid = false;
      return;
    }
    seen.add(key);
  });
  return valid && seen.size === allowed.length;
}

function isSafeRedirectUri(raw: unknown, expectedOrigin?: string): boolean {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > MAX_URL_LENGTH) return false;
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return false;
  }
  if (
    parsed.username !== '' ||
    parsed.password !== '' ||
    parsed.search !== '' ||
    parsed.hash !== '' ||
    parsed.pathname !== APP_CALLBACK_PATH
  ) {
    return false;
  }
  if (expectedOrigin) {
    let origin: URL;
    try {
      origin = new URL(expectedOrigin);
    } catch {
      return false;
    }
    return parsed.origin === origin.origin;
  }
  return parsed.protocol === 'https:' || parsed.protocol === 'http:';
}

/**
 * Accepts only the two exact GitHub authorization URLs DevFlow's backend issues:
 * an App installation URL or an OAuth authorize URL whose redirect URI is this app's callback.
 */
export function isSafeGitHubAppAuthorizationUrl(
  raw: unknown,
  expectedOrigin?: string,
): raw is string {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > MAX_URL_LENGTH) return false;
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return false;
  }
  if (
    parsed.protocol !== 'https:' ||
    parsed.hostname.toLowerCase() !== 'github.com' ||
    parsed.port !== '' ||
    parsed.username !== '' ||
    parsed.password !== '' ||
    parsed.hash !== ''
  ) {
    return false;
  }

  if (APP_INSTALL_PATH_RE.test(parsed.pathname)) {
    if (!hasOnlyParams(parsed.searchParams, ['state'])) return false;
    return isOpaque(parsed.searchParams.get('state'));
  }

  if (parsed.pathname !== OAUTH_PATH) return false;
  if (!hasOnlyParams(parsed.searchParams, [
    'client_id',
    'redirect_uri',
    'code_challenge_method',
    'code_challenge',
    'state',
  ])) {
    return false;
  }
  const clientId = parsed.searchParams.get('client_id');
  return typeof clientId === 'string' &&
    /^[A-Za-z0-9._-]{1,128}$/.test(clientId) &&
    parsed.searchParams.get('code_challenge_method') === 'S256' &&
    isOpaque(parsed.searchParams.get('code_challenge')) &&
    isOpaque(parsed.searchParams.get('state')) &&
    isSafeRedirectUri(parsed.searchParams.get('redirect_uri'), expectedOrigin);
}

export function requireSafeGitHubAppAuthorizationUrl(
  raw: unknown,
  expectedOrigin?: string,
): string {
  if (!isSafeGitHubAppAuthorizationUrl(raw, expectedOrigin)) {
    throw new Error('Invalid GitHub App authorization URL.');
  }
  return new URL(raw).toString();
}

export function parseGitHubAppStep(
  raw: unknown,
  options: GitHubAppStepParseOptions = {},
): GitHubAppStep | null {
  if (!isRecord(raw) || !isGitHubAppUuid(raw.workspaceId)) return null;
  if (options.expectedWorkspaceId && raw.workspaceId !== options.expectedWorkspaceId) return null;
  if (raw.url === null) {
    if (!options.allowNullUrl) return null;
    return { workspaceId: raw.workspaceId, url: null };
  }
  if (!isSafeGitHubAppAuthorizationUrl(raw.url, options.expectedOrigin)) return null;
  return {
    workspaceId: raw.workspaceId,
    url: new URL(raw.url).toString(),
  };
}

export function parseGitHubAppInstallations(raw: unknown): GitHubAppInstallation[] | null {
  if (!Array.isArray(raw) || raw.length > MAX_LIST_SIZE) return null;
  const installations: GitHubAppInstallation[] = [];
  for (const item of raw) {
    if (
      !isRecord(item) ||
      !isPositiveGitHubAppId(item.id) ||
      typeof item.account !== 'string' ||
      !/^[A-Za-z0-9-]{1,100}$/.test(item.account)
    ) {
      return null;
    }
    installations.push({ id: item.id, account: item.account });
  }
  return installations;
}

function isCanonicalRepositoryName(value: unknown): value is string {
  if (typeof value !== 'string' || value.length < 3 || value.length > 140) return false;
  const match = /^([A-Za-z0-9_.-]{1,100})\/([A-Za-z0-9_.-]{1,100})$/.exec(value);
  if (!match) return false;
  const [, owner, repository] = match;
  return owner !== '.' && owner !== '..' && repository !== '.' && repository !== '..';
}

export function parseGitHubAppRepositories(raw: unknown): GitHubAppRepository[] | null {
  if (!Array.isArray(raw) || raw.length > MAX_LIST_SIZE) return null;
  const repositories: GitHubAppRepository[] = [];
  for (const item of raw) {
    if (
      !isRecord(item) ||
      !isPositiveGitHubAppId(item.id) ||
      !isCanonicalRepositoryName(item.name)
    ) {
      return null;
    }
    repositories.push({ id: item.id, name: item.name });
  }
  return repositories;
}

export function parseGitHubAppSavedConnection(raw: unknown): GitHubAppSavedConnection | null {
  if (!isRecord(raw) || !isGitHubAppUuid(raw.id)) return null;
  return { id: raw.id };
}

function isSafeManualCallbackUrl(raw: unknown, repositoryId: string): raw is string {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > MAX_URL_LENGTH) return false;
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return false;
  }
  return parsed.protocol === 'https:' &&
    parsed.username === '' &&
    parsed.password === '' &&
    parsed.hash === '' &&
    parsed.pathname === '/api/v1/gitci/webhook/github' &&
    hasOnlyParams(parsed.searchParams, ['repositoryId']) &&
    parsed.searchParams.get('repositoryId') === repositoryId;
}

export function parseGitHubAppManualConnection(raw: unknown): GitHubAppManualConnection | null {
  if (
    !isRecord(raw) ||
    !isGitHubAppUuid(raw.id) ||
    !isSafeManualCallbackUrl(raw.callbackUrl, raw.id) ||
    !isOpaque(raw.webhookSecret)
  ) {
    return null;
  }
  return {
    id: raw.id,
    callbackUrl: raw.callbackUrl,
    webhookSecret: raw.webhookSecret,
  };
}

const RETURN_CONTEXT_KEYS: ReadonlySet<string> = new Set([
  'boardId',
  'taskId',
  'workspaceId',
  'intent',
  'actor',
  'expiresAt',
]);

export function isGitHubAppReturnIntent(value: unknown): value is GitHubAppReturnIntent {
  return typeof value === 'string' &&
    (GITHUB_APP_RETURN_INTENTS as readonly string[]).includes(value);
}

export function parseGitHubAppReturnContext(
  raw: unknown,
  expectedActorId: string,
  now = Date.now(),
): GitHubAppReturnContext | null {
  if (!isRecord(raw)) return null;
  for (const key of Object.keys(raw)) {
    if (!RETURN_CONTEXT_KEYS.has(key)) return null;
  }
  if (
    !isGitHubAppUuid(raw.workspaceId) ||
    !isGitHubAppUuid(raw.actor) ||
    !isGitHubAppReturnIntent(raw.intent) ||
    !Number.isSafeInteger(raw.expiresAt)
  ) {
    return null;
  }
  if (raw.actor !== expectedActorId) return null;
  const ttl = (raw.expiresAt as number) - now;
  if (ttl <= 0 || ttl > GITHUB_APP_RETURN_MAX_TTL_MS) return null;

  if (raw.intent === 'DRAFT') {
    if (!isGitHubAppUuid(raw.boardId) || !isGitHubAppUuid(raw.taskId)) return null;
    return {
      workspaceId: raw.workspaceId,
      intent: 'DRAFT',
      actor: raw.actor,
      expiresAt: raw.expiresAt as number,
      boardId: raw.boardId,
      taskId: raw.taskId,
    };
  }

  if (raw.taskId !== undefined) return null;
  const rawBoardId = raw.boardId;
  let boardId: string | undefined;
  if (rawBoardId !== undefined) {
    if (!isGitHubAppUuid(rawBoardId)) return null;
    boardId = rawBoardId;
  }
  const context: GitHubAppReturnContext = {
    workspaceId: raw.workspaceId,
    intent: 'INSTALL',
    actor: raw.actor,
    expiresAt: raw.expiresAt as number,
  };
  if (boardId !== undefined) context.boardId = boardId;
  return context;
}
