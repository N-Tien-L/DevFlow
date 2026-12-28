import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import clsx from 'clsx';
import {
  createBoardCustomField,
  deleteBoardCustomField,
  listBoardCustomFields,
  updateBoardCustomField,
} from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { ApiError, type BoardCustomField, type CustomFieldType } from '../../types/board';
import {
  AlertCircleIcon,
  EditPencilIcon,
  ListIcon,
  LockIcon,
  PlusIcon,
  TrashIcon,
  XIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';
import type { MessageKey } from '../../i18n/messages.vi';

export const MAX_CUSTOM_FIELDS = 20;
export const MAX_CUSTOM_FIELD_NAME = 80;
export const MAX_SELECT_OPTIONS = 30;
export const MAX_SELECT_OPTION_LENGTH = 100;

export const CUSTOM_FIELD_TYPE_LABEL: Record<CustomFieldType, MessageKey> = {
  TEXT: 'boardCustomFields.text',
  NUMBER: 'boardCustomFields.number',
  SELECT: 'boardCustomFields.select',
  DATE: 'boardCustomFields.date',
};

const FIELD_TYPES: CustomFieldType[] = ['TEXT', 'NUMBER', 'SELECT', 'DATE'];

export interface BoardCustomFieldsModalProps {
  boardId: string;
  isAdminOrOwner: boolean;
  canManage: boolean;
  onClose(): void;
  onChanged(): void;
}

function customFieldErrorMessage(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'CUSTOM_FIELD_FORBIDDEN' || (reason instanceof ApiError && reason.status === 403)) {
    return t('boardCustomFields.onlyAdminsAdminOrOwners');
  }
  if (code === 'CUSTOM_FIELD_NAME_TAKEN') {
    return t('boardCustomFields.aCustomFieldWithThis');
  }
  if (code === 'CUSTOM_FIELD_LIMIT_REACHED') {
    return t('boardCustomFields.eachBoardCanHaveAt', { maxCustomFields: MAX_CUSTOM_FIELDS });
  }
  if (code === 'CUSTOM_FIELD_NAME_REQUIRED' || code === 'CUSTOM_FIELD_NAME_TOO_LONG' || code === 'VALIDATION_FAILED') {
    return t('boardCustomFields.fieldNamesMustBe1', { maxCustomFieldName: MAX_CUSTOM_FIELD_NAME });
  }
  if (code === 'INVALID_CUSTOM_FIELD_TYPE') {
    return t('boardCustomFields.theFieldTypeIsNot');
  }
  if (code === 'FIELD_TYPE_IMMUTABLE') {
    return t('boardCustomFields.theTypeCannotChangeAfter');
  }
  if (code === 'INVALID_CUSTOM_FIELD_OPTIONS') {
    return t('boardCustomFields.aSelectFieldNeeds1', { maxSelectOptions: MAX_SELECT_OPTIONS, maxSelectOptionLength: MAX_SELECT_OPTION_LENGTH });
  }
  if (code === 'BOARD_ARCHIVED') {
    return t('boardCustomFields.theBoardIsArchivedSo');
  }
  if (code === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
    return t('boardCustomFields.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  if (reason instanceof ApiError && reason.status === 401) {
    return t('boardBulkErrors.yourSessionHasExpiredPlease');
  }
  if (reason instanceof ApiError && reason.status === 404) {
    return t('boardCustomFields.theBoardOrCustomField');
  }
  return t('boardCustomFields.couldNotSaveTheCustom');
}

function validateFieldName(raw: string, t: Translate): string | null {
  const trimmed = raw.trim();
  if (!trimmed || [...trimmed].length > MAX_CUSTOM_FIELD_NAME) {
    return t('boardCustomFields.fieldNamesMustBe1', { maxCustomFieldName: MAX_CUSTOM_FIELD_NAME });
  }
  return null;
}

function validateOptionDraft(raw: string, existing: readonly string[], t: Translate): string | null {
  const trimmed = raw.trim();
  if (!trimmed) {
    return t('boardCustomFields.typeAnOptionBeforeAdding');
  }
  if ([...trimmed].length > MAX_SELECT_OPTION_LENGTH) {
    return t('boardCustomFields.eachOptionCanBeAt', { maxSelectOptionLength: MAX_SELECT_OPTION_LENGTH });
  }
  if (existing.length >= MAX_SELECT_OPTIONS) {
    return t('boardCustomFields.aFieldCanHaveAt', { maxSelectOptions: MAX_SELECT_OPTIONS });
  }
  if (existing.some((opt) => opt.toLowerCase() === trimmed.toLowerCase())) {
    return t('boardCustomFields.thisOptionIsAlreadyIn');
  }
  return null;
}

export function BoardCustomFieldsModal({
  boardId,
  isAdminOrOwner,
  canManage,
  onClose,
  onChanged,
}: BoardCustomFieldsModalProps) {
  const t = useStableT();
  const { request } = useAuth();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const mountedRef = useRef(true);
  const busyRef = useRef(false);
  const mutationControllerRef = useRef<AbortController | null>(null);

  const [fields, setFields] = useState<BoardCustomField[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [modalError, setModalError] = useState<string | null>(null);

  // Create form state
  const [newName, setNewName] = useState('');
  const [newType, setNewType] = useState<CustomFieldType>('TEXT');
  const [newRequired, setNewRequired] = useState(false);
  const [newOptions, setNewOptions] = useState<string[]>([]);
  const [newOptionInput, setNewOptionInput] = useState('');

  // Inline edit state
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editName, setEditName] = useState('');
  const [editRequired, setEditRequired] = useState(false);
  const [editOptions, setEditOptions] = useState<string[]>([]);
  const [editOptionInput, setEditOptionInput] = useState('');

  // Delete confirmation & busy state
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [deletingId, setDeletingId] = useState<string | null>(null);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      mutationControllerRef.current?.abort();
      mutationControllerRef.current = null;
      busyRef.current = false;
    };
  }, []);

  const loadFields = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setLoadError(null);
    try {
      const result = await listBoardCustomFields(request, boardId, signal);
      if (!signal?.aborted && mountedRef.current) {
        setFields(Array.isArray(result) ? result : []);
      }
    } catch {
      if (!signal?.aborted && mountedRef.current) {
        setLoadError(t('boardCustomFields.couldNotLoadTheCustom'));
      }
    } finally {
      if (!signal?.aborted && mountedRef.current) {
        setLoading(false);
      }
    }
  }, [boardId, request, t]);

  useEffect(() => {
    const controller = new AbortController();
    void loadFields(controller.signal);
    return () => controller.abort();
  }, [loadFields]);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog || dialog.open) return;
    if (typeof dialog.showModal === 'function') dialog.showModal();
    else dialog.setAttribute('open', '');
  }, []);

  const requestClose = () => {
    if (busyRef.current) return;
    dialogRef.current?.close?.();
    onClose();
  };

  const addCreateOption = () => {
    const validation = validateOptionDraft(newOptionInput, newOptions, t);
    if (validation) {
      setModalError(validation);
      return;
    }
    setNewOptions((current) => [...current, newOptionInput.trim()]);
    setNewOptionInput('');
    setModalError(null);
  };

  const addEditOption = () => {
    const validation = validateOptionDraft(editOptionInput, editOptions, t);
    if (validation) {
      setModalError(validation);
      return;
    }
    setEditOptions((current) => [...current, editOptionInput.trim()]);
    setEditOptionInput('');
    setModalError(null);
  };

  const handleCreate = async (event: FormEvent) => {
    event.preventDefault();
    if (!canManage || busyRef.current) return;

    const nameError = validateFieldName(newName, t);
    if (nameError) {
      setModalError(nameError);
      return;
    }
    if (fields.length >= MAX_CUSTOM_FIELDS) {
      setModalError(t('boardCustomFields.eachBoardCanHaveAt', { maxCustomFields: MAX_CUSTOM_FIELDS }));
      return;
    }

    let resolvedOptions = newOptions;
    if (newType === 'SELECT') {
      const pendingOpt = newOptionInput.trim();
      if (pendingOpt) {
        const optError = validateOptionDraft(pendingOpt, newOptions, t);
        if (optError) {
          setModalError(optError);
          return;
        }
        resolvedOptions = [...newOptions, pendingOpt];
      }
      if (resolvedOptions.length === 0) {
        setModalError(t('boardCustomFields.aSelectFieldNeedsAt'));
        return;
      }
    }

    const controller = new AbortController();
    mutationControllerRef.current = controller;
    busyRef.current = true;
    setSaving(true);
    setModalError(null);
    try {
      const created = await createBoardCustomField(
        request,
        boardId,
        {
          name: newName,
          fieldType: newType,
          options: newType === 'SELECT' ? resolvedOptions : undefined,
          required: newRequired,
        },
        controller.signal,
      );
      if (controller.signal.aborted || !mountedRef.current) return;
      setFields((current) => [...current, created].sort((a, b) => a.position - b.position));
      setNewName('');
      setNewType('TEXT');
      setNewRequired(false);
      setNewOptions([]);
      setNewOptionInput('');
      onChanged();
    } catch (reason) {
      if (!controller.signal.aborted && mountedRef.current) {
        setModalError(customFieldErrorMessage(reason, t));
      }
    } finally {
      if (mutationControllerRef.current === controller) {
        mutationControllerRef.current = null;
      }
      busyRef.current = false;
      if (mountedRef.current) {
        setSaving(false);
      }
    }
  };

  const startEdit = (field: BoardCustomField) => {
    setEditingId(field.id);
    setEditName(field.name);
    setEditRequired(field.required);
    setEditOptions([...field.options]);
    setEditOptionInput('');
    setConfirmDeleteId(null);
    setModalError(null);
  };

  const handleSaveEdit = async (field: BoardCustomField) => {
    if (!canManage || busyRef.current) return;
    const nameError = validateFieldName(editName, t);
    if (nameError) {
      setModalError(nameError);
      return;
    }

    let resolvedOptions = editOptions;
    if (field.fieldType === 'SELECT') {
      const pendingOpt = editOptionInput.trim();
      if (pendingOpt) {
        const optError = validateOptionDraft(pendingOpt, editOptions, t);
        if (optError) {
          setModalError(optError);
          return;
        }
        resolvedOptions = [...editOptions, pendingOpt];
      }
      if (resolvedOptions.length === 0) {
        setModalError(t('boardCustomFields.aSelectFieldNeedsAt'));
        return;
      }
    }

    const controller = new AbortController();
    mutationControllerRef.current = controller;
    busyRef.current = true;
    setSaving(true);
    setModalError(null);
    try {
      const updated = await updateBoardCustomField(
        request,
        boardId,
        field.id,
        {
          name: editName,
          required: editRequired,
          ...(field.fieldType === 'SELECT' ? { options: resolvedOptions } : {}),
        },
        controller.signal,
      );
      if (controller.signal.aborted || !mountedRef.current) return;
      setFields((current) => current.map((item) => (item.id === updated.id ? updated : item)));
      setEditingId(null);
      setEditOptionInput('');
      onChanged();
    } catch (reason) {
      if (!controller.signal.aborted && mountedRef.current) {
        setModalError(customFieldErrorMessage(reason, t));
      }
    } finally {
      if (mutationControllerRef.current === controller) {
        mutationControllerRef.current = null;
      }
      busyRef.current = false;
      if (mountedRef.current) {
        setSaving(false);
      }
    }
  };

  const handleDelete = async (field: BoardCustomField) => {
    if (!canManage || busyRef.current) return;
    const controller = new AbortController();
    mutationControllerRef.current = controller;
    busyRef.current = true;
    setDeletingId(field.id);
    setModalError(null);
    try {
      await deleteBoardCustomField(request, boardId, field.id, controller.signal);
      if (controller.signal.aborted || !mountedRef.current) return;
      setFields((current) => current
        .filter((item) => item.id !== field.id)
        .map((item, idx) => ({ ...item, position: idx })));
      setConfirmDeleteId(null);
      onChanged();
    } catch (reason) {
      if (!controller.signal.aborted && mountedRef.current) {
        setModalError(customFieldErrorMessage(reason, t));
      }
    } finally {
      if (mutationControllerRef.current === controller) {
        mutationControllerRef.current = null;
      }
      busyRef.current = false;
      if (mountedRef.current) {
        setDeletingId(null);
      }
    }
  };

  const busy = saving || deletingId !== null;

  return (
    <dialog
      ref={dialogRef}
      onCancel={(event) => {
        event.preventDefault();
        requestClose();
      }}
      onClick={(event) => {
        if (event.target === dialogRef.current) requestClose();
      }}
      aria-labelledby="board-custom-fields-title"
      className="devflow-dialog m-auto max-h-[min(92dvh,760px)] w-[calc(100vw-20px)] max-w-2xl devflow-scroll overflow-y-auto rounded-xl border border-slate-200 bg-white p-0 text-slate-900 shadow-xl"
    >
      <div className="sticky top-0 z-10 flex items-start justify-between gap-3 border-b border-slate-200 bg-white px-4 py-3 sm:px-5 sm:py-4">
        <div className="min-w-0">
          <h2 id="board-custom-fields-title" className="flex items-center gap-2 text-base font-bold text-slate-950">
            <ListIcon className="size-4 text-indigo-600" />
            <span>{t('boardCustomFields.boardCustomFields')}</span>
          </h2>
          <p className="mt-1 text-xs leading-5 text-slate-600">
            {t('boardCustomFields.addUpToFieldsTo', { maxCustomFields: MAX_CUSTOM_FIELDS })}
          </p>
        </div>
        <button
          type="button"
          onClick={requestClose}
          disabled={busy}
          aria-label={t('boardCustomFields.closeCustomFieldSettings')}
          className="grid size-9 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-800 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
        >
          <XIcon className="size-4" />
        </button>
      </div>

      <div className="px-4 py-4 sm:px-5">
        {!isAdminOrOwner && (
          <div className="mb-3 flex items-start gap-2 rounded-xl border border-slate-200 bg-slate-50 px-3 py-2.5 text-xs text-slate-700" role="status">
            <LockIcon className="mt-0.5 size-3.5 shrink-0 text-slate-500" />
            <span>{t('boardCustomFields.onlyAdminsAdminOrOwners2')}</span>
          </div>
        )}

        {isAdminOrOwner && !canManage && (
          <div className="mb-3 flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2.5 text-xs text-amber-900" role="status">
            <LockIcon className="mt-0.5 size-3.5 shrink-0 text-amber-700" />
            <span>{t('boardCustomFields.theBoardIsArchivedOr')}</span>
          </div>
        )}

        {loadError && (
          <div className="mb-3 flex items-center justify-between gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-900" role="alert">
            <span>{loadError}</span>
            <button
              type="button"
              onClick={() => void loadFields()}
              className="rounded-lg bg-white px-2.5 py-1 font-semibold text-amber-900 ring-1 ring-amber-300 hover:bg-amber-100"
            >
              {t('common.retry')}
            </button>
          </div>
        )}

        {modalError && !canManage && (
          <div className="mb-3 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800" role="alert">
            <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
            <span>{modalError}</span>
          </div>
        )}

        {loading ? (
          <div className="flex items-center gap-2 py-8 text-sm text-slate-600" role="status">
            <LoadingSpinner className="size-4 text-indigo-600" />
            <span>{t('boardCustomFields.loadingCustomFields')}</span>
          </div>
        ) : fields.length === 0 ? (
          <p className="rounded-xl border border-dashed border-slate-300 bg-slate-50/70 px-3 py-6 text-center text-xs text-slate-600">
            {t('boardCustomFields.thisBoardHasNoCustom')}
          </p>
        ) : (
          <ul className="space-y-2.5" aria-label={t('boardCustomFields.customFieldList')}>
            {fields.map((field) => {
              const editing = editingId === field.id;
              const confirming = confirmDeleteId === field.id;
              return (
                <li key={field.id} className="rounded-xl border border-slate-200/90 bg-white px-3.5 py-3">
                  {editing ? (
                    <div className="space-y-2.5">
                      <div className="flex flex-wrap items-center gap-2">
                        <input
                          aria-label={t('boardCustomFields.fieldName', { name: field.name })}
                          value={editName}
                          maxLength={MAX_CUSTOM_FIELD_NAME}
                          disabled={busy}
                          onChange={(event) => setEditName(event.target.value)}
                          className="min-h-9 min-w-0 flex-1 rounded-lg border border-slate-300 px-2.5 text-sm focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                        />
                        <span className="rounded-md bg-slate-100 px-2 py-1 text-[11px] font-semibold text-slate-600">
                          {t(CUSTOM_FIELD_TYPE_LABEL[field.fieldType])}
                        </span>
                        <label className="inline-flex items-center gap-1.5 text-xs font-medium text-slate-700">
                          <input
                            type="checkbox"
                            checked={editRequired}
                            disabled={busy}
                            onChange={(event) => setEditRequired(event.target.checked)}
                            className="size-3.5 rounded border-slate-300 text-indigo-600"
                          />
                          <span>{t('boardCustomFields.required')}</span>
                        </label>
                      </div>

                      {field.fieldType === 'SELECT' && (
                        <div className="space-y-2 rounded-lg border border-slate-200/80 bg-slate-50/70 p-2.5">
                          <div className="flex flex-wrap gap-1.5">
                            {editOptions.map((option) => (
                              <span
                                key={option}
                                className="inline-flex items-center gap-1 rounded-full bg-white px-2.5 py-0.5 text-xs font-medium text-slate-700 ring-1 ring-inset ring-slate-200"
                              >
                                <span>{option}</span>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={t('boardCustomFields.removeOption', { option })}
                                  onClick={() => setEditOptions((cur) => cur.filter((o) => o !== option))}
                                  className="text-slate-400 hover:text-rose-600"
                                >
                                  <XIcon className="size-3" />
                                </button>
                              </span>
                            ))}
                          </div>
                          <div className="flex gap-1.5">
                            <input
                              aria-label={t('boardCustomFields.addAnOptionWhileEditing')}
                              value={editOptionInput}
                              maxLength={MAX_SELECT_OPTION_LENGTH}
                              disabled={busy}
                              placeholder={t('boardCustomFields.typeANewOption')}
                              onChange={(event) => setEditOptionInput(event.target.value)}
                              onKeyDown={(event) => {
                                if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                                  event.preventDefault();
                                  addEditOption();
                                }
                              }}
                              className="min-h-8 min-w-0 flex-1 rounded-lg border border-slate-300 bg-white px-2.5 text-xs focus:border-indigo-500 focus:outline-none"
                            />
                            <button
                              type="button"
                              disabled={busy}
                              onClick={addEditOption}
                              className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-slate-300 bg-white px-2.5 text-xs font-semibold text-slate-700 hover:bg-slate-50"
                            >
                              <PlusIcon className="size-3" />
                              <span>{t('boardCustomFields.add')}</span>
                            </button>
                          </div>
                        </div>
                      )}

                      <div className="flex items-center gap-2">
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void handleSaveEdit(field)}
                          className="inline-flex min-h-8 items-center rounded-lg bg-indigo-600 px-3 text-xs font-semibold text-white transition hover:bg-indigo-700 disabled:opacity-60"
                        >
                          {saving ? t('workspaceSettings.saving') : t('boardCustomFields.save')}
                        </button>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => {
                            setEditingId(null);
                            setModalError(null);
                          }}
                          className="inline-flex min-h-8 items-center rounded-lg px-2.5 text-xs font-semibold text-slate-600 hover:bg-slate-100"
                        >
                          {t('common.cancel')}
                        </button>
                      </div>
                    </div>
                  ) : (
                    <div className="flex items-start justify-between gap-2">
                      <div className="min-w-0 flex-1">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className="truncate text-sm font-semibold text-slate-900">{field.name}</span>
                          <span className="rounded-md bg-indigo-50 px-2 py-0.5 text-[11px] font-semibold text-indigo-700">
                            {t(CUSTOM_FIELD_TYPE_LABEL[field.fieldType])}
                          </span>
                          {field.required && (
                            <span className="rounded-md bg-amber-50 px-2 py-0.5 text-[11px] font-semibold text-amber-800 ring-1 ring-inset ring-amber-200">
                              {t('boardCustomFields.required')}
                            </span>
                          )}
                        </div>
                        {field.fieldType === 'SELECT' && field.options.length > 0 && (
                          <div className="mt-1.5 flex flex-wrap gap-1">
                            {field.options.map((option) => (
                              <span
                                key={option}
                                className="rounded-full bg-slate-100 px-2 py-0.5 text-[11px] font-medium text-slate-700"
                              >
                                {option}
                              </span>
                            ))}
                          </div>
                        )}
                      </div>

                      {canManage && (
                        <div className="flex shrink-0 items-center gap-1">
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => startEdit(field)}
                            aria-label={t('boardCustomFields.editField', { name: field.name })}
                            className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
                          >
                            <EditPencilIcon className="size-4" />
                          </button>
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => setConfirmDeleteId(confirming ? null : field.id)}
                            aria-label={t('boardCustomFields.deleteField', { name: field.name })}
                            aria-expanded={confirming}
                            className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-rose-50 hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-50"
                          >
                            <TrashIcon className="size-4" />
                          </button>
                        </div>
                      )}
                    </div>
                  )}

                  {confirming && !editing && canManage && (
                    <div className="mt-2.5 flex flex-wrap items-center justify-between gap-2 rounded-lg bg-rose-50 px-3 py-2 text-xs text-rose-800">
                      <span>{t('boardCustomFields.deleteThisFieldAndAll')}</span>
                      <span className="flex items-center gap-1.5">
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void handleDelete(field)}
                          className="inline-flex min-h-8 items-center rounded-lg bg-rose-600 px-2.5 font-semibold text-white transition hover:bg-rose-700 disabled:opacity-60"
                        >
                          {deletingId === field.id ? t('boardCustomFields.deleting') : t('boardCustomFields.confirmDelete')}
                        </button>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => setConfirmDeleteId(null)}
                          className="inline-flex min-h-8 items-center rounded-lg px-2 font-semibold text-rose-800 hover:bg-rose-100"
                        >
                          {t('common.cancel')}
                        </button>
                      </span>
                    </div>
                  )}
                </li>
              );
            })}
          </ul>
        )}
      </div>

      {canManage && (
        <form onSubmit={(event) => void handleCreate(event)} className="border-t border-slate-200/90 bg-slate-50/70 px-5 py-4">
          {modalError && (
            <div className="mb-3 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800" role="alert">
              <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
              <span>{modalError}</span>
            </div>
          )}

          <fieldset disabled={busy} className="space-y-3">
            <legend className="text-xs font-semibold text-[var(--df-ink-secondary)]">
              {t('boardCustomFields.addAField', { count: fields.length, maxCustomFields: MAX_CUSTOM_FIELDS })}
            </legend>

            <div className="grid grid-cols-1 gap-2 sm:grid-cols-12">
              <input
                aria-label={t('boardCustomFields.newFieldName')}
                placeholder={t('boardCustomFields.forExampleEnvironment')}
                value={newName}
                maxLength={MAX_CUSTOM_FIELD_NAME}
                onChange={(event) => setNewName(event.target.value)}
                className="min-h-10 rounded-xl border border-slate-300 bg-white px-3 text-sm focus:border-indigo-500 focus:outline-none focus:ring-4 focus:ring-indigo-500/15 sm:col-span-6"
              />
              <select
                aria-label={t('boardCustomFields.newFieldType')}
                value={newType}
                onChange={(event) => {
                  const nextType = event.target.value as CustomFieldType;
                  setNewType(nextType);
                  if (nextType !== 'SELECT') {
                    setNewOptions([]);
                    setNewOptionInput('');
                  }
                  setModalError(null);
                }}
                className="min-h-10 rounded-xl border border-slate-300 bg-white px-3 text-sm font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-4 focus:ring-indigo-500/15 sm:col-span-3"
              >
                {FIELD_TYPES.map((type) => (
                  <option key={type} value={type}>{t(CUSTOM_FIELD_TYPE_LABEL[type])}</option>
                ))}
              </select>
              <label className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-slate-200 bg-white px-3 text-xs font-semibold text-slate-700 sm:col-span-3">
                <input
                  type="checkbox"
                  checked={newRequired}
                  onChange={(event) => setNewRequired(event.target.checked)}
                  className="size-4 rounded border-slate-300 text-indigo-600"
                />
                <span>{t('boardCustomFields.required')}</span>
              </label>
            </div>

            {newType === 'SELECT' && (
              <div className="space-y-2 rounded-xl border border-slate-200 bg-white p-3">
                <div className="flex flex-wrap gap-1.5">
                  {newOptions.length === 0 ? (
                    <span className="text-xs text-slate-500">{t('boardCustomFields.noOptionsYetAddAt')}</span>
                  ) : (
                    newOptions.map((option) => (
                      <span
                        key={option}
                        className="inline-flex items-center gap-1 rounded-full bg-indigo-50 px-2.5 py-0.5 text-xs font-semibold text-indigo-800"
                      >
                        <span>{option}</span>
                        <button
                          type="button"
                          aria-label={t('boardCustomFields.discardOption', { option })}
                          onClick={() => setNewOptions((cur) => cur.filter((o) => o !== option))}
                          className="text-indigo-500 hover:text-rose-600"
                        >
                          <XIcon className="size-3" />
                        </button>
                      </span>
                    ))
                  )}
                </div>
                <div className="flex gap-2">
                  <input
                    aria-label={t('boardCustomFields.newOptionValue')}
                    value={newOptionInput}
                    maxLength={MAX_SELECT_OPTION_LENGTH}
                    placeholder={t('boardCustomFields.forExampleProductionStaging')}
                    onChange={(event) => setNewOptionInput(event.target.value)}
                    onKeyDown={(event) => {
                      if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                        event.preventDefault();
                        addCreateOption();
                      }
                    }}
                    className="min-h-9 min-w-0 flex-1 rounded-lg border border-slate-300 px-3 text-xs focus:border-indigo-500 focus:outline-none"
                  />
                  <button
                    type="button"
                    onClick={addCreateOption}
                    className="inline-flex min-h-9 items-center gap-1 rounded-lg border border-slate-300 bg-slate-50 px-3 text-xs font-semibold text-slate-700 hover:bg-slate-100"
                  >
                    <PlusIcon className="size-3.5" />
                    <span>{t('boardCustomFields.addOption')}</span>
                  </button>
                </div>
              </div>
            )}

            <div className="flex justify-end">
              <button
                type="submit"
                disabled={busy || fields.length >= MAX_CUSTOM_FIELDS}
                className={clsx(
                  'inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 disabled:cursor-not-allowed disabled:opacity-60',
                )}
              >
                {saving ? <LoadingSpinner className="size-4 text-white" /> : <PlusIcon className="size-4" />}
                <span>{saving ? t('boardCustomFields.adding') : t('boardCustomFields.addField')}</span>
              </button>
            </div>
          </fieldset>
        </form>
      )}
    </dialog>
  );
}
