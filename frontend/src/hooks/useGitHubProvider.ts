import { useEffect, useState } from 'react';
import { getProviders } from '../api/authApi';

/** Whether the server offers GitHub sign-in. False until known, and when the check fails: the button stays hidden. */
export function useGitHubProvider(): boolean {
  const [enabled, setEnabled] = useState(false);

  useEffect(() => {
    const controller = new AbortController();
    getProviders(controller.signal)
      .then((providers) => {
        if (!controller.signal.aborted) setEnabled(providers?.github?.enabled === true);
      })
      .catch(() => {
        // Discovery is optional: without it the email form is simply all there is.
      });
    return () => controller.abort();
  }, []);

  return enabled;
}
