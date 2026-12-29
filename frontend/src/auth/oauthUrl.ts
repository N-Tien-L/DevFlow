// URL handling for the GitHub round trip. The backend hands results to the SPA through the address bar:
// secrets in the fragment (`#code=`, `#reauth=`), outcomes in the query (`?error=`, `?linked=`).

// A handoff code or re-auth token is an opaque URL-safe string; the cap only rejects absurd input.
const MAX_FRAGMENT_VALUE_LENGTH = 512;
const MAX_ERROR_CODE_LENGTH = 64;

/**
 * Reads `#<name>=` from the address bar and removes the whole fragment at once, so the secret is gone
 * from the URL, history and Referer before anything else runs. Null when absent or malformed.
 */
export function takeFragmentParam(name: string): string | null {
  const raw = window.location.hash;
  if (raw.length <= 1) return null;
  window.history.replaceState(window.history.state, '', `${window.location.pathname}${window.location.search}`);
  const value = new URLSearchParams(raw.slice(1)).get(name)?.trim();
  return value && value.length <= MAX_FRAGMENT_VALUE_LENGTH && !/\s/.test(value) ? value : null;
}

/** `?error=<CODE>` from a redirect, or null. Only shape-checked; callers map it to copy, never display it. */
export function errorCodeFromSearch(search: string): string | null {
  const code = new URLSearchParams(search).get('error')?.trim();
  return code && code.length <= MAX_ERROR_CODE_LENGTH && /^[A-Z0-9_]+$/.test(code) ? code : null;
}

/** Replaces the current history entry without the given query parameters, keeping the rest and the hash. */
export function removeQueryParams(...names: string[]) {
  const url = new URL(window.location.href);
  const present = names.filter((name) => url.searchParams.has(name));
  if (present.length === 0) return;
  for (const name of present) url.searchParams.delete(name);
  window.history.replaceState(window.history.state, '', `${url.pathname}${url.search}${url.hash}`);
}

/** Leaves the SPA for the provider. Only http(s) URLs are followed, whatever the server answered. */
export function redirectToProvider(url: string) {
  let target: URL;
  try {
    target = new URL(url);
  } catch {
    throw new Error('Invalid authorization URL');
  }
  if (target.protocol !== 'https:' && target.protocol !== 'http:') throw new Error('Invalid authorization URL');
  window.location.assign(target.toString());
}
