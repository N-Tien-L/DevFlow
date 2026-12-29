import { useEffect, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';

// Values handed between auth pages through router state, never through storage or the URL.

/** Notices a page can ask /login to show on arrival. */
export type LoginNotice = 'passwordReset';

function field(state: unknown, key: string): unknown {
  return typeof state === 'object' && state !== null && key in state ? (state as Record<string, unknown>)[key] : undefined;
}

/**
 * Email to prefill ("check your inbox", login → forgot password). It is taken out of the history entry at once:
 * Back would otherwise show it to whoever signs in next in this tab.
 */
export function useHandedEmail(): string {
  const { state, pathname, search } = useLocation();
  const navigate = useNavigate();
  const handed = field(state, 'email');
  const [email] = useState(() => (typeof handed === 'string' ? handed : ''));
  useEffect(() => {
    if (handed !== undefined) navigate({ pathname, search }, { replace: true, state: { ...(state as object), email: undefined } });
  }, [handed, navigate, pathname, search, state]);
  return email;
}

export function loginNoticeFromState(state: unknown): LoginNotice | null {
  return field(state, 'notice') === 'passwordReset' ? 'passwordReset' : null;
}
