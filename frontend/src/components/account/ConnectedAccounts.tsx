import { useEffect, useRef, useState } from 'react';
import { startGitHubFlow, unlinkGitHub } from '../../api/authApi';
import { AuthErrorCode, problemCode } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { redirectToProvider } from '../../auth/oauthUrl';
import { useGitHubProvider } from '../../hooks/useGitHubProvider';
import type { SignInMethodsState } from '../../hooks/useSignInMethods';
import { FormAlert, SecondaryButton } from '../auth/FormControls';
import { GitHubIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';

interface ConnectedAccountsProps {
  methods: SignInMethodsState;
  onReload(): void;
  /** Called after GitHub was unlinked; the server has revoked every token, so the caller ends the session. */
  onUnlinked(): void;
}

/** "Connected accounts": link GitHub, or unlink it while a password remains as another way in. */
export function ConnectedAccounts({ methods, onReload, onUnlinked }: ConnectedAccountsProps) {
  const { request } = useAuth();
  const githubEnabled = useGitHubProvider();
  const [busy, setBusy] = useState<'link' | 'unlink' | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const pending = useRef<AbortController | null>(null);
  // Set once the browser is leaving for GitHub: the link button stays busy so a second click cannot start
  // another flow (which would overwrite the first flow's binding cookie).
  const leaving = useRef(false);

  useEffect(() => () => pending.current?.abort(), []);

  async function run(kind: 'link' | 'unlink', action: (signal: AbortSignal) => Promise<void>) {
    if (busy) return;
    setBusy(kind);
    setError(null);
    const controller = new AbortController();
    pending.current = controller;
    try {
      await action(controller.signal);
    } catch (reason) {
      if (controller.signal.aborted) return;
      const code = problemCode(reason);
      setError(authErrorMessage(reason, kind === 'link' ? 'Không bắt đầu được liên kết GitHub. Vui lòng thử lại.' : 'Không huỷ được liên kết GitHub. Vui lòng thử lại.'));
      // The picture on screen was stale: another tab linked or unlinked in the meantime.
      if (code === AuthErrorCode.GitHubAlreadyLinked || code === AuthErrorCode.GitHubNotLinked || code === AuthErrorCode.LastSignInMethod) {
        setConfirming(false);
        onReload();
      }
    } finally {
      if (pending.current === controller) pending.current = null;
      if (!controller.signal.aborted && !leaving.current) setBusy(null);
    }
  }

  const link = () => run('link', async (signal) => {
    const { authorizationUrl } = await startGitHubFlow(request, 'link', signal);
    if (signal.aborted) return;
    redirectToProvider(authorizationUrl);
    leaving.current = true;
  });

  const unlink = () => run('unlink', async (signal) => {
    await unlinkGitHub(request, signal);
    if (!signal.aborted) onUnlinked();
  });

  const loaded = methods.status === 'ready' ? methods.methods : null;
  // GitHub sign-in switched off: offer nothing new, but a link made earlier can still be seen and removed.
  if (!githubEnabled && !loaded?.github) return null;

  return (
    <section aria-labelledby="account-connected-heading">
      <h2 id="account-connected-heading" className="text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-slate-400">
        Tài khoản liên kết
      </h2>
      <div className="mt-2.5 space-y-3 rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5 dark:border-slate-800 dark:bg-slate-950/50">
        {methods.status === 'loading' && (
          <div className="flex items-center gap-2 text-sm text-slate-600 dark:text-slate-400" role="status">
            <LoadingSpinner className="size-4 text-indigo-600 dark:text-indigo-400" />
            <span>Đang tải phương thức đăng nhập…</span>
          </div>
        )}
        {methods.status === 'error' && (
          <FormAlert tone="error">
            <p>{authErrorMessage(methods.reason, 'Không tải được phương thức đăng nhập.')}</p>
            <button type="button" className="mt-1 font-semibold underline underline-offset-2" onClick={onReload}>Thử lại</button>
          </FormAlert>
        )}
        {loaded && (
          <>
            <div className="flex min-w-0 flex-wrap items-center gap-3">
              <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-slate-900 text-white dark:bg-white dark:text-slate-900">
                <GitHubIcon className="size-5" />
              </span>
              <div className="min-w-0 flex-1">
                <p className="text-sm font-bold text-slate-950 dark:text-white">GitHub</p>
                <p className="truncate text-sm text-slate-600 dark:text-slate-400">
                  {loaded.github
                    ? loaded.github.login ? `Đã liên kết với @${loaded.github.login}` : 'Đã liên kết'
                    : 'Chưa liên kết'}
                </p>
              </div>
              {!loaded.github && githubEnabled && (
                <SecondaryButton onClick={link} disabled={busy !== null} aria-busy={busy === 'link' || undefined}>
                  {busy === 'link' && <LoadingSpinner className="size-4" />}
                  <span>Liên kết GitHub</span>
                </SecondaryButton>
              )}
              {loaded.github && !confirming && (
                <SecondaryButton
                  onClick={() => { setError(null); setConfirming(true); }}
                  disabled={!loaded.hasPassword || busy !== null}
                  aria-describedby={loaded.hasPassword ? undefined : 'unlink-github-reason'}
                >
                  Huỷ liên kết
                </SecondaryButton>
              )}
            </div>

            {loaded.github && !loaded.hasPassword && (
              <p id="unlink-github-reason" className="text-sm leading-6 text-slate-600 dark:text-slate-400">
                GitHub là cách đăng nhập duy nhất của bạn nên chưa thể huỷ liên kết. Hãy đặt mật khẩu bằng chức năng “Quên mật khẩu” trước.
              </p>
            )}

            {loaded.github && confirming && (
              <FormAlert tone="warning">
                <p className="font-semibold">Huỷ liên kết GitHub?</p>
                <p>Bạn sẽ bị đăng xuất khỏi mọi thiết bị, mọi Personal Access Token (MCP) bị thu hồi, và cần đăng nhập lại bằng mật khẩu.</p>
                <div className="mt-2.5 flex flex-wrap gap-2">
                  <SecondaryButton onClick={unlink} disabled={busy !== null} aria-busy={busy === 'unlink' || undefined}>
                    {busy === 'unlink' && <LoadingSpinner className="size-4" />}
                    <span>Xác nhận huỷ liên kết</span>
                  </SecondaryButton>
                  <SecondaryButton onClick={() => setConfirming(false)} disabled={busy !== null}>Giữ liên kết</SecondaryButton>
                </div>
              </FormAlert>
            )}
          </>
        )}
        {error && <FormAlert tone="error">{error}</FormAlert>}
      </div>
    </section>
  );
}
