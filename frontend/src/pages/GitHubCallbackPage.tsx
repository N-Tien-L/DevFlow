import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { exchangeHandoff, isMfaChallenge, type MfaChallenge } from '../api/authApi';
import { AuthErrorCode, problemCode } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { takeFragmentParam } from '../auth/oauthUrl';
import { loginPathWithReturnTo, takeOAuthReturnTo } from '../auth/returnTo';
import { AuthLayout } from '../components/auth/AuthLayout';
import { MfaChallengeForm } from '../components/auth/MfaChallengeForm';
import { GitHubIcon } from '../components/common/Icons';
import { LoadingSpinner } from '../components/common/UiPrimitives';
import { usePageLifecycle } from '../hooks/usePageLifecycle';
import { useI18n } from '../i18n/I18nProvider';
import type { Message } from '../i18n/useMessage';

/**
 * Where the backend sends the browser after GitHub sign-in: `/oauth/github/callback#code=<handoff>`.
 * The code is single use, so it is read and cleared from the address bar at once and exchanged exactly
 * once, even though React StrictMode runs this effect twice in development. Any failure goes back to
 * /login with an `?error=` code the login page turns into a message.
 */
export default function GitHubCallbackPage() {
  const { t } = useI18n();
  const { completeOAuthLogin } = useAuth();
  const navigate = useNavigate();
  const [pending, setPending] = useState<MfaChallenge | null>(null);
  const returnToRef = useRef<string | null>(null);
  const finish = useCallback(() => {
    if (returnToRef.current) navigate(returnToRef.current, { replace: true });
  }, [navigate]);
  const restart = useCallback((message?: Message) => {
    const params = new URLSearchParams(loginPathWithReturnTo(returnToRef.current).split('?')[1]);
    if (message) params.set('error', AuthErrorCode.MfaChallengeInvalid);
    setPending(null);
    navigate(`/login?${params}`, { replace: true });
  }, [navigate]);
  const started = useRef(false);
  const controller = useRef(new AbortController());
  const abortTimer = useRef<number | null>(null);

  usePageLifecycle(() => {
    controller.current.abort();
    setPending(null);
  }, () => {
    if (controller.current.signal.aborted) restart();
  });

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
      const returnTo = takeOAuthReturnTo();
      returnToRef.current = returnTo;
      const fail = (code: string | undefined) => {
        const safeCode = Object.values<string>(AuthErrorCode).includes(code ?? '') ? code : AuthErrorCode.OAuthHandoffInvalid;
        navigate(`/login?error=${safeCode}`, { replace: true });
      };
      const code = takeFragmentParam('code');
      if (!code) {
        fail(AuthErrorCode.OAuthHandoffInvalid);
      } else {
        exchangeHandoff(code, signal)
          .then((payload) => {
            if (signal.aborted) return;
            if (isMfaChallenge(payload)) {
              setPending(payload);
              return;
            }
            completeOAuthLogin(payload);
            navigate(returnTo, { replace: true });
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

  if (pending) return <MfaChallengeForm challenge={pending} onComplete={finish} onRestart={restart} />;

  return (
    <AuthLayout icon={<GitHubIcon />} title={t('githubCallback.title')} description={t('githubCallback.wait')}>
      <div className="flex items-center justify-center gap-2 py-4 text-sm font-medium text-[var(--df-ink-muted)]" role="status">
        <LoadingSpinner className="size-4 text-[var(--df-brand)]" />
        <span>{t('githubCallback.finishing')}</span>
      </div>
    </AuthLayout>
  );
}
