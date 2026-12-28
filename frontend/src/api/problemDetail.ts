import { ApiError, type OwnershipBlockingWorkspace, type ProblemDetail } from '../types/board';
import { translate as t } from '../i18n/translate';

/**
 * The split stack checks the token before any controller runs, and its 401 names what is wrong with the token.
 * The monolith has one code for all of these. AUTH_SESSION_REVOKED belongs here too: it also covers a token from
 * before an account change, and the refresh that follows ends a session that is really over.
 */
const SPLIT_TOKEN_CODES: ReadonlySet<string> = new Set([
  'AUTH_TOKEN_EXPIRED', 'AUTH_INVALID_TOKEN', 'AUTH_SESSION_REVOKED', 'AUTH_UNKNOWN_SIGNING_KEY',
  'AUTH_UNSUPPORTED_ALGORITHM', 'AUTH_REAUTH_REQUIRED_SID',
]);

export function sessionProblemCode(code: string | undefined): string | undefined {
  return code && SPLIT_TOKEN_CODES.has(code) ? AuthErrorCode.AuthenticationRequired : code;
}

/** Machine-readable `code` values the auth module returns in its RFC 7807 bodies. */
export const AuthErrorCode = {
  AuthenticationRequired: 'AUTHENTICATION_REQUIRED',
  EmailNotVerified: 'EMAIL_NOT_VERIFIED',
  BotChallengeFailed: 'BOT_CHALLENGE_FAILED',
  BotProtectionUnavailable: 'BOT_PROTECTION_UNAVAILABLE',
  DisposableEmail: 'DISPOSABLE_EMAIL',
  EmailDomainUndeliverable: 'EMAIL_DOMAIN_UNDELIVERABLE',
  VerificationTokenInvalid: 'VERIFICATION_TOKEN_INVALID',
  VerificationTokenExpired: 'VERIFICATION_TOKEN_EXPIRED',
  ResetTokenInvalid: 'RESET_TOKEN_INVALID',
  ResetTokenExpired: 'RESET_TOKEN_EXPIRED',
  RateLimitExceeded: 'RATE_LIMIT_EXCEEDED',
  ReauthenticationFailed: 'REAUTHENTICATION_FAILED',
  WorkspaceOwnershipTransferRequired: 'WORKSPACE_OWNERSHIP_TRANSFER_REQUIRED',
  OAuthStateInvalid: 'OAUTH_STATE_INVALID',
  OAuthCancelled: 'OAUTH_CANCELLED',
  OAuthProviderUnavailable: 'OAUTH_PROVIDER_UNAVAILABLE',
  OAuthHandoffInvalid: 'OAUTH_HANDOFF_INVALID',
  GitHubEmailUnverified: 'GITHUB_EMAIL_UNVERIFIED',
  EmailDomainRejected: 'EMAIL_DOMAIN_REJECTED',
  GitHubAccountLinkRequired: 'GITHUB_ACCOUNT_LINK_REQUIRED',
  GitHubIdentityInUse: 'GITHUB_IDENTITY_IN_USE',
  GitHubAlreadyLinked: 'GITHUB_ALREADY_LINKED',
  GitHubNotLinked: 'GITHUB_NOT_LINKED',
  LastSignInMethod: 'LAST_SIGN_IN_METHOD',
  PasswordReauthRequired: 'PASSWORD_REAUTH_REQUIRED',
  InvalidCredentials: 'INVALID_CREDENTIALS',
  DatabaseBusy: 'DATABASE_BUSY',
  InvalidMfaCode: 'INVALID_MFA_CODE',
  MfaChallengeInvalid: 'MFA_CHALLENGE_INVALID',
  MfaEnrollmentInvalid: 'MFA_ENROLLMENT_INVALID',
  MfaAlreadyEnabled: 'MFA_ALREADY_ENABLED',
  MfaUnavailable: 'MFA_UNAVAILABLE',
  SessionInactive: 'SESSION_INACTIVE',
  SessionRefreshRequired: 'SESSION_REFRESH_REQUIRED',
  SessionNotFound: 'SESSION_NOT_FOUND',
  InvalidToken: 'INVALID_TOKEN',
  WorkspaceNotFound: 'WORKSPACE_NOT_FOUND',
  WorkspaceMemberNotFound: 'WORKSPACE_MEMBER_NOT_FOUND',
  AccessTokenNotFound: 'ACCESS_TOKEN_NOT_FOUND',
  InvitationNotFound: 'INVITATION_NOT_FOUND',
  UserNotFound: 'USER_NOT_FOUND',
  InvalidParameter: 'INVALID_PARAMETER',
  MalformedRequest: 'MALFORMED_REQUEST',
  AccessDenied: 'ACCESS_DENIED',
  InternalError: 'INTERNAL_ERROR',
} as const;

export type AuthErrorCode = (typeof AuthErrorCode)[keyof typeof AuthErrorCode];

// Upper bound for a server-suggested wait; anything larger is treated as malformed.
const MAX_RETRY_AFTER_SECONDS = 24 * 60 * 60;

function stringField(body: Record<string, unknown>, key: string) {
  const value = body[key];
  return typeof value === 'string' && value.length > 0 ? value : undefined;
}

function fieldErrorsFrom(value: unknown): Record<string, string> | undefined {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return undefined;
  const errors: Record<string, string> = {};
  for (const [field, message] of Object.entries(value)) {
    if (typeof message === 'string' && message.length > 0) errors[field] = message;
  }
  return Object.keys(errors).length > 0 ? errors : undefined;
}

