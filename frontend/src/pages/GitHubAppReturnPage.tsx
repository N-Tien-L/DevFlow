import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import {
  clearGitHubAppReturnContext,
  githubAppReturnDestination,
  readGitHubAppReturnContext,
  recoverGitHubAppReturn,
  redirectToGitHubAppUrl,
} from '../api/githubAppApi';
import {
  AuthErrorCode,
  problemCode,
  retryAfterSeconds,
} from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { errorCodeFromSearch } from '../auth/oauthUrl';
import { LoadingSpinner } from '../components/common/UiPrimitives';
import type { GitHubAppReturnContext } from '../types/githubApp';
import { usePageLifecycle } from '../hooks/usePageLifecycle';

interface ReturnFailure {
  title: string;
  message: string;
  backTo: string;
  backLabel: string;
}

function safeBackLink(context: GitHubAppReturnContext | null): {
  backTo: string;
  backLabel: string;
} {
  if (!context) {
    return { backTo: '/workspaces', backLabel: 'Back to workspaces' };
  }
  try {
    const backTo = githubAppReturnDestination(context);
    return {
      backTo,
      backLabel: context.intent === 'DRAFT' ? 'Back to task' : 'Back to repositories',
    };
  } catch {
    return { backTo: '/workspaces', backLabel: 'Back to workspaces' };
  }
}

function queryFailure(code: string, back: { backTo: string; backLabel: string }): ReturnFailure {
  switch (code) {
    case 'PENDING':
      return {
        title: 'GitHub approval is still pending',
        message: 'GitHub is waiting for an organization owner to approve this installation. After approval, restart GitHub App setup from where you began.',
        ...back,
      };
    case 'CANCELLED':
      return {
        title: 'GitHub authorization cancelled',
        message: 'GitHub authorization was cancelled before anything was connected. No repository or task data was changed.',
        ...back,
      };
    case 'DISABLED':
      return {
        title: 'GitHub App setup is unavailable',
        message: 'GitHub App onboarding is unavailable in this environment. No settings were changed.',
        ...back,
      };
    case 'UNAVAILABLE':
      return {
        title: 'GitHub App authorization is temporarily unavailable',
        message: 'Try again later from where you began. No settings were changed.',
        ...back,
      };
    case 'RATE_LIMITED':
      return {
        title: 'Too many GitHub App requests',
        message: 'Wait before starting GitHub App setup again.',
        ...back,
      };
    default:
      return {
        title: 'GitHub App return could not be verified',
        message: 'This return may have expired or already been used. Start again from where you began.',
        ...back,
      };
  }
}

function continueFailure(
  reason: unknown,
  back: { backTo: string; backLabel: string },
): ReturnFailure {
  const code = problemCode(reason);
  const retry = retryAfterSeconds(reason);

  if (code === 'GITHUB_APP_RATE_LIMITED' || code === AuthErrorCode.RateLimitExceeded) {
    const wait = retry === undefined ? '' : ` Wait ${Math.max(1, Math.min(3600, Math.ceil(retry)))} seconds and try again.`;
    return {
      title: 'Too many GitHub App requests',
      message: `GitHub App authorization was not repeated.${wait}`,
      ...back,
    };
  }
  if (code === 'GITHUB_APP_ACCESS_DENIED' || code === 'WORKSPACE_NOT_FOUND') {
    return {
      title: 'GitHub App access could not be verified',
      message: 'The current session or GitHub account does not have the required access. No connection was changed.',
      ...back,
    };
  }
  if (
    code === AuthErrorCode.AuthenticationRequired ||
    code === AuthErrorCode.SessionInactive ||
    code === AuthErrorCode.SessionRefreshRequired
  ) {
    return {
      title: 'Your session changed',
      message: 'Sign in again before restarting GitHub App setup. No connection was changed.',
      ...back,
    };
  }
  if (code === 'GITHUB_APP_DISABLED') {
    return {
      title: 'GitHub App setup is unavailable',
      message: 'GitHub App onboarding is unavailable in this environment. No settings were changed.',
      ...back,
    };
  }
  if (
    code === 'GITHUB_APP_RESTART_REQUIRED' ||
    code === 'GITHUB_APP_RESPONSE_INVALID'
  ) {
    return {
      title: 'GitHub App return could not be verified',
      message: 'This authorization expired or returned an unexpected result. Start again from where you began.',
      ...back,
    };
  }
  if (code === 'GITHUB_APP_UNAVAILABLE' || code === 'SERVICE_UNAVAILABLE') {
    return {
      title: 'GitHub App authorization is temporarily unavailable',
      message: 'No automatic retry was attempted. Try again later from where you began.',
      ...back,
    };
  }
  return {
    title: 'GitHub App authorization could not be completed',
    message: 'No provider changes were repeated. Start again from where you began.',
    ...back,
  };
}

