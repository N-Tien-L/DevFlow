import { useRef, useState } from 'react';
import { isFeatureAvailable } from '../config/features';
import type { FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { createWorkspace } from '../api/boardApi';
import { AuthErrorCode, fieldErrors, problemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { authErrorMessage } from '../auth/authErrorMessage';
import { WORKSPACE_NAME_MAX_LENGTH, validateWorkspaceName } from '../auth/validation';
import { ArrowRightIcon, GitPullRequestIcon, KanbanIcon, UsersIcon } from '../components/common/Icons';
import { Avatar, RoleBadge } from '../components/common/UiPrimitives';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SubmitButton, TextField, linkClass, secondaryButtonClass } from '../components/auth/FormControls';
import { useCountdown } from '../hooks/useCountdown';
import { ApiError } from '../types/board';
import { useI18n } from '../i18n/I18nProvider';

interface Failure {
  message: string;
  /** The request may have reached the server; the user should check the list before retrying. */
  uncertain?: boolean;
}

const ideas = ['wsCreate.ideaProduct', 'wsCreate.ideaMobile', 'wsCreate.ideaPlatform'] as const;
const benefits = [
  ['wsCreate.benefitBoards', KanbanIcon],
  ['wsCreate.benefitGit', GitPullRequestIcon],
  ['wsCreate.benefitMembers', UsersIcon],
] as const;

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

  function update(value: string) {
    setName(value);
    setServerError(undefined);
  }

  const previewName = name.trim() || t('wsCreate.ideaProduct');

  return (
    <SettingsPage
      section="workspaces"
      title={t('wsCreate.submit')}
      description={t('wsCreate.intro')}
      back={(
        <Link className="inline-flex min-h-9 items-center gap-1.5 rounded-sm text-sm font-medium text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]" to="/workspaces">
          <ArrowRightIcon className="size-4 rotate-180" />
          {t('wsSelect.title')}
        </Link>
      )}
    >
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-[minmax(0,1.25fr)_minmax(0,0.9fr)] lg:items-start">
        <form className="min-w-0 space-y-5 rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 shadow-[0_1px_2px_rgba(35,30,25,0.05)] sm:p-6" onSubmit={handleSubmit} noValidate>
          <TextField
            label={t('workspaceSettings.nameLabel')}
            aside={<span className="text-xs font-medium tabular-nums text-[var(--df-ink-muted)]">{name.trim().length}/{WORKSPACE_NAME_MAX_LENGTH}</span>}
            placeholder={t('wsCreate.nameExample')}
            autoComplete="organization"
            maxLength={WORKSPACE_NAME_MAX_LENGTH}
            value={name}
            inputRef={inputRef}
            error={fieldError}
            hint={t('wsCreate.nameHint')}
            onChange={(event) => update(event.target.value)}
            required
            autoFocus
          />

          <div className="space-y-2">
            <p id="workspace-name-ideas" className="text-xs font-medium text-[var(--df-ink-muted)]">{t('wsCreate.ideas')}</p>
            <div role="group" aria-labelledby="workspace-name-ideas" className="flex flex-wrap gap-1.5">
              {ideas.map((key) => (
                <button
                  key={key}
                  type="button"
                  className="min-h-8 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-2.5 text-xs font-medium text-[var(--df-ink-muted)] hover:border-[var(--df-brand)] hover:text-[var(--df-ink)]"
                  onClick={() => {
                    update(t(key));
                    inputRef.current?.focus();
                  }}
                >
                  {t(key)}
                </button>
              ))}
            </div>
          </div>

          {failure && (
            <FormAlert tone="error">
              {failure.message}
              {failure.uncertain && <>{' '}{t('wsCreate.checkStart')}{' '}<Link className={linkClass} to="/workspaces">{t('invite.checkList')}</Link>{' '}{t('wsCreate.checkEnd')}</>}
            </FormAlert>
          )}

          <div className="flex flex-col gap-2.5 border-t border-[var(--df-border)] pt-4 sm:flex-row">
            <div className="sm:w-fit">
              <SubmitButton busy={busy} busyLabel={t('wsCreate.creating')} disabled={wait.active}>
                {wait.active ? t('verifyEmail.retryIn', { remaining: wait.remaining }) : <>{t('wsCreate.submit')}<ArrowRightIcon className="size-4" /></>}
              </SubmitButton>
            </div>
            <Link className={secondaryButtonClass} to="/workspaces">{t('common.cancel')}</Link>
          </div>
        </form>

        <aside
          aria-hidden="true"
          className="min-w-0 rounded-2xl border border-[var(--df-border)] bg-[var(--df-canvas)] bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:14px_14px] p-5"
        >
          <p className="text-xs font-semibold text-[var(--df-ink-muted)]">{t('wsCreate.preview')}</p>
          <div className="mt-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 shadow-[0_4px_16px_rgba(35,30,25,0.06)]">
            <div className="flex items-center gap-3">
              <Avatar seed={previewName} name={previewName} size="lg" className="rounded-xl" />
              <div className="min-w-0 flex-1">
                <p className="truncate text-sm font-semibold">{previewName}</p>
                <p className="mt-1"><RoleBadge role="OWNER" /></p>
              </div>
            </div>
            <ul className="mt-4 space-y-2 border-t border-[var(--df-border)] pt-3.5 text-xs text-[var(--df-ink-muted)]">
              {benefits.map(([key, Icon]) => (
                <li key={key} className="flex items-center gap-2">
                  <span className="grid size-5 shrink-0 place-items-center rounded-md bg-[var(--df-tint)] text-[var(--df-on-tint)]"><Icon className="size-3" /></span>
                  <span>{t(key)}</span>
                </li>
              ))}
            </ul>
          </div>
        </aside>
      </div>
    </SettingsPage>
  );
}
