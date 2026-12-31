import { useId, useState } from 'react';
import type { FormEvent } from 'react';
import type { BoardSummary } from '../../types/board';
import type {
  GitHubAppConnectionSelection,
  GitHubAppInstallation,
  GitHubAppRepository,
} from '../../types/githubApp';
import type { RepositoryConnection } from '../../hooks/useGitHubAppConnection';
import { FormAlert, SecondaryButton } from '../auth/FormControls';

interface GitHubRepositoryPickerProps {
  installations: GitHubAppInstallation[];
  repositories: GitHubAppRepository[];
  repositoriesLoaded: boolean;
  boards: BoardSummary[];
  loadingRepositories: boolean;
  saving: boolean;
  retryAfterSeconds: number | null;
  upgradeTarget: RepositoryConnection | null;
  onLoadRepositories(installationId: number): void;
  onClearRepositories(): void;
  onSave(selection: GitHubAppConnectionSelection): void;
  onCancelUpgrade(): void;
}

const selectClass =
  'mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 text-base text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500 sm:text-sm';

const primaryButtonClass =
  'min-h-11 rounded-lg bg-indigo-600 px-4 text-sm font-semibold text-white hover:bg-indigo-700 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500';

export function GitHubRepositoryPicker({
  installations,
  repositories,
  repositoriesLoaded,
  boards,
  loadingRepositories,
  saving,
  retryAfterSeconds,
  upgradeTarget,
  onLoadRepositories,
  onClearRepositories,
  onSave,
  onCancelUpgrade,
}: GitHubRepositoryPickerProps) {
  const confirmationId = useId();
  const [installationId, setInstallationId] = useState(0);
  const [repositoryId, setRepositoryId] = useState(0);
  const [boardId, setBoardId] = useState('');
  const [confirmedUpgrade, setConfirmedUpgrade] = useState(false);

  const retryBlocked = retryAfterSeconds !== null && retryAfterSeconds > 0;
  const effectiveBoardId = boardId || upgradeTarget?.boardId || '';
  const selectedRepository = repositories.find((item) => item.id === repositoryId) ?? null;
  const upgradeMismatch = Boolean(
    upgradeTarget &&
    selectedRepository &&
    selectedRepository.name.toLowerCase() !== upgradeTarget.repository.toLowerCase(),
  );
  const upgradeReady = !upgradeTarget ||
    Boolean(
      selectedRepository &&
      selectedRepository.name.toLowerCase() === upgradeTarget.repository.toLowerCase() &&
      confirmedUpgrade,
    );
  const canSave = Boolean(
    installations.some((item) => item.id === installationId) &&
    selectedRepository &&
    boards.some((board) => board.id === effectiveBoardId) &&
    !loadingRepositories &&
    !saving &&
    !retryBlocked &&
    upgradeReady,
  );

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!canSave) return;
    onSave({
      installationId,
      repositoryId,
      boardId: effectiveBoardId,
      ...(upgradeTarget ? { upgradeRepositoryId: upgradeTarget.id } : {}),
    });
  }

  return (
    <div className="mt-4 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-3 sm:p-4">
      {upgradeTarget && (
        <div className="mb-3 space-y-2">
          <FormAlert tone="info">
            Đang nâng cấp kết nối thủ công <strong className="break-all">{upgradeTarget.repository}</strong>.
            Chọn đúng repository đó và board đích; liên kết và lịch sử hiện có sẽ được giữ nguyên.
          </FormAlert>
          <button
            type="button"
            onClick={onCancelUpgrade}
            className="text-xs font-semibold text-indigo-700 underline-offset-4 hover:underline dark:text-indigo-300"
          >
            Hủy nâng cấp
          </button>
        </div>
      )}

      <form className="grid items-end gap-3 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_minmax(0,1fr)_auto]" onSubmit={submit}>
        <label className="block min-w-0 text-sm font-semibold text-[var(--df-ink)]">
          Installation GitHub
          <select
            aria-label="Installation GitHub"
            disabled={loadingRepositories || saving}
            value={installationId || ''}
            onChange={(event) => {
              const next = Number(event.target.value);
              setInstallationId(Number.isSafeInteger(next) ? next : 0);
              setRepositoryId(0);
              setConfirmedUpgrade(false);
              onClearRepositories();
            }}
            className={selectClass}
          >
            <option value="">Chọn installation</option>
            {installations.map((installation) => (
              <option key={installation.id} value={installation.id}>
                {installation.account} (#{installation.id})
              </option>
            ))}
          </select>
        </label>

        <div className="min-w-0">
          <button
            type="button"
            disabled={!installationId || loadingRepositories || retryBlocked}
            onClick={() => onLoadRepositories(installationId)}
            className="min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-sm font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            {loadingRepositories ? 'Đang tải repository…' : 'Tải repository'}
          </button>
        </div>

        <label className="block min-w-0 text-sm font-semibold text-[var(--df-ink)]">
          Repository
          <select
            aria-label="Repository"
            value={repositoryId || ''}
            onChange={(event) => {
              const next = Number(event.target.value);
              setRepositoryId(Number.isSafeInteger(next) ? next : 0);
              setConfirmedUpgrade(false);
            }}
            disabled={loadingRepositories || repositories.length === 0}
            className={selectClass}
          >
            <option value="">Chọn repository</option>
            {repositories.map((repository) => (
              <option key={repository.id} value={repository.id}>
                {repository.name}
              </option>
            ))}
          </select>
        </label>

        <label className="block min-w-0 text-sm font-semibold text-[var(--df-ink)]">
          Board
          <select
            aria-label="Board"
            value={effectiveBoardId}
            onChange={(event) => setBoardId(event.target.value)}
            className={selectClass}
          >
            <option value="">Chọn board</option>
            {boards.map((board) => (
              <option key={board.id} value={board.id}>{board.name}</option>
            ))}
          </select>
        </label>

        <button
          type="submit"
          disabled={!canSave}
          className={`${primaryButtonClass} lg:col-span-4 lg:justify-self-end`}
        >
          {saving
            ? 'Đang lưu…'
            : upgradeTarget
              ? 'Xác nhận nâng cấp'
              : 'Lưu kết nối'}
        </button>
      </form>

      {repositoriesLoaded && repositories.length === 0 && (
        <p className="mt-3 text-xs text-[var(--df-ink-secondary)]">
          Không có repository nào bạn quản trị và installation có thể truy cập.
        </p>
      )}

      {upgradeMismatch && (
        <p role="status" className="mt-3 text-xs text-amber-900 dark:text-amber-200">
          Chọn đúng repository {upgradeTarget?.repository} để nâng cấp kết nối hiện có.
        </p>
      )}

      {upgradeTarget && !upgradeMismatch && selectedRepository && (
        <label htmlFor={confirmationId} className="mt-3 flex items-start gap-2 text-sm text-[var(--df-ink)]">
          <input
            id={confirmationId}
            type="checkbox"
            checked={confirmedUpgrade}
            onChange={(event) => setConfirmedUpgrade(event.target.checked)}
            className="mt-1 size-4 rounded border-[var(--df-border)]"
          />
          <span>
            Tôi xác nhận chuyển kết nối hiện có sang GitHub App và giữ nguyên liên kết, lịch sử của repository này.
          </span>
        </label>
      )}

      {upgradeTarget && (
        <div className="mt-3">
          <SecondaryButton onClick={onCancelUpgrade}>Hủy</SecondaryButton>
        </div>
      )}
    </div>
  );
}
