/** First automatic retry waits about this long; each further attempt doubles it. */
export const RETRY_BASE_MS = 2_000;
/** Ceiling of the exponential part, so a long outage still retries about twice a minute. */
export const RETRY_CAP_MS = 30_000;
/** Up to this fraction of the wait is added at random, so clients that failed together do not retry together. */
export const RETRY_JITTER_RATIO = 0.5;

/**
 * Delay before an automatic retry of an idempotent request (T-050 design D9).
 *
 * `Retry-After` is a floor, never the whole answer: the wait is the larger of the server's `Retry-After` and the
 * capped exponential back-off for this attempt, plus random jitter on top. A fixed `Retry-After` alone would make
 * every open tab retry in lockstep while the server is overloaded.
 *
 * @param attempt zero-based number of consecutive failures before this retry
 * @param retryAfterSeconds the server's `Retry-After`, when it sent one
 * @param random source of randomness in [0, 1); injectable for tests
 */
export function retryDelayMs(attempt: number, retryAfterSeconds?: number, random: () => number = Math.random): number {
  const exponent = Math.min(Math.max(0, Math.floor(attempt)), 10);
  const backoff = Math.min(RETRY_CAP_MS, RETRY_BASE_MS * 2 ** exponent);
  const floor = retryAfterSeconds !== undefined && Number.isFinite(retryAfterSeconds) && retryAfterSeconds > 0
    ? retryAfterSeconds * 1_000
    : 0;
  const wait = Math.max(floor, backoff);
  return Math.round(wait + wait * RETRY_JITTER_RATIO * random());
}
