import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { QRCodeSVG } from 'qrcode.react';
import {
  confirmMfaEnrollment, getMfaSettings, replaceMfaRecoveryCodes, startMfaEnrollment, startMfaGitHubEnrollment,
  type MfaEnrollment, type MfaSettings,
} from '../../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { AuthMutationRetryRequired } from '../../auth/AuthMutationRetryRequired';
import { useAccountSecurity, useAuth } from '../../auth/AuthProvider';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { redirectToProvider } from '../../auth/oauthUrl';
import { useCountdown } from '../../hooks/useCountdown';
import { usePageLifecycle } from '../../hooks/usePageLifecycle';
import type { SignInMethodsState } from '../../hooks/useSignInMethods';
import { ShieldCheckIcon } from '../common/Icons';
import { Panel } from '../common/Panel';
import { Badge } from '../common/UiPrimitives';
import { ApiError } from '../../types/board';
import { FormAlert, PasswordField, SecondaryButton, SubmitButton, TextField } from '../auth/FormControls';
import { RecoveryCodes } from './RecoveryCodes';
import { translate } from '../../i18n/translate';
import { useI18n } from '../../i18n/I18nProvider';

type Action = 'setup' | 'github' | 'confirm' | 'replace' | 'status';

function isRetryable(reason: unknown) {
  const kind = problemCode(reason);
  return reason instanceof ApiError && (
    (reason.status === 429 && kind === AuthErrorCode.RateLimitExceeded)
    || (reason.status === 503 && kind === AuthErrorCode.DatabaseBusy)
  );
}

