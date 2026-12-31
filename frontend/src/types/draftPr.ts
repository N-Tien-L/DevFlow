import { isGitHubAppUuid } from './githubApp';

export const MAX_DRAFT_PATCH_FILES = 10;
export const MAX_DRAFT_PATCH_BYTES = 100_000;

export const DRAFT_PR_STAGES = [
  'CLAIMED',
  'TREE_PENDING',
  'TREE_READY',
  'COMMIT_PENDING',
  'COMMIT_READY',
  'REF_PENDING',
  'REF_READY',
  'PR_PENDING',
  'PR_READY',
  'SUCCEEDED',
  'RECONCILIATION_REQUIRED',
] as const;
export type DraftPrStage = (typeof DRAFT_PR_STAGES)[number];

export interface DraftPrSettings {
  enabled: boolean;
  available: boolean;
  optInRevision: number;
}

export interface DraftPrPreview {
  id: string;
  digest: string;
  diff: string;
  files: string[];
  branch: string;
  baseSha: string;
  expiresAt: string;
}

export interface DraftPrPublishView {
  operationId: string;
  previewId: string;
  stage: DraftPrStage;
  pullRequestNumber: number | null;
  pullRequestUrl: string | null;
  succeeded: boolean;
  canStartNewPreview?: boolean;
  resolutionRequired?: boolean;
  baseDrift?: boolean;
}

export interface LatestDraftPr {
  previewId: string;
  operation: DraftPrPublishView | null;
  digest: string | null;
  expiresAt: string;
  canStartNewPreview?: boolean;
  resolutionRequired?: boolean;
  priorOperation?: DraftPrPublishView | null;
}

const UTC_INSTANT_RE = /^\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z$/;
const DIGEST_RE = /^[0-9a-f]{64}$/;
const BASE_SHA_RE = /^(?:[0-9a-f]{40}|[0-9a-f]{64})$/;
const PULL_REQUEST_PATH_RE = /^\/([A-Za-z0-9_.-]+)\/([A-Za-z0-9_.-]+)\/pull\/([1-9][0-9]*)$/;
const UTF8 = new TextEncoder();

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function hasDisallowedControlCharacter(value: string, maxCode: number): boolean {
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code <= maxCode || code === 0x7f) return true;
  }
  return false;
}

function isNonNegativeSafeInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function isPositiveSafeInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0;
}

function isUtcInstant(value: unknown): value is string {
  if (typeof value !== 'string' || !UTC_INSTANT_RE.test(value)) return false;
  const time = Date.parse(value);
  return Number.isFinite(time) && new Date(time).toISOString().slice(0, 10) === value.slice(0, 10);
}

function isDraftPrStage(value: unknown): value is DraftPrStage {
  return typeof value === 'string' &&
    (DRAFT_PR_STAGES as readonly string[]).includes(value);
}

function isSafeBranch(value: unknown): value is string {
  return typeof value === 'string' &&
    value.length > 0 &&
    value.length <= 255 &&
    !hasDisallowedControlCharacter(value, 0x20) &&
    !value.includes('..');
}

function isSafePatchPath(value: unknown): value is string {
  if (
    typeof value !== 'string' ||
    value.length === 0 ||
    value.length > 1024 ||
    hasDisallowedControlCharacter(value, 0x1f) ||
    value.startsWith('/') ||
    value.includes('\\')
  ) {
    return false;
  }
  return value.split('/').every((part) => part.length > 0 && part !== '.' && part !== '..');
}

export function isDraftPrDigest(value: unknown): value is string {
  return typeof value === 'string' && DIGEST_RE.test(value);
}

export function parseDraftPrSettings(raw: unknown): DraftPrSettings | null {
  if (
    !isRecord(raw) ||
    typeof raw.enabled !== 'boolean' ||
    typeof raw.available !== 'boolean' ||
    !isNonNegativeSafeInt(raw.optInRevision)
  ) {
    return null;
  }
  return {
    enabled: raw.enabled,
    available: raw.available,
    optInRevision: raw.optInRevision,
  };
}

export function parseDraftPrPreview(raw: unknown): DraftPrPreview | null {
  if (
    !isRecord(raw) ||
    !isGitHubAppUuid(raw.id) ||
    !isDraftPrDigest(raw.digest) ||
    typeof raw.diff !== 'string' ||
    raw.diff.length === 0 ||
    UTF8.encode(raw.diff).length > MAX_DRAFT_PATCH_BYTES ||
    !Array.isArray(raw.files) ||
    raw.files.length === 0 ||
    raw.files.length > MAX_DRAFT_PATCH_FILES ||
    !isSafeBranch(raw.branch) ||
    typeof raw.baseSha !== 'string' ||
    !BASE_SHA_RE.test(raw.baseSha) ||
    !isUtcInstant(raw.expiresAt)
  ) {
    return null;
  }

  const files: string[] = [];
  const seen = new Set<string>();
  for (const item of raw.files) {
    if (!isSafePatchPath(item) || seen.has(item)) return null;
    seen.add(item);
    files.push(item);
  }

  return {
    id: raw.id,
    digest: raw.digest,
    diff: raw.diff,
    files,
    branch: raw.branch,
    baseSha: raw.baseSha,
    expiresAt: raw.expiresAt,
  };
}

