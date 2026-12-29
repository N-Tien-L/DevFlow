import { useCallback, useEffect, useState } from 'react';
import { getSignInMethods } from '../api/authApi';
import { useAuth } from '../auth/AuthProvider';
import type { SignInMethodsResponse } from '../types/auth';

export type SignInMethodsState =
  | { status: 'loading' }
  | { status: 'ready'; methods: SignInMethodsResponse }
  | { status: 'error'; reason: unknown };

/** The signed-in user's sign-in methods (password set, GitHub linked). Loads on mount; `reload` fetches again. */
export function useSignInMethods() {
  const { request, sessionGeneration } = useAuth();
  const [state, setState] = useState<SignInMethodsState>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    getSignInMethods(request, controller.signal)
      .then((methods) => {
        if (!controller.signal.aborted) setState({ status: 'ready', methods });
      })
      .catch((reason: unknown) => {
        if (!controller.signal.aborted) setState({ status: 'error', reason });
      });
    return () => controller.abort();
  }, [request, sessionGeneration, attempt]);

  const reload = useCallback(() => {
    setState({ status: 'loading' });
    setAttempt((value) => value + 1);
  }, []);

  return { state, reload };
}