function sessionChangedFailure(): ReturnFailure {
  return {
    title: 'Your session changed',
    message: 'Sign in again before restarting GitHub App setup. No connection was changed.',
    backTo: '/workspaces',
    backLabel: 'Back to workspaces',
  };
}

export default function GitHubAppReturnPage() {
  const { user, request, sessionGeneration } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const actorId = user?.id ?? '';
  const [failure, setFailure] = useState<ReturnFailure | null>(null);
  const started = useRef(false);
  const startedGeneration = useRef<number | null>(null);
  const generationRef = useRef(sessionGeneration);
  const actorRef = useRef(actorId);
  const controller = useRef(new AbortController());
  const abortTimer = useRef<number | null>(null);

  useLayoutEffect(() => {
    generationRef.current = sessionGeneration;
    actorRef.current = actorId;
  }, [actorId, sessionGeneration]);

  usePageLifecycle(() => {
    controller.current.abort();
  });

  useEffect(() => {
    const abort = controller.current;
    if (abortTimer.current !== null) {
      window.clearTimeout(abortTimer.current);
      abortTimer.current = null;
    }

    const scheduleAbort = () => {
      abortTimer.current = window.setTimeout(() => abort.abort(), 0);
    };

    if (started.current) {
      if (startedGeneration.current !== null && startedGeneration.current !== sessionGeneration) {
        clearGitHubAppReturnContext();
        abort.abort();
        setFailure(sessionChangedFailure());
      }
      return scheduleAbort;
    }

    started.current = true;
    startedGeneration.current = sessionGeneration;
    const { signal } = abort;
    const queryCode = errorCodeFromSearch(location.search);
    const context = readGitHubAppReturnContext(actorId, Date.now());

    if (queryCode) {
      const back = safeBackLink(context);
      clearGitHubAppReturnContext();
      setFailure(queryFailure(queryCode, back));
      return scheduleAbort;
    }

    if (!actorId || !context) {
      clearGitHubAppReturnContext();
      setFailure(queryFailure('INVALID', safeBackLink(null)));
      return scheduleAbort;
    }

    const generation = sessionGeneration;
    recoverGitHubAppReturn(request, context, signal)
      .then((result) => {
        if (signal.aborted) return;
        if (generation !== generationRef.current || actorRef.current !== context.actor) {
          clearGitHubAppReturnContext();
          setFailure(sessionChangedFailure());
          return;
        }
        if (result.redirectUrl) {
          redirectToGitHubAppUrl(result.redirectUrl);
          return;
        }
        if (!result.destination) {
          throw new Error('Missing GitHub App return destination.');
        }
        clearGitHubAppReturnContext();
        navigate(result.destination, { replace: true });
      })
      .catch((reason: unknown) => {
        if (signal.aborted) return;
        if (generation !== generationRef.current || actorRef.current !== context.actor) {
          clearGitHubAppReturnContext();
          setFailure(sessionChangedFailure());
          return;
        }
        const back = safeBackLink(context);
        clearGitHubAppReturnContext();
        setFailure(continueFailure(reason, back));
      });

    return scheduleAbort;
  }, [actorId, location.search, navigate, request, sessionGeneration]);

  return (
    <main className="mx-auto w-full max-w-2xl px-4 py-10 sm:px-6">
      <section
        className="rounded-2xl border border-slate-200 bg-white p-6 shadow-sm dark:border-slate-700 dark:bg-slate-900 sm:p-8"
        aria-busy={failure === null}
      >
        {failure ? (
          <div role="alert" className="space-y-4">
            <div className="space-y-2">
              <h1 className="text-xl font-semibold text-slate-900 dark:text-slate-100">
                {failure.title}
              </h1>
              <p className="text-sm leading-6 text-slate-600 dark:text-slate-300">
                {failure.message}
              </p>
            </div>
            <Link
              to={failure.backTo}
              className="inline-flex items-center justify-center rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white transition-colors hover:bg-indigo-700 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-2 dark:focus-visible:ring-offset-slate-900"
            >
              {failure.backLabel}
            </Link>
          </div>
        ) : (
          <div role="status" aria-live="polite" className="flex items-start gap-3">
            <LoadingSpinner className="mt-0.5 size-5 shrink-0 text-indigo-600 dark:text-indigo-400" />
            <div className="space-y-2">
              <h1 className="text-xl font-semibold text-slate-900 dark:text-slate-100">
                Completing GitHub App authorization
              </h1>
              <p className="text-sm leading-6 text-slate-600 dark:text-slate-300">
                Verifying the GitHub return and preparing your next step. Do not close or refresh this page.
              </p>
            </div>
          </div>
        )}
      </section>
    </main>
  );
}