export function isDraftPrPreviewExpired(preview: DraftPrPreview, now = Date.now()): boolean {
  return Date.parse(preview.expiresAt) <= now;
}

export function parseVerifiedDraftPrUrl(
  raw: unknown,
  expectedNumber?: number,
): string | null {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > 2048) return null;
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return null;
  }
  if (
    parsed.protocol !== 'https:' ||
    parsed.hostname.toLowerCase() !== 'github.com' ||
    parsed.port !== '' ||
    parsed.username !== '' ||
    parsed.password !== '' ||
    parsed.search !== '' ||
    parsed.hash !== ''
  ) {
    return null;
  }
  const match = PULL_REQUEST_PATH_RE.exec(parsed.pathname);
  if (!match) return null;
  const [, owner, repository, rawNumber] = match;
  if (owner === '.' || owner === '..' || repository === '.' || repository === '..') return null;
  const number = Number(rawNumber);
  if (!Number.isSafeInteger(number) || number <= 0) return null;
  if (expectedNumber !== undefined && number !== expectedNumber) return null;
  return parsed.toString();
}

export function parseDraftPrPublishView(
  raw: unknown,
  expectedPreviewId?: string,
): DraftPrPublishView | null {
  if (
    !isRecord(raw) ||
    !isGitHubAppUuid(raw.operationId) ||
    !isGitHubAppUuid(raw.previewId) ||
    !isDraftPrStage(raw.stage) ||
    typeof raw.succeeded !== 'boolean'
  ) {
    return null;
  }
  if (expectedPreviewId && raw.previewId !== expectedPreviewId) return null;
  const rawPullRequestNumber = raw.pullRequestNumber;
  let pullRequestNumber: number | null = null;
  if (rawPullRequestNumber !== null) {
    if (!isPositiveSafeInt(rawPullRequestNumber)) return null;
    pullRequestNumber = rawPullRequestNumber;
  }
  if (raw.succeeded !== (raw.stage === 'SUCCEEDED')) return null;
  if (raw.succeeded && pullRequestNumber === null) return null;
  if (raw.pullRequestUrl !== null && typeof raw.pullRequestUrl !== 'string') return null;

  let pullRequestUrl: string | null = null;
  if (raw.pullRequestUrl !== null) {
    if (!raw.succeeded || pullRequestNumber === null) return null;
    pullRequestUrl = parseVerifiedDraftPrUrl(raw.pullRequestUrl, pullRequestNumber);
    if (!pullRequestUrl) return null;
  }

  if (raw.canStartNewPreview !== undefined && typeof raw.canStartNewPreview !== 'boolean') {
    return null;
  }
  if (raw.resolutionRequired !== undefined && typeof raw.resolutionRequired !== 'boolean') {
    return null;
  }
  if (raw.baseDrift !== undefined && typeof raw.baseDrift !== 'boolean') {
    return null;
  }

  const parsed: DraftPrPublishView = {
    operationId: raw.operationId,
    previewId: raw.previewId,
    stage: raw.stage,
    pullRequestNumber,
    pullRequestUrl,
    succeeded: raw.succeeded,
  };
  if (typeof raw.canStartNewPreview === 'boolean') {
    parsed.canStartNewPreview = raw.canStartNewPreview;
  }
  if (typeof raw.resolutionRequired === 'boolean') {
    parsed.resolutionRequired = raw.resolutionRequired;
  }
  if (typeof raw.baseDrift === 'boolean') {
    parsed.baseDrift = raw.baseDrift;
  }
  return parsed;
}

export function parseLatestDraftPr(raw: unknown): LatestDraftPr | null {
  if (!isRecord(raw) || !isGitHubAppUuid(raw.previewId) || !isUtcInstant(raw.expiresAt)) return null;
  if (raw.canStartNewPreview !== undefined && typeof raw.canStartNewPreview !== 'boolean') return null;
  if (raw.resolutionRequired !== undefined && typeof raw.resolutionRequired !== 'boolean') return null;
  const { previewId, expiresAt } = raw;
  const digest = isDraftPrDigest(raw.digest) ? raw.digest : null;
  if (raw.digest !== null && digest === null) return null;

  let priorOperation: DraftPrPublishView | null | undefined;
  if (raw.priorOperation !== undefined) {
    if (raw.priorOperation === null) {
      priorOperation = null;
    } else {
      const prior = parseDraftPrPublishView(raw.priorOperation);
      if (!prior) return null;
      priorOperation = prior;
    }
  }

  const withRecovery = (value: LatestDraftPr): LatestDraftPr => {
    if (typeof raw.canStartNewPreview === 'boolean') {
      value.canStartNewPreview = raw.canStartNewPreview;
    }
    if (typeof raw.resolutionRequired === 'boolean') {
      value.resolutionRequired = raw.resolutionRequired;
    }
    if (priorOperation !== undefined) value.priorOperation = priorOperation;
    return value;
  };

  if (raw.operationId === null) {
    if (raw.stage !== null || raw.pullRequestNumber !== null || raw.pullRequestUrl !== null ||
        raw.succeeded !== false || digest !== null) return null;
    return withRecovery({ previewId, operation: null, digest, expiresAt });
  }

  const operation = parseDraftPrPublishView(raw);
  if (!operation || (operation.succeeded && digest !== null)) return null;
  return withRecovery({ previewId, operation, digest, expiresAt });
}
