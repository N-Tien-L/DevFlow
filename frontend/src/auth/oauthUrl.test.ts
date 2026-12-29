// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { errorCodeFromSearch, redirectToProvider, removeQueryParams, takeFragmentParam } from './oauthUrl';

afterEach(() => {
  window.history.replaceState(null, '', '/');
  vi.restoreAllMocks();
});

describe('takeFragmentParam', () => {
  it('returns the value and clears the whole fragment from the address bar', () => {
    window.history.replaceState(null, '', '/oauth/github/callback?x=1#code=abc_DEF-123');
    expect(takeFragmentParam('code')).toBe('abc_DEF-123');
    expect(window.location.hash).toBe('');
    expect(window.location.pathname + window.location.search).toBe('/oauth/github/callback?x=1');
  });

  it('clears the fragment even when it holds something else, and returns null', () => {
    window.history.replaceState(null, '', '/account#other=1');
    expect(takeFragmentParam('reauth')).toBeNull();
    expect(window.location.hash).toBe('');
  });

  it('returns null without touching history when there is no fragment', () => {
    const spy = vi.spyOn(window.history, 'replaceState');
    expect(takeFragmentParam('code')).toBeNull();
    expect(spy).not.toHaveBeenCalled();
  });

  it('rejects an oversized value', () => {
    window.history.replaceState(null, '', `/x#code=${'a'.repeat(600)}`);
    expect(takeFragmentParam('code')).toBeNull();
  });
});

describe('errorCodeFromSearch', () => {
  it('accepts a code-shaped value only', () => {
    expect(errorCodeFromSearch('?error=OAUTH_CANCELLED')).toBe('OAUTH_CANCELLED');
    expect(errorCodeFromSearch('?error=<script>')).toBeNull();
    expect(errorCodeFromSearch('?error=lower')).toBeNull();
    expect(errorCodeFromSearch('')).toBeNull();
  });
});

describe('removeQueryParams', () => {
  it('drops only the named parameters and keeps the rest', () => {
    window.history.replaceState(null, '', '/login?error=X&returnTo=%2Fboards#h');
    removeQueryParams('error');
    expect(window.location.search).toBe('?returnTo=%2Fboards');
    expect(window.location.hash).toBe('#h');
  });
});

describe('redirectToProvider', () => {
  it('refuses URLs that are not http(s)', () => {
    expect(() => redirectToProvider('javascript:alert(1)')).toThrow();
    expect(() => redirectToProvider('not a url')).toThrow();
  });
});