function blockingWorkspacesFrom(value: unknown): OwnershipBlockingWorkspace[] | undefined {
  if (!Array.isArray(value)) return undefined;
  const workspaces: OwnershipBlockingWorkspace[] = [];
  for (const entry of value) {
    if (typeof entry !== 'object' || entry === null) continue;
    const { id, name, otherMembers } = entry as Record<string, unknown>;
    if (typeof id !== 'string' || id.length === 0 || typeof name !== 'string') continue;
    if (typeof otherMembers !== 'number' || !Number.isInteger(otherMembers) || otherMembers < 0) continue;
    workspaces.push({ id, name, otherMembers });
  }
  return workspaces.length > 0 ? workspaces : undefined;
}

function boundedSeconds(value: number) {
  if (!Number.isFinite(value) || value < 0 || value > MAX_RETRY_AFTER_SECONDS) return undefined;
  return Math.ceil(value);
}

/**
 * Parses an HTTP `Retry-After` header, which is either delta-seconds or an HTTP-date (RFC 9110 §10.2.3).
 * Returns whole seconds to wait, or undefined when the header is absent or malformed.
 */
export function parseRetryAfter(header: string | null | undefined, now = Date.now()): number | undefined {
  const value = header?.trim();
  if (!value) return undefined;
  if (/^\d+$/.test(value)) return boundedSeconds(Number(value));
  // HTTP-dates always name the weekday and month; this keeps Date.parse from reading "-5" as a year.
  if (!/[a-z]{3}/i.test(value)) return undefined;
  const date = Date.parse(value);
  if (Number.isNaN(date)) return undefined;
  return boundedSeconds(Math.max(0, (date - now) / 1000));
}

/**
 * Normalises an RFC 7807 body (or anything the server sent instead) into a {@link ProblemDetail}.
 * The HTTP status wins when the body omits it; `Retry-After` fills `retryAfterSeconds` when the body has none.
 */
export function parseProblemDetail(body: unknown, httpStatus: number, headers?: Headers): ProblemDetail {
  const source = typeof body === 'object' && body !== null && !Array.isArray(body) ? body as Record<string, unknown> : {};
  const bodyRetryAfter = typeof source.retryAfterSeconds === 'number' ? boundedSeconds(source.retryAfterSeconds) : undefined;
  const status = typeof source.status === 'number' && Number.isInteger(source.status) ? source.status : httpStatus;
  let code = stringField(source, 'code');
  // The auth rate limiter answers 429 without a code; give callers one stable value to branch on.
  if (!code && status === 429) code = AuthErrorCode.RateLimitExceeded;
  return {
    type: stringField(source, 'type'),
    title: stringField(source, 'title'),
    status,
    detail: stringField(source, 'detail'),
    instance: stringField(source, 'instance'),
    code,
    correlationId: stringField(source, 'correlationId'),
    retryAfterSeconds: bodyRetryAfter ?? parseRetryAfter(headers?.get('retry-after')),
    errors: fieldErrorsFrom(source.errors),
    workspaces: blockingWorkspacesFrom(source.workspaces),
  };
}

/** The gateway and the edge answer for a service that is stopped or too slow, and give no reason. */
function isUnavailable(status: number | undefined) {
  return status === 502 || status === 503 || status === 504;
}

export function problemMessage(problem: ProblemDetail, fallback?: string) {
  return problem.detail || problem.title || fallback
    || t(isUnavailable(problem.status) ? 'apiProblem.unavailable' : 'apiProblem.failed');
}

function statusMessage(status: number) {
  return isUnavailable(status) ? t('apiProblem.unavailable') : t('apiProblem.failedStatus', { status });
}

/**
 * Reads a fetch response: JSON body on success, {@link ApiError} carrying the parsed ProblemDetail otherwise.
 * `uncertain` marks failures where the server may already have applied a mutation.
 */
export async function readJsonResponse<T>(response: Response, uncertain = false): Promise<T> {
  const contentType = response.headers.get('content-type') ?? '';
  let body: unknown;
  // A 202 without a type has no body: the split stack accepts a deletion that way.
  if (response.status !== 204 && !(response.status === 202 && !contentType)) {
    if (!contentType.includes('json')) {
      if (!response.ok) {
        const problem = parseProblemDetail(undefined, response.status, response.headers);
        throw new ApiError(statusMessage(response.status), response.status, problem, uncertain);
      }
      throw new ApiError(t('apiProblem.badData'), response.status, undefined, uncertain);
    }
    try {
      body = await response.json();
    } catch {
      if (!response.ok) {
        // Empty or broken error body: keep what the status and headers still say (code for 429, Retry-After).
        const problem = parseProblemDetail(undefined, response.status, response.headers);
        throw new ApiError(statusMessage(response.status), response.status, problem, uncertain);
      }
      throw new ApiError(t('apiProblem.unreadable'), response.status, undefined, uncertain);
    }
  }
  if (!response.ok) {
    const problem = parseProblemDetail(body, response.status, response.headers);
    throw new ApiError(problemMessage(problem), response.status, problem, uncertain);
  }
  return body as T;
}

export function problemCode(reason: unknown): string | undefined {
  return reason instanceof ApiError ? reason.problem?.code : undefined;
}

export function hasProblemCode(reason: unknown, code: AuthErrorCode | string) {
  return problemCode(reason) === code;
}

export function fieldErrors(reason: unknown): Record<string, string> {
  return reason instanceof ApiError ? reason.problem?.errors ?? {} : {};
}

export function retryAfterSeconds(reason: unknown): number | undefined {
  return reason instanceof ApiError ? reason.problem?.retryAfterSeconds : undefined;
}
