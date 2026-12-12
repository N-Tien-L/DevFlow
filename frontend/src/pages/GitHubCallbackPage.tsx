import { useEffect, useRef } from 'react';
import { useNavigate } from 'react-router-dom';
import { exchangeHandoff } from '../api/authApi';
import { AuthErrorCode, problemCode } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { takeFragmentParam } from '../auth/oauthUrl';
import { takeOAuthReturnTo } from '../auth/returnTo';
import { AuthLayout } from '../components/auth/AuthLayout';
import { LoadingSpinner } from '../components/common/UiPrimitives';

/**
 * Where the backend sends the browser after GitHub sign-in: `/oauth/github/callback#code=<handoff>`.
 * The code is single use, so it is read and cleared from the address bar at once and exchanged exactly
 * once, even though React StrictMode runs this effect twice in development. Any failure goes back to
 * /login with an `?error=` code the login page turns into a message.
 */
export default function GitHubCallbackPage() {
  const { completeOAuthLogin } = useAuth();
  const navigate = useNavigate();
  const started = useRef(false);
  const controller = useRef(new AbortController());
  const abortTimer = useRef<number | null>(null);

  useEffect(() => {
    const abort = controller.current;
    // StrictMode's simulated unmount is followed by an immediate re-run; only a real unmount aborts.
    if (abortTimer.current !== null) {
      window.clearTimeout(abortTimer.current);
      abortTimer.current = null;
    }
    if (!started.current) {
      started.current = true;
      const { signal } = abort;
      const fail = (code: string) => navigate(`/login?error=${encodeURIComponent(code)}`, { replace: true });
      const code = takeFragmentParam('code');
      if (!code) {
        fail(AuthErrorCode.OAuthHandoffInvalid);
      } else {
        exchangeHandoff(code, signal)
          .then((payload) => {
            if (signal.aborted) return;
            completeOAuthLogin(payload);
            navigate(takeOAuthReturnTo(), { replace: true });
          })
          .catch((reason: unknown) => {
            if (signal.aborted) return;
            fail(problemCode(reason) ?? AuthErrorCode.OAuthHandoffInvalid);
          });
      }
    }
    return () => {
      abortTimer.current = window.setTimeout(() => abort.abort(), 0);
    };
  }, [completeOAuthLogin, navigate]);

  return (
    <AuthLayout title="Đang đăng nhập bằng GitHub" description="Vui lòng đợi trong giây lát.">
      <div className="flex items-center justify-center gap-2 py-4 text-sm font-medium text-slate-600 dark:text-slate-300" role="status">
        <LoadingSpinner className="size-4 text-indigo-600 dark:text-indigo-400" />
        <span>Đang hoàn tất đăng nhập…</span>
      </div>
    </AuthLayout>
  );
}
