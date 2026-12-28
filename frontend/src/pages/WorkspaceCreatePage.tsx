import { useRef, useState } from 'react';
import { isFeatureAvailable } from '../config/features';
import type { FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { createWorkspace } from '../api/boardApi';
import { AuthErrorCode, fieldErrors, problemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { authErrorMessage } from '../auth/authErrorMessage';
import { WORKSPACE_NAME_MAX_LENGTH, validateWorkspaceName } from '../auth/validation';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SubmitButton, TextField, linkClass } from '../components/auth/FormControls';
import { useCountdown } from '../hooks/useCountdown';
import { ApiError } from '../types/board';
import { useI18n } from '../i18n/I18nProvider';

interface Failure {
  message: string;
  /** The request may have reached the server; the user should check the list before retrying. */
  uncertain?: boolean;
}

export default function WorkspaceCreatePage() {
  const { t } = useI18n();
  const { request } = useAuth();
  const navigate = useNavigate();
  const [name, setName] = useState('');
  const [submitted, setSubmitted] = useState(false);
  const [serverError, setServerError] = useState<string>();
  const [failure, setFailure] = useState<Failure | null>(null);
  const [busy, setBusy] = useState(false);
  const wait = useCountdown();
  const inputRef = useRef<HTMLInputElement>(null);

  const fieldError = serverError ?? (submitted ? validateWorkspaceName(name) : undefined);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy || wait.active) return;
    setSubmitted(true);
    setFailure(null);
    setServerError(undefined);
    if (validateWorkspaceName(name)) {
      inputRef.current?.focus();
      return;
    }
    setBusy(true);
    try {
      const workspace = await createWorkspace(request, name);
      navigate(`/boards?workspace=${encodeURIComponent(workspace.id)}`, { replace: true });
    } catch (reason) {
      const code = problemCode(reason);
      if (fieldErrors(reason).name) {
        // Server messages are English; the only server-side name rule beyond ours is "visible characters".
        setServerError(validateWorkspaceName(name) ?? t('wsCreate.nameInvisible'));
        inputRef.current?.focus();
      } else if (code === 'WORKSPACE_LIMIT_REACHED') {
        setFailure({
          message: t('wsCreate.limit', { action: isFeatureAvailable('workspaceDeletion') ? t('wsCreate.limitDelete') : t('wsCreate.limitTransfer') }),
        });
      } else if (code === AuthErrorCode.RateLimitExceeded) {
        wait.start(retryAfterSeconds(reason) ?? 60);
        setFailure({ message: authErrorMessage(reason) });
      } else if (reason instanceof ApiError && reason.uncertain) {
        setFailure({ message: t('wsCreate.unknownResult'), uncertain: true });
      } else {
        setFailure({ message: authErrorMessage(reason, t('wsCreate.failed')) });
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <SettingsPage
      compact
      title={t('topbar.createWorkspaceMenu')}
      description={t('wsCreate.intro')}
      action={<Link className={linkClass} to="/workspaces">{t('wsCreate.back')}</Link>}
    >
      <form className="space-y-4 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 sm:p-6" onSubmit={handleSubmit} noValidate>
        <TextField
          label={t('workspaceSettings.nameLabel')}
          placeholder={t('wsCreate.nameExample')}
          autoComplete="organization"
          maxLength={WORKSPACE_NAME_MAX_LENGTH}
          value={name}
          inputRef={inputRef}
          error={fieldError}
          hint={(
            <div className="flex items-center justify-between gap-2">
              <span>{t('wsCreate.nameHint')}</span>
              <span className="tabular-nums font-medium">{name.trim().length}/{WORKSPACE_NAME_MAX_LENGTH}</span>
            </div>
          )}
          onChange={(event) => {
            setName(event.target.value);
            setServerError(undefined);
          }}
          required
          autoFocus
        />

        {failure && (
          <FormAlert tone="error">
            {failure.message}
            {failure.uncertain && <>{' '}{t('wsCreate.checkStart')}{' '}<Link className={linkClass} to="/workspaces">{t('invite.checkList')}</Link>{' '}{t('wsCreate.checkEnd')}</>}
          </FormAlert>
        )}

        <div className="sm:w-fit">
          <SubmitButton busy={busy} busyLabel={t('wsCreate.creating')} disabled={wait.active}>
            {wait.active ? t('verifyEmail.retryIn', { remaining: wait.remaining }) : t('wsCreate.submit')}
          </SubmitButton>
        </div>
      </form>
    </SettingsPage>
  );
}
