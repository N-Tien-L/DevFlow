import { useEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import { areFilterStatesEqual, criteriaToFilterState, filterStateToCriteria, type BoardFilterState } from '../../board/boardFilters';
import { filterPresetErrorMessage } from '../../board/boardBulkErrors';
import type { BoardFilterPreset, FilterPresetScope } from '../../types/board';
import { BookmarkIcon, PlusIcon, XIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

interface FilterPresetsBarProps {
  presets: readonly BoardFilterPreset[];
  loading: boolean;
  loadError: string | null;
  currentFilters: BoardFilterState;
  currentUserId?: string;
  canManageBoardPresets: boolean;
  disabled: boolean;
  validLabelIds?: ReadonlySet<string>;
  onApplyPreset: (preset: BoardFilterPreset) => void;
  onSavePreset: (input: { name: string; scope: FilterPresetScope; criteria: ReturnType<typeof filterStateToCriteria> }, signal: AbortSignal) => Promise<void>;
  onDeletePreset: (presetId: string, signal: AbortSignal) => Promise<void>;
  onRetryLoad?: () => void;
}

export function FilterPresetsBar({
  presets,
  loading,
  loadError,
  currentFilters,
  currentUserId,
  canManageBoardPresets,
  disabled,
  validLabelIds,
  onApplyPreset,
  onSavePreset,
  onDeletePreset,
  onRetryLoad,
}: FilterPresetsBarProps) {
  const { t } = useI18n();
  const [formOpen, setFormOpen] = useState(false);
  const [name, setName] = useState('');
  const [scope, setScope] = useState<FilterPresetScope>('USER');
  const [saving, setSaving] = useState(false);
  const [deletingId, setDeletingId] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const actionControllerRef = useRef<AbortController | null>(null);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      actionControllerRef.current?.abort();
      actionControllerRef.current = null;
    };
  }, []);

  useEffect(() => {
    if (!canManageBoardPresets && scope === 'BOARD') {
      setScope('USER');
    }
  }, [canManageBoardPresets, scope]);

  const actionBusy = saving || deletingId !== null;

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    if (actionControllerRef.current) return;
    const trimmed = name.trim();
    if (!trimmed) {
      setActionError(t('filterPresets.enterAFilterName'));
      return;
    }
    if ([...trimmed].length > 80) {
      setActionError(t('boardBulkErrors.filterNamesCanBeAt'));
      return;
    }
    const controller = new AbortController();
    actionControllerRef.current = controller;
    setSaving(true);
    setActionError(null);
    try {
      await onSavePreset({
        name: trimmed,
        scope: canManageBoardPresets ? scope : 'USER',
        criteria: filterStateToCriteria(currentFilters),
      }, controller.signal);
      if (mountedRef.current && !controller.signal.aborted) {
        setName('');
        setScope('USER');
        setFormOpen(false);
      }
    } catch (reason) {
      if (mountedRef.current && !controller.signal.aborted) {
        setActionError(filterPresetErrorMessage(reason, t('filterPresets.couldNotSaveTheFilter'), t));
      }
    } finally {
      if (actionControllerRef.current === controller) {
        actionControllerRef.current = null;
      }
      if (mountedRef.current) {
        setSaving(false);
      }
    }
  };

  const handleDelete = async (preset: BoardFilterPreset) => {
    if (actionControllerRef.current) return;
    const controller = new AbortController();
    actionControllerRef.current = controller;
    setDeletingId(preset.id);
    setActionError(null);
    try {
      await onDeletePreset(preset.id, controller.signal);
    } catch (reason) {
      if (mountedRef.current && !controller.signal.aborted) {
        setActionError(filterPresetErrorMessage(reason, t('filterPresets.couldNotDeleteTheFilter'), t));
      }
    } finally {
      if (actionControllerRef.current === controller) {
        actionControllerRef.current = null;
      }
      if (mountedRef.current) {
        setDeletingId(null);
      }
    }
  };

  return (
    <div
      className="mt-2 border-t border-slate-100 pt-2"
      data-testid="filter-presets-bar"
      aria-label={t('filterPresets.savedFilters')}
    >
      <div className="flex flex-wrap items-center gap-1.5">
        <span className="inline-flex items-center gap-1 pr-1 text-[11px] font-semibold text-slate-500">
          <BookmarkIcon className="size-3.5 text-slate-400" />
          <span>{t('filterPresets.savedFilters2')}</span>
        </span>

        {loading && presets.length === 0 && (
          <span className="inline-flex items-center gap-1.5 text-[11px] text-slate-500">
            <LoadingSpinner className="size-3 text-indigo-600" />
            <span>{t('common.loading')}</span>
          </span>
        )}

        {!loading && presets.length === 0 && !loadError && (
          <span className="text-xs text-slate-600">{t('filterPresets.noSavedFiltersYet')}</span>
        )}

        {presets.map((preset) => {
          const presetFilterState = criteriaToFilterState(preset.criteria, validLabelIds);
          const isActive = areFilterStatesEqual(currentFilters, presetFilterState);
          const canDelete = !disabled && (
            preset.scope === 'BOARD'
              ? canManageBoardPresets
              : Boolean(currentUserId && preset.ownerUserId === currentUserId)
          );
          const isDeleting = deletingId === preset.id;

          return (
            <div
              key={preset.id}
              className={clsx(
                'inline-flex max-w-[240px] items-center rounded-full border text-[11px] font-semibold transition',
                isActive
                  ? 'border-indigo-300 bg-indigo-50 text-indigo-800'
                  : 'border-slate-200/90 bg-slate-50/80 text-slate-700 hover:border-slate-300 hover:bg-white',
              )}
            >
              <button
                type="button"
                aria-pressed={isActive}
                onClick={() => onApplyPreset(preset)}
                className="inline-flex min-h-9 min-w-0 items-center gap-1.5 rounded-l-full px-2.5 py-0.5 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                title={preset.scope === 'BOARD' ? t('filterPresets.sharedBoardFilter', { name: preset.name }) : t('filterPresets.personalFilter', { name: preset.name })}
              >
                <span
                  className={clsx(
                    'shrink-0 rounded px-1 py-0.25 text-[9px] font-bold uppercase tracking-wide',
                    preset.scope === 'BOARD'
                      ? 'bg-violet-100 text-violet-700'
                      : 'bg-slate-200/80 text-slate-600',
                  )}
                >
                  {preset.scope === 'BOARD' ? t('filterPresets.board') : t('filterPresets.personal')}
                </span>
                <span className="truncate">{preset.name}</span>
              </button>
              {canDelete && (
                <button
                  type="button"
                  disabled={actionBusy}
                  onClick={() => void handleDelete(preset)}
                  aria-label={t('filterPresets.deleteFilter', { name: preset.name })}
                  className="grid size-8 shrink-0 place-items-center rounded-r-full pr-0.5 text-slate-400 transition hover:bg-rose-50 hover:text-rose-600 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-40"
                >
                  {isDeleting ? <LoadingSpinner className="size-3" /> : <XIcon className="size-3" />}
                </button>
              )}
            </div>
          );
        })}

        {!disabled && !formOpen && (
          <button
            type="button"
            disabled={actionBusy}
            onClick={() => {
              if (actionBusy) return;
              setFormOpen(true);
              setActionError(null);
            }}
            data-testid="open-save-preset-button"
            className="inline-flex min-h-9 items-center gap-1 rounded-full border border-dashed border-indigo-300 bg-indigo-50/50 px-2.5 text-[11px] font-semibold text-indigo-700 transition hover:border-indigo-400 hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
          >
            <PlusIcon className="size-3" />
            <span>{t('filterPresets.saveFilter')}</span>
          </button>
        )}

        {loadError && (
          <span className="inline-flex items-center gap-1.5 text-[11px] font-medium text-rose-700" role="alert">
            <span>{loadError}</span>
            {onRetryLoad && (
              <button
                type="button"
                onClick={onRetryLoad}
                className="underline decoration-rose-400 underline-offset-2 hover:text-rose-900"
              >
                {t('common.retry')}
              </button>
            )}
          </span>
        )}
      </div>

      {formOpen && !disabled && (
        <form
          onSubmit={(event) => void handleSubmit(event)}
          className="mt-2 flex flex-wrap items-center gap-2 rounded-xl border border-indigo-200/80 bg-indigo-50/40 p-2"
          data-testid="save-preset-form"
        >
          <label className="sr-only" htmlFor="filter-preset-name-input">{t('filterPresets.filterName')}</label>
          <input
            id="filter-preset-name-input"
            type="text"
            maxLength={80}
            value={name}
            onChange={(event) => setName(event.target.value)}
            placeholder={t('filterPresets.filterNameEGUrgent')}
            disabled={actionBusy}
            className="min-h-10 min-w-0 flex-[1_1_200px] rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-xs text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-500 focus:ring-2 focus:ring-indigo-500/20"
          />

          <label className="sr-only" htmlFor="filter-preset-scope-select">{t('filterPresets.filterScope')}</label>
          <select
            id="filter-preset-scope-select"
            value={canManageBoardPresets ? scope : 'USER'}
            onChange={(event) => setScope(event.target.value as FilterPresetScope)}
            disabled={actionBusy || !canManageBoardPresets}
            className="min-h-8 rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-xs font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-100 disabled:text-slate-500"
          >
            <option value="USER">{t('filterPresets.personal')}</option>
            {canManageBoardPresets && <option value="BOARD">{t('filterPresets.sharedWithTheBoard')}</option>}
          </select>

          <button
            type="submit"
            disabled={actionBusy}
            className="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-indigo-600 px-3 py-1 text-xs font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
          >
            {saving && <LoadingSpinner className="size-3 text-white" />}
            <span>{t('boardCustomFields.save')}</span>
          </button>
          <button
            type="button"
            disabled={actionBusy}
            onClick={() => {
              setFormOpen(false);
              setActionError(null);
            }}
            className="inline-flex min-h-8 items-center rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-xs font-semibold text-slate-600 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-slate-400 disabled:opacity-50"
          >
            {t('common.cancel')}
          </button>
        </form>
      )}

      {actionError && (
        <p className="mt-1.5 text-xs font-medium text-rose-700" role="alert" data-testid="filter-preset-error">
          {actionError}
        </p>
      )}
    </div>
  );
}
