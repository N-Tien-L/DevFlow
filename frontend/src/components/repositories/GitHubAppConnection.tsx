import type { BoardSummary } from '../../types/board';
import type {
  GitHubAppConnectionController,
  RepositoryConnection,
} from '../../hooks/useGitHubAppConnection';
import { FormAlert } from '../auth/FormControls';
import { LoadingSpinner } from '../common/UiPrimitives';
import { GitHubRepositoryPicker } from './GitHubRepositoryPicker';

interface GitHubAppConnectionProps {
  controller: GitHubAppConnectionController;
  boards: BoardSummary[];
  canManage: boolean;
  locked?: boolean;
  upgradeTarget: RepositoryConnection | null;
  onCancelUpgrade(): void;
  onConnectionSaved?(): void;
}

const actionButtonClass =
  'min-h-11 rounded-lg border border-indigo-200 bg-indigo-50 px-4 text-sm font-semibold text-indigo-700 hover:bg-indigo-100 disabled:opacity-60 dark:border-indigo-500/40 dark:bg-indigo-500/10 dark:text-indigo-300 dark:hover:bg-indigo-500/20 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500';

const primaryButtonClass =
  'min-h-11 rounded-lg bg-indigo-600 px-4 text-sm font-semibold text-white hover:bg-indigo-700 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500';

export function GitHubAppConnection({
  controller,
  boards,
  canManage,
  locked = false,
  upgradeTarget,
  onCancelUpgrade,
  onConnectionSaved,
}: GitHubAppConnectionProps) {
  if (!canManage) return null;

  const retryBlocked = controller.retryAfterSeconds !== null &&
    controller.retryAfterSeconds > 0;
  const onboardingBusy = locked || controller.startingInstallation ||
    controller.loadingInstallations || controller.loadingRepositories || controller.saving;
  const startDisabled = onboardingBusy || retryBlocked;

  return (
    <section
      aria-labelledby="github-app-onboarding-heading"
      className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 sm:p-5"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 id="github-app-onboarding-heading" className="text-base font-bold text-[var(--df-ink)]">
            Kết nối GitHub App
          </h2>
          <p className="mt-1 max-w-3xl text-sm leading-6 text-[var(--df-ink-secondary)]">
            Cài GitHub App hoặc chọn installation hiện có để liên kết repository mà không cần tạo webhook repository riêng.
          </p>
        </div>
        {controller.loadingInstallations && (
          <span role="status" className="inline-flex items-center gap-2 text-xs text-[var(--df-ink-secondary)]">
            <LoadingSpinner className="size-4 text-indigo-600" />
            Đang tải installation…
          </span>
        )}
      </div>

      {upgradeTarget && controller.installations.length === 0 && (
        <div className="mt-3 space-y-2">
          <FormAlert tone="info">
            Đang nâng cấp <strong className="break-all">{upgradeTarget.repository}</strong>.
            Tải installation đã cấp quyền để chọn repository và board.
          </FormAlert>
          <button
            type="button"
            onClick={onCancelUpgrade}
            className={actionButtonClass}
          >
            Hủy nâng cấp
          </button>
        </div>
      )}

      {controller.appUnavailable ? (
        <FormAlert tone="warning" className="mt-3">
          {controller.error ?? 'GitHub App chưa khả dụng vì cấu hình HTTPS công khai chưa hợp lệ. Hãy dùng webhook thủ công.'}
        </FormAlert>
      ) : (
        <>
          <div className="mt-4 flex flex-wrap gap-2">
            <button
              type="button"
              disabled={startDisabled}
              onClick={() => void controller.startInstallation(false)}
              className={primaryButtonClass}
            >
              {controller.startingInstallation ? 'Đang chuyển tới GitHub…' : 'Cài đặt GitHub App'}
            </button>
            <button
              type="button"
              disabled={startDisabled}
              onClick={() => void controller.startInstallation(true)}
              className={actionButtonClass}
            >
              Dùng installation hiện có
            </button>
            <button
              type="button"
              disabled={startDisabled}
              onClick={() => void controller.loadAuthorizedInstallations()}
              className={actionButtonClass}
            >
              {controller.loadingInstallations
                ? 'Đang tải installation…'
                : 'Tải installation đã cấp quyền'}
            </button>
          </div>

          {controller.notice && (
            <FormAlert tone="success" className="mt-3">{controller.notice}</FormAlert>
          )}
          {controller.error && (
            <FormAlert tone="error" className="mt-3">{controller.error}</FormAlert>
          )}

          {controller.installationsLoaded && controller.installations.length === 0 && (
            <FormAlert tone="info" className="mt-3">
              Chưa có installation GitHub App đang hoạt động. Installation có thể đang chờ tổ chức phê duyệt hoặc bạn đã hủy trên GitHub. Hoàn tất trên GitHub rồi nhấn “Tải installation đã cấp quyền”.
            </FormAlert>
          )}

          {controller.installations.length > 0 && (
            <fieldset disabled={locked || controller.startingInstallation} className="min-w-0">
              <GitHubRepositoryPicker
                key={upgradeTarget?.id ?? 'new'}
                installations={controller.installations}
                repositories={controller.repositories}
                repositoriesLoaded={controller.repositoriesLoaded}
                boards={boards}
                loadingRepositories={controller.loadingRepositories}
                saving={controller.saving}
                retryAfterSeconds={controller.retryAfterSeconds}
                upgradeTarget={upgradeTarget}
                onLoadRepositories={(installationId) => void controller.loadRepositories(installationId)}
                onClearRepositories={controller.clearRepositories}
                onCancelUpgrade={onCancelUpgrade}
                onSave={(selection) => {
                  void controller.saveConnection(selection).then((saved) => {
                    if (saved) onConnectionSaved?.();
                  });
                }}
              />
            </fieldset>
          )}
        </>
      )}
    </section>
  );
}