export function MfaSettingsSection({ methods, githubReturn }: {
  methods: SignInMethodsState;
  githubReturn: boolean;
}) {
  const { t } = useI18n();
  const { request } = useAuth();
  const { finishMfaEnrollment, checkMfaEnrollment } = useAccountSecurity();
  const [settings, setSettings] = useState<MfaSettings | null>(null);
  const [enrollment, setEnrollment] = useState<MfaEnrollment | null>(null);
  const [codes, setCodes] = useState<readonly string[] | null>(null);
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(true);
  const [githubProof, setGitHubProof] = useState(githubReturn);
  const [confirmationUnknown, setConfirmationUnknown] = useState(false);
  const operation = useRef<{ action: Action; abort: AbortController } | null>(null);
  const reloadOnRestore = useRef(false);
  const codeInput = useRef<HTMLInputElement>(null);
  const { active: coolingDown, remaining, start: startWait } = useCountdown();

  const reconcile = useCallback(async (isConfirmation: boolean, signal: AbortSignal) => {
    try {
      const current = await (isConfirmation ? checkMfaEnrollment(signal) : getMfaSettings(request, signal));
      if (signal.aborted) return;
      if (isConfirmation && current.enabled) {
        finishMfaEnrollment('responseLost');
        return;
      }
      setSettings(current);
      setConfirmationUnknown(false);
      if (isConfirmation) setError(translate('mfa.notEnabled'));
    } catch (reason) {
      if (signal.aborted) return;
      if (isConfirmation && reason instanceof ApiError && reason.status === 401) {
        finishMfaEnrollment('responseLost');
        return;
      }
      if (isRetryable(reason)) startWait(retryAfterSeconds(reason) ?? 30);
      setError(isConfirmation
        ? translate('mfa.statusUnknown')
        : authErrorMessage(reason, translate('mfa.loadFailed')));
    }
  }, [checkMfaEnrollment, finishMfaEnrollment, request, startWait]);

  const readStatus = useCallback((isConfirmation: boolean) => {
    const abort = new AbortController();
    operation.current = { action: 'status', abort };
    void reconcile(isConfirmation, abort.signal).finally(() => {
      if (!abort.signal.aborted) {
        operation.current = null;
        setBusy(false);
      }
    });
  }, [reconcile]);

  useEffect(() => {
    readStatus(false);
    return () => operation.current?.abort.abort();
  }, [readStatus]);

  usePageLifecycle(() => {
    if (operation.current) {
      if (operation.current.action === 'confirm') setConfirmationUnknown(true);
      operation.current.abort.abort();
      operation.current = null;
      reloadOnRestore.current = true;
    }
    setEnrollment(null);
    setCodes(null);
    setPassword('');
    setCode('');
    setGitHubProof(false);
  }, () => {
    if (!reloadOnRestore.current) return;
    reloadOnRestore.current = false;
    setSettings(null);
    readStatus(confirmationUnknown);
  });

  useEffect(() => {
    if (!enrollment) return;
    codeInput.current?.focus();
    const timer = window.setTimeout(() => {
      if (operation.current) return;
      setEnrollment(null);
      setCode('');
      setError(translate('mfa.setupExpired'));
    }, Math.max(0, enrollment.deadline - performance.now()));
    return () => window.clearTimeout(timer);
  }, [enrollment]);

  async function run(action: Action) {
    if (busy || coolingDown || operation.current) return;
    if (action === 'confirm' && enrollment && performance.now() >= enrollment.deadline) {
      setEnrollment(null);
      setCode('');
      setError(t('mfa.setupExpired'));
      return;
    }
    const submittedCode = code.trim();
    if ((action === 'confirm' || action === 'replace') && !/^\d{6}$/.test(submittedCode)) {
      setError(t('mfa.needCode'));
      codeInput.current?.focus();
      return;
    }
    const abort = new AbortController();
    operation.current = { action, abort };
    setBusy(true);
    setError(null);
    setCode('');
    setPassword('');

    try {
      switch (action) {
        case 'github': {
          const result = await startMfaGitHubEnrollment(request, abort.signal);
          if (!abort.signal.aborted) redirectToProvider(result.authorizationUrl);
          break;
        }
        case 'setup': {
          const result = await startMfaEnrollment(request, githubProof ? null : password, abort.signal);
          if (abort.signal.aborted) return;
          setGitHubProof(false);
          if (performance.now() >= result.deadline) setError(t('mfa.setupExpired'));
          else setEnrollment(result);
          break;
        }
        case 'confirm': {
          if (!enrollment) return;
          const batch = await confirmMfaEnrollment(request, enrollment.enrollmentId, submittedCode, abort.signal);
          if (abort.signal.aborted) return;
          setEnrollment(null);
          finishMfaEnrollment(batch);
          break;
        }
        case 'replace': {
          const batch = await replaceMfaRecoveryCodes(request, submittedCode, abort.signal);
          if (abort.signal.aborted) return;
          setSettings({ enabled: true, unusedRecoveryCodes: batch.length });
          setCodes(batch);
          break;
        }
        case 'status':
          await reconcile(confirmationUnknown, abort.signal);
          break;
      }
    } catch (reason) {
      if (abort.signal.aborted) return;
      const kind = problemCode(reason);
      const retryable = isRetryable(reason);
      const renewed = reason instanceof AuthMutationRetryRequired;
      const unavailable = reason instanceof ApiError && reason.status === 503 && kind === AuthErrorCode.MfaUnavailable;
      const uncertain = reason instanceof ApiError && reason.uncertain && !retryable && !unavailable;
      if (action === 'setup' && githubProof && !retryable && !renewed && !unavailable) setGitHubProof(false);
      if (retryable) startWait(retryAfterSeconds(reason) ?? 30);

      if (action === 'confirm' && enrollment && performance.now() >= enrollment.deadline && !uncertain) {
        setEnrollment(null);
        setError(t('mfa.setupExpired'));
      } else if (renewed) {
        if (action === 'confirm' || action === 'replace') setCode(submittedCode);
        if (action === 'setup' && !githubProof) setPassword(password);
        setError(authErrorMessage(reason));
      } else if (kind === AuthErrorCode.InvalidMfaCode) {
        setError(t('mfa.wrongCode'));
        codeInput.current?.focus();
      } else if (kind === AuthErrorCode.MfaEnrollmentInvalid) {
        setEnrollment(null);
        setError(t('mfa.setupExpired'));
      } else if (kind === AuthErrorCode.MfaAlreadyEnabled) {
        setEnrollment(null);
        await reconcile(false, abort.signal);
      } else if (retryable || unavailable) {
        setError(authErrorMessage(reason));
      } else if (uncertain && (action === 'confirm' || action === 'replace')) {
        if (action === 'confirm') {
          setEnrollment(null);
          setConfirmationUnknown(true);
          await reconcile(true, abort.signal);
        } else {
          setSettings(null);
          setError(t('mfa.noNewCodes'));
          await reconcile(false, abort.signal);
        }
      } else if (uncertain && action === 'setup') {
        setSettings(null);
        setError(githubProof
          ? t('mfa.unknownConfirmGithub')
          : t('mfa.unknownRestart'));
        await reconcile(false, abort.signal);
      } else if (kind === AuthErrorCode.InvalidCredentials) {
        setError(t('deleteAccount.wrongPassword'));
      } else {
        setError(authErrorMessage(reason, t('mfa.actionFailed')));
      }
    } finally {
      if (!abort.signal.aborted) {
        operation.current = null;
        setBusy(false);
      }
    }
  }

  function submit(action: Action) {
    return (event: FormEvent<HTMLFormElement>) => {
      event.preventDefault();
      void run(action);
    };
  }

  const hasPassword = methods.status === 'ready' && methods.methods.hasPassword;
  const githubOnly = methods.status === 'ready' && !hasPassword && Boolean(methods.methods.github);
  const blocked = busy || coolingDown;
  const totpField = (
    <TextField
      label={t('mfa.codeLabel')}
      inputRef={(element) => { codeInput.current = element; }}
      inputMode="numeric"
      autoComplete="one-time-code"
      maxLength={6}
      value={code}
      onChange={(event) => { setCode(event.target.value); setError(null); }}
      readOnly={busy}
      required
    />
  );

  return (
    <Panel
      id="account-mfa-heading"
      icon={<ShieldCheckIcon />}
      title={t('mfa.title')}
      description={t('mfa.hint')}
      aside={settings && !confirmationUnknown && (
        <Badge tone={settings.enabled ? 'success' : 'neutral'}>{t(settings.enabled ? 'mfa.on' : 'mfa.off')}</Badge>
      )}
    >
      <div className="space-y-3">
      {error && <FormAlert tone="error">{error}</FormAlert>}
      {coolingDown && <p role="status" className="text-sm">{t('mfa.retryIn', { remaining })}</p>}
      {!settings || confirmationUnknown ? (
        busy
          ? <p role="status" className="text-sm">{t('mfa.checking')}</p>
          : <SecondaryButton disabled={blocked} onClick={() => void run('status')}>{t('mfa.recheck')}</SecondaryButton>
      ) : codes ? (
        <RecoveryCodes codes={codes} onDone={() => setCodes(null)} />
      ) : settings.enabled ? (
        <form className="max-w-lg space-y-3" onSubmit={submit('replace')}>
          <p className="text-sm">{t('mfa.enabled', { unusedRecoveryCodes: settings.unusedRecoveryCodes })}</p>
          <p className="text-sm text-[var(--df-ink-muted)]">{t('mfa.regenerateWarning')}</p>
          {totpField}
          <SubmitButton fit busy={busy} busyLabel={t('mfa.generating')} disabled={blocked}>{t('mfa.generate')}</SubmitButton>
        </form>
      ) : enrollment ? (
        <form className="max-w-lg space-y-3" onSubmit={submit('confirm')}>
          <p className="text-sm">{t('mfa.scan')}</p>
          <QRCodeSVG value={enrollment.provisioningUri} title={t('mfa.qrAlt')} size={176} marginSize={4} role="img" />
          <p className="text-sm">{t('mfa.setupKey')}{' '}<code className="break-all select-all">{enrollment.manualKey}</code></p>
          <p className="text-sm text-[var(--df-ink-muted)]">{t('mfa.signInAgain')}</p>
          {totpField}
          <SubmitButton fit busy={busy} busyLabel={t('mfa.verifying')} disabled={blocked}>{t('mfa.enable')}</SubmitButton>
          <SecondaryButton type="button" disabled={busy} onClick={() => {
            setEnrollment(null);
            setCode('');
            setError(null);
          }}>{t('mfa.cancelSetup')}</SecondaryButton>
        </form>
      ) : githubProof ? (
        <SecondaryButton disabled={blocked} onClick={() => void run('setup')}>{t('mfa.continueAfterGithub')}</SecondaryButton>
      ) : hasPassword ? (
        <form className="max-w-lg space-y-3" onSubmit={submit('setup')}>
          <p className="text-sm">{t('mfa.confirmPassword')}</p>
          <PasswordField
            label={t('deleteAccount.passwordLabel')}
            autoComplete="current-password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            readOnly={busy}
            required
          />
          <SubmitButton fit busy={busy} busyLabel={t('mfa.preparing')} disabled={blocked}>{t('mfa.setup')}</SubmitButton>
        </form>
      ) : githubOnly ? (
        <SecondaryButton disabled={blocked} onClick={() => void run('github')}>{t('mfa.confirmGithub')}</SecondaryButton>
      ) : (
        <p className="text-sm text-[var(--df-ink-muted)]">
          {methods.status === 'loading' ? t('connected.loading') : t('mfa.methodsUnavailable')}
        </p>
      )}
      </div>
    </Panel>
  );
}
