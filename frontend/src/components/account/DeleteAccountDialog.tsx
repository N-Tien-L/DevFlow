import { useEffect, useRef, useState } from 'react';
import type { FormEvent, SyntheticEvent } from 'react';
import { deleteAccount, type DeleteAccountCredential } from '../../api/accountApi';
import { startGitHubFlow } from '../../api/authApi';
import { useAuth } from '../../auth/AuthProvider';
import { accountDeletionFailure, type AccountDeletionFailure } from '../../auth/accountDeletion';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { redirectToProvider } from '../../auth/oauthUrl';
import { useCountdown } from '../../hooks/useCountdown';
import type { SignInMethodsResponse } from '../../types/auth';
import { ApiError } from '../../types/board';
import { FormAlert, PasswordField, SecondaryButton } from '../auth/FormControls';
import { AlertTriangleIcon, GitHubIcon, XIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';

interface DeleteAccountDialogProps {
  onClose(): void;
  /** How the user can sign in; null while unknown, which keeps the password step. */
  methods?: SignInMethodsResponse | null;
  /** Single-use token from a GitHub re-auth that just returned; the dialog opens already confirmed. */
  initialReauthToken?: string | null;
}

type ShownFailure = Exclude<AccountDeletionFailure, { kind: 'password' }>;

const CONSEQUENCES = [
  'Bạn bị đăng xuất khỏi mọi thiết bị, và personal access token (MCP) của bạn ngừng hoạt động.',
  'Bạn rời khỏi mọi workspace đang tham gia. Workspace chỉ có mình bạn sẽ bị xoá cùng toàn bộ board và công việc.',
  'Công việc đang giao cho bạn trở thành chưa giao. Bình luận và lịch sử vẫn được giữ cho nhóm, với tác giả hiển thị là “Người dùng đã xoá”.',
  'Thông báo của bạn và các lời mời gửi tới email của bạn bị xoá.',
];

function failureMessage(failure: Exclude<ShownFailure, { kind: 'ownership' }>) {
  switch (failure.kind) {
    case 'rateLimited':
      return 'Bạn thử quá nhiều lần. Vui lòng đợi rồi thử lại.';
    case 'sessionExpired':
      return 'Phiên đăng nhập vừa được làm mới nên yêu cầu chưa được xử lý. Hãy bấm xoá lại.';
    case 'uncertain':
      return 'Chưa rõ tài khoản đã bị xoá hay chưa vì không nhận được phản hồi từ máy chủ. Hãy thử lại; nếu tài khoản đã bị xoá, bạn sẽ được đăng xuất.';
    case 'failed':
      return 'Không xoá được tài khoản. Vui lòng thử lại.';
  }
}

/**
 * Confirms an account erasure (T-009): explains what is lost, asks for the current password again and, on
 * success, ends this tab's session as `accountDeleted`. The route guard then opens the login page, which says
 * so; navigating from here as well would race the guard. Nothing is deleted before the server has checked the
 * password, so closing the dialog is always safe while no request is in flight.
 */
export function DeleteAccountDialog({ onClose, methods = null, initialReauthToken = null }: DeleteAccountDialogProps) {
  const { user, request, getValidAccessToken, endDeletedAccountSession } = useAuth();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const passwordRef = useRef<HTMLInputElement | null>(null);
  // The in-flight deletion. Aborted on unmount, so an answer that arrives after the user has left cannot
  // sign out or redirect whoever is using the app by then.
  const pending = useRef<AbortController | null>(null);
  const [password, setPassword] = useState('');
  const [passwordError, setPasswordError] = useState<string | null>(null);
  const [failure, setFailure] = useState<ShownFailure | null>(null);
  const [busy, setBusy] = useState(false);
  // Set after returning from GitHub: the user has proven control of the linked account and only has to confirm.
  const [reauthToken, setReauthToken] = useState<string | null>(initialReauthToken);
  const [githubNotice, setGithubNotice] = useState<{ tone: 'warning' | 'error'; message: string } | null>(null);
  const wait = useCountdown();
  // Password-less accounts (GitHub only) prove themselves through GitHub instead of a password.
  const needsGitHub = reauthToken === null && methods !== null && !methods.hasPassword;

  useEffect(() => {
    const dialog = dialogRef.current;
    if (dialog && !dialog.open && typeof dialog.showModal === 'function') dialog.showModal();
    // showModal() focuses the first focusable element (the close button); the next step is typing the password.
    passwordRef.current?.focus();
  }, []);

  useEffect(() => () => pending.current?.abort(), []);

  function close() {
    if (busy) return;
    dialogRef.current?.close();
    onClose();
  }

  function handleCancel(event: SyntheticEvent<HTMLDialogElement>) {
    // Escape: the dialog closes through onClose, never on its own, and not while the request is in flight.
    event.preventDefault();
    close();
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy || wait.active || needsGitHub) return;
    if (reauthToken === null && password.length === 0) {
      setPasswordError('Vui lòng nhập mật khẩu hiện tại.');
      passwordRef.current?.focus();
      return;
    }
    const credential: DeleteAccountCredential = reauthToken === null ? { password } : { reauthToken };
    setBusy(true);
    const controller = new AbortController();
    pending.current = controller;
    let sent = false;
    try {
      // Renew a token that is about to expire first, so the deletion is not refused as a stale session.
      await getValidAccessToken({ signal: controller.signal });
      sent = true;
      await deleteAccount(request, credential, controller.signal);
      if (controller.signal.aborted) return;
      setPassword('');
      // The server has already ended every session of the erased account; drop the one this tab holds.
      endDeletedAccountSession();
    } catch (reason) {
      if (controller.signal.aborted) return;
      let next: AccountDeletionFailure;
      if (sent) next = accountDeletionFailure(reason);
      else next = reason instanceof ApiError && reason.status === 401 ? { kind: 'sessionExpired' } : { kind: 'failed' };
      if (next.kind === 'password' && reauthToken !== null) {
        // The token is single use and short lived: a rejected one cannot be retried, GitHub has to confirm again.
        setReauthToken(null);
        setFailure(null);
        setGithubNotice({ tone: 'error', message: 'Xác nhận bằng GitHub không thành công hoặc đã hết hạn. Hãy xác nhận lại.' });
        return;
      }
      if (next.kind === 'password') {
        setFailure(null);
        setPasswordError('Mật khẩu không đúng.');
        passwordRef.current?.focus();
        passwordRef.current?.select();
        return;
      }
      setPasswordError(null);
      setFailure(next);
      if (next.kind === 'rateLimited') wait.start(next.retryAfterSeconds);
    } finally {
      if (pending.current === controller) pending.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  async function handleConfirmWithGitHub() {
    if (busy) return;
    setBusy(true);
    setGithubNotice(null);
    const controller = new AbortController();
    pending.current = controller;
    try {
      const { authorizationUrl } = await startGitHubFlow(request, 'reauth', controller.signal);
      if (controller.signal.aborted) return;
      redirectToProvider(authorizationUrl);
      // Leaving for GitHub: stay busy so the button cannot start a second round trip.
    } catch (reason) {
      if (controller.signal.aborted) return;
      setGithubNotice({ tone: 'error', message: authErrorMessage(reason, 'Không bắt đầu được xác nhận bằng GitHub. Vui lòng thử lại.') });
      setBusy(false);
    } finally {
      if (pending.current === controller) pending.current = null;
    }
  }

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="delete-account-title"
      aria-describedby="delete-account-description"
      onCancel={handleCancel}
      onClick={(event) => { if (event.target === event.currentTarget) close(); }}
      className="devflow-dialog m-auto max-h-[min(94dvh,760px)] w-[calc(100vw-24px)] max-w-lg overflow-hidden rounded-2xl border border-slate-200/90 bg-white p-0 text-slate-900 shadow-2xl sm:rounded-3xl dark:border-slate-800 dark:bg-slate-900 dark:text-slate-100"
    >
      <div className="flex max-h-[min(94dvh,760px)] flex-col">
        <header className="flex shrink-0 items-start gap-3 border-b border-slate-200/85 px-5 py-4 sm:px-6 dark:border-slate-800">
          <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-rose-50 text-rose-600 ring-1 ring-inset ring-rose-200/80 dark:bg-rose-500/10 dark:text-rose-400 dark:ring-rose-500/30">
            <AlertTriangleIcon className="size-5" />
          </span>
          <div className="min-w-0 flex-1">
            <h2 id="delete-account-title" className="text-lg font-bold tracking-tight text-slate-950 dark:text-white">
              Xoá vĩnh viễn tài khoản?
            </h2>
            <p id="delete-account-description" className="mt-0.5 text-sm text-slate-600 dark:text-slate-400">
              Không thể hoàn tác. Dữ liệu cá nhân của bạn sẽ bị xoá khỏi DevFlow.
            </p>
          </div>
          <button
            type="button"
            onClick={close}
            disabled={busy}
            aria-label="Đóng"
            className="inline-flex size-9 shrink-0 items-center justify-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50 dark:hover:bg-slate-800 dark:hover:text-white"
          >
            <XIcon className="size-4" />
          </button>
        </header>

        <form className="flex min-h-0 flex-1 flex-col" onSubmit={handleSubmit} noValidate>
          <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-5 py-4 sm:px-6">
            <ul className="space-y-2 text-sm leading-6 text-slate-700 dark:text-slate-300">
              {CONSEQUENCES.map((item) => (
                <li key={item} className="flex gap-2.5">
                  <span className="mt-2.5 size-1.5 shrink-0 rounded-full bg-rose-400" aria-hidden="true" />
                  <span>{item}</span>
                </li>
              ))}
            </ul>
            <p className="text-sm leading-6 text-slate-600 dark:text-slate-400">
              Nếu bạn còn là owner của workspace có thành viên khác, hãy chuyển quyền owner cho một thành viên trước.
            </p>

            {reauthToken === null && !needsGitHub && (
              <>
                {/* Tells password managers which account's password to offer. */}
                <input type="text" name="username" autoComplete="username" value={user?.email ?? ''} readOnly hidden />
                <PasswordField
                  label="Mật khẩu hiện tại"
                  placeholder="Nhập mật khẩu để xác nhận"
                  autoComplete="current-password"
                  value={password}
                  inputRef={(element) => { passwordRef.current = element; }}
                  error={passwordError ?? undefined}
                  onChange={(event) => {
                    setPassword(event.target.value);
                    setPasswordError(null);
                  }}
                  required
                />
              </>
            )}
            {needsGitHub && (
              <FormAlert tone="info">
                Tài khoản của bạn đăng nhập bằng GitHub và chưa có mật khẩu. Hãy xác nhận bằng GitHub để tiếp tục xoá.
              </FormAlert>
            )}
            {reauthToken !== null && (
              <FormAlert tone="success">
                Đã xác nhận bằng GitHub. Bấm “Xoá vĩnh viễn tài khoản” để hoàn tất; xác nhận này chỉ có hiệu lực trong vài phút.
              </FormAlert>
            )}
            {githubNotice && <FormAlert tone={githubNotice.tone}>{githubNotice.message}</FormAlert>}

            {failure?.kind === 'ownership' && (
              <FormAlert tone="warning">
                <p className="font-semibold">Bạn cần chuyển quyền owner trước khi xoá tài khoản.</p>
                <p>
                  Bạn vẫn là owner của workspace còn thành viên khác. Hãy chuyển quyền owner cho một thành viên trong
                  từng workspace dưới đây, rồi thử lại.
                </p>
                {failure.workspaces.length > 0 && (
                  <ul className="mt-2 space-y-1">
                    {failure.workspaces.map((workspace) => (
                      <li key={workspace.id} className="flex min-w-0 flex-wrap items-baseline gap-x-1.5">
                        <span className="min-w-0 truncate font-semibold">{workspace.name}</span>
                        <span className="text-xs">· {workspace.otherMembers} thành viên khác</span>
                      </li>
                    ))}
                  </ul>
                )}
              </FormAlert>
            )}
            {failure && failure.kind !== 'ownership' && (
              <FormAlert tone={failure.kind === 'uncertain' ? 'warning' : 'error'}>{failureMessage(failure)}</FormAlert>
            )}
          </div>

          <footer className="flex shrink-0 flex-col-reverse gap-2.5 border-t border-slate-200/85 bg-slate-50/70 px-5 py-4 sm:flex-row sm:justify-end sm:px-6 dark:border-slate-800 dark:bg-slate-950/40">
            <SecondaryButton onClick={close} disabled={busy}>Huỷ</SecondaryButton>
            {needsGitHub ? (
              <button
                type="button"
                onClick={handleConfirmWithGitHub}
                disabled={busy}
                aria-busy={busy || undefined}
                className="inline-flex min-h-11 items-center justify-center gap-2 rounded-xl bg-slate-900 px-4 py-2.5 text-sm font-semibold text-white shadow-sm transition hover:bg-slate-800 focus:outline-none focus-visible:ring-4 focus-visible:ring-slate-500/30 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
              >
                {busy ? <LoadingSpinner className="size-4" /> : <GitHubIcon className="size-5" />}
                <span>Confirm with GitHub</span>
              </button>
            ) : (
            <button
              type="submit"
              disabled={busy || wait.active}
              aria-busy={busy || undefined}
              className="inline-flex min-h-11 items-center justify-center gap-2 rounded-xl bg-rose-600 px-4 py-2.5 text-sm font-semibold text-white shadow-sm shadow-rose-600/25 transition hover:bg-rose-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-rose-500/30 disabled:cursor-not-allowed disabled:opacity-60 dark:shadow-none"
            >
              {busy && <LoadingSpinner className="size-4 text-white" />}
              <span>
                {busy ? 'Đang xoá…' : wait.active ? `Thử lại sau ${wait.remaining} giây` : 'Xoá vĩnh viễn tài khoản'}
              </span>
            </button>
            )}
          </footer>
        </form>
      </div>
    </dialog>
  );
}
