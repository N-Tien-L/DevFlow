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

export const MAX_CUSTOM_FIELDS = 20;
export const MAX_CUSTOM_FIELD_NAME = 80;
export const MAX_SELECT_OPTIONS = 30;
export const MAX_SELECT_OPTION_LENGTH = 100;

export const CUSTOM_FIELD_TYPE_LABEL: Record<CustomFieldType, string> = {
  TEXT: 'Văn bản',
  NUMBER: 'Số',
  SELECT: 'Lựa chọn',
  DATE: 'Ngày',
};

const FIELD_TYPES: CustomFieldType[] = ['TEXT', 'NUMBER', 'SELECT', 'DATE'];

export interface BoardCustomFieldsModalProps {
  boardId: string;
  isAdminOrOwner: boolean;
  canManage: boolean;
  onClose(): void;
  onChanged(): void;
}

function customFieldErrorMessage(reason: unknown): string {
  const code = problemCode(reason);
  if (code === 'CUSTOM_FIELD_FORBIDDEN' || (reason instanceof ApiError && reason.status === 403)) {
    return 'Chỉ Quản trị viên (ADMIN) hoặc Chủ sở hữu (OWNER) mới có quyền quản lý trường tùy chỉnh.';
  }
  if (code === 'CUSTOM_FIELD_NAME_TAKEN') {
    return 'Tên trường tùy chỉnh này đã tồn tại trên bảng.';
  }
  if (code === 'CUSTOM_FIELD_LIMIT_REACHED') {
    return `Mỗi bảng chỉ có tối đa ${MAX_CUSTOM_FIELDS} trường tùy chỉnh.`;
  }
  if (code === 'CUSTOM_FIELD_NAME_REQUIRED' || code === 'CUSTOM_FIELD_NAME_TOO_LONG' || code === 'VALIDATION_FAILED') {
    return `Tên trường phải có từ 1 đến ${MAX_CUSTOM_FIELD_NAME} ký tự.`;
  }
  if (code === 'INVALID_CUSTOM_FIELD_TYPE') {
    return 'Kiểu dữ liệu của trường không hợp lệ.';
  }
  if (code === 'FIELD_TYPE_IMMUTABLE') {
    return 'Không thể thay đổi kiểu dữ liệu sau khi đã tạo trường.';
  }
  if (code === 'INVALID_CUSTOM_FIELD_OPTIONS') {
    return `Trường Lựa chọn cần 1–${MAX_SELECT_OPTIONS} giá trị không trùng lặp (mỗi giá trị tối đa ${MAX_SELECT_OPTION_LENGTH} ký tự).`;
  }
  if (code === 'BOARD_ARCHIVED') {
    return 'Bảng đã lưu trữ nên không thể thay đổi trường tùy chỉnh.';
  }
  if (code === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
    return `Bạn thao tác quá nhanh. Vui lòng thử lại sau ${retryAfterSeconds(reason) ?? 5} giây.`;
  }
  if (reason instanceof ApiError && reason.status === 401) {
    return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
  }
  if (reason instanceof ApiError && reason.status === 404) {
    return 'Bảng hoặc trường tùy chỉnh không còn tồn tại.';
  }
  return 'Không thể lưu thay đổi trường tùy chỉnh. Vui lòng thử lại.';
}

function validateFieldName(raw: string): string | null {
  const trimmed = raw.trim();
  if (!trimmed || [...trimmed].length > MAX_CUSTOM_FIELD_NAME) {
    return `Tên trường phải có từ 1 đến ${MAX_CUSTOM_FIELD_NAME} ký tự.`;
  }
  return null;
}

function validateOptionDraft(raw: string, existing: readonly string[]): string | null {
  const trimmed = raw.trim();
  if (!trimmed) {
    return 'Nhập nội dung lựa chọn trước khi thêm.';
  }
  if ([...trimmed].length > MAX_SELECT_OPTION_LENGTH) {
    return `Mỗi lựa chọn tối đa ${MAX_SELECT_OPTION_LENGTH} ký tự.`;
  }
  if (existing.length >= MAX_SELECT_OPTIONS) {
    return `Tối đa ${MAX_SELECT_OPTIONS} lựa chọn cho một trường.`;
  }
  if (existing.some((opt) => opt.toLowerCase() === trimmed.toLowerCase())) {
    return 'Lựa chọn này đã tồn tại trong danh sách.';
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
        setLoadError('Không tải được danh sách trường tùy chỉnh.');
      }
    } finally {
      if (!signal?.aborted && mountedRef.current) {
        setLoading(false);
      }
    }
  }, [boardId, request]);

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
    const validation = validateOptionDraft(newOptionInput, newOptions);
    if (validation) {
      setModalError(validation);
      return;
    }
    setNewOptions((current) => [...current, newOptionInput.trim()]);
    setNewOptionInput('');
    setModalError(null);
  };

  const addEditOption = () => {
    const validation = validateOptionDraft(editOptionInput, editOptions);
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

    const nameError = validateFieldName(newName);
    if (nameError) {
      setModalError(nameError);
      return;
    }
    if (fields.length >= MAX_CUSTOM_FIELDS) {
      setModalError(`Mỗi bảng chỉ có tối đa ${MAX_CUSTOM_FIELDS} trường tùy chỉnh.`);
      return;
    }

    let resolvedOptions = newOptions;
    if (newType === 'SELECT') {
      const pendingOpt = newOptionInput.trim();
      if (pendingOpt) {
        const optError = validateOptionDraft(pendingOpt, newOptions);
        if (optError) {
          setModalError(optError);
          return;
        }
        resolvedOptions = [...newOptions, pendingOpt];
      }
      if (resolvedOptions.length === 0) {
        setModalError('Trường Lựa chọn phải có ít nhất 1 giá trị.');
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
        setModalError(customFieldErrorMessage(reason));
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
    const nameError = validateFieldName(editName);
    if (nameError) {
      setModalError(nameError);
      return;
    }

    let resolvedOptions = editOptions;
    if (field.fieldType === 'SELECT') {
      const pendingOpt = editOptionInput.trim();
      if (pendingOpt) {
        const optError = validateOptionDraft(pendingOpt, editOptions);
        if (optError) {
          setModalError(optError);
          return;
        }
        resolvedOptions = [...editOptions, pendingOpt];
      }
      if (resolvedOptions.length === 0) {
        setModalError('Trường Lựa chọn phải có ít nhất 1 giá trị.');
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
        setModalError(customFieldErrorMessage(reason));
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
        setModalError(customFieldErrorMessage(reason));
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
      className="devflow-dialog m-auto max-h-[min(92dvh,760px)] w-[calc(100vw-20px)] max-w-2xl overflow-hidden rounded-2xl border border-slate-200/90 bg-white p-0 text-slate-900 shadow-2xl sm:rounded-3xl"
    >
      <div className="flex items-start justify-between gap-3 border-b border-slate-200/90 px-5 py-4">
        <div className="min-w-0">
          <h2 id="board-custom-fields-title" className="flex items-center gap-2 text-base font-bold text-slate-950">
            <ListIcon className="size-4 text-indigo-600" />
            <span>Trường tùy chỉnh của bảng</span>
          </h2>
          <p className="mt-1 text-xs leading-5 text-slate-600">
            Định nghĩa metadata bổ sung (Văn bản, Số, Lựa chọn, Ngày) cho công việc trên bảng. Tối đa {MAX_CUSTOM_FIELDS} trường.
          </p>
        </div>
        <button
          type="button"
          onClick={requestClose}
          disabled={busy}
          aria-label="Đóng quản lý trường tùy chỉnh"
          className="grid size-9 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-800 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
        >
          <XIcon className="size-4" />
        </button>
      </div>

      <div className="max-h-[calc(92dvh-260px)] overflow-y-auto px-5 py-4">
        {!isAdminOrOwner && (
          <div className="mb-3 flex items-start gap-2 rounded-xl border border-slate-200 bg-slate-50 px-3 py-2.5 text-xs text-slate-700" role="status">
            <LockIcon className="mt-0.5 size-3.5 shrink-0 text-slate-500" />
            <span>Chỉ Quản trị viên (ADMIN) hoặc Chủ sở hữu (OWNER) mới có thể thêm, sửa hoặc xóa trường tùy chỉnh. Bạn đang xem ở chế độ chỉ đọc.</span>
          </div>
        )}

        {isAdminOrOwner && !canManage && (
          <div className="mb-3 flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2.5 text-xs text-amber-900" role="status">
            <LockIcon className="mt-0.5 size-3.5 shrink-0 text-amber-700" />
            <span>Bảng đang lưu trữ hoặc ngoại tuyến nên tạm khóa chỉnh sửa trường tùy chỉnh.</span>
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
              Thử lại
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
            <span>Đang tải trường tùy chỉnh…</span>
          </div>
        ) : fields.length === 0 ? (
          <p className="rounded-xl border border-dashed border-slate-300 bg-slate-50/70 px-3 py-6 text-center text-xs text-slate-600">
            Bảng chưa có trường tùy chỉnh nào.
          </p>
        ) : (
          <ul className="space-y-2.5" aria-label="Danh sách trường tùy chỉnh">
            {fields.map((field) => {
              const editing = editingId === field.id;
              const confirming = confirmDeleteId === field.id;
              return (
                <li key={field.id} className="rounded-xl border border-slate-200/90 bg-white px-3.5 py-3">
                  {editing ? (
                    <div className="space-y-2.5">
                      <div className="flex flex-wrap items-center gap-2">
                        <input
                          aria-label={`Tên trường ${field.name}`}
                          value={editName}
                          maxLength={MAX_CUSTOM_FIELD_NAME}
                          disabled={busy}
                          onChange={(event) => setEditName(event.target.value)}
                          className="min-h-9 min-w-0 flex-1 rounded-lg border border-slate-300 px-2.5 text-sm focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                        />
                        <span className="rounded-md bg-slate-100 px-2 py-1 text-[11px] font-semibold text-slate-600">
                          {CUSTOM_FIELD_TYPE_LABEL[field.fieldType]}
                        </span>
                        <label className="inline-flex items-center gap-1.5 text-xs font-medium text-slate-700">
                          <input
                            type="checkbox"
                            checked={editRequired}
                            disabled={busy}
                            onChange={(event) => setEditRequired(event.target.checked)}
                            className="size-3.5 rounded border-slate-300 text-indigo-600"
                          />
                          <span>Bắt buộc</span>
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
                                  aria-label={`Xóa lựa chọn ${option}`}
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
                              aria-label="Thêm lựa chọn khi sửa"
                              value={editOptionInput}
                              maxLength={MAX_SELECT_OPTION_LENGTH}
                              disabled={busy}
                              placeholder="Nhập lựa chọn mới…"
                              onChange={(event) => setEditOptionInput(event.target.value)}
                              onKeyDown={(event) => {
                                if (event.key === 'Enter') {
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
                              <span>Thêm</span>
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
                          {saving ? 'Đang lưu…' : 'Lưu'}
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
                          Hủy
                        </button>
                      </div>
                    </div>
                  ) : (
                    <div className="flex items-start justify-between gap-2">
                      <div className="min-w-0 flex-1">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className="truncate text-sm font-semibold text-slate-900">{field.name}</span>
                          <span className="rounded-md bg-indigo-50 px-2 py-0.5 text-[11px] font-semibold text-indigo-700">
                            {CUSTOM_FIELD_TYPE_LABEL[field.fieldType]}
                          </span>
                          {field.required && (
                            <span className="rounded-md bg-amber-50 px-2 py-0.5 text-[11px] font-semibold text-amber-800 ring-1 ring-inset ring-amber-200">
                              Bắt buộc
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
                            aria-label={`Sửa trường ${field.name}`}
                            className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
                          >
                            <EditPencilIcon className="size-4" />
                          </button>
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => setConfirmDeleteId(confirming ? null : field.id)}
                            aria-label={`Xóa trường ${field.name}`}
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
                      <span>Xóa trường này và toàn bộ giá trị đã lưu trên các công việc?</span>
                      <span className="flex items-center gap-1.5">
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void handleDelete(field)}
                          className="inline-flex min-h-8 items-center rounded-lg bg-rose-600 px-2.5 font-semibold text-white transition hover:bg-rose-700 disabled:opacity-60"
                        >
                          {deletingId === field.id ? 'Đang xóa…' : 'Xác nhận xóa'}
                        </button>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => setConfirmDeleteId(null)}
                          className="inline-flex min-h-8 items-center rounded-lg px-2 font-semibold text-rose-800 hover:bg-rose-100"
                        >
                          Hủy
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
            <legend className="text-xs font-bold uppercase tracking-wider text-slate-500">
              Thêm trường mới ({fields.length}/{MAX_CUSTOM_FIELDS})
            </legend>

            <div className="grid grid-cols-1 gap-2 sm:grid-cols-12">
              <input
                aria-label="Tên trường mới"
                placeholder="Ví dụ: Môi trường, Ngân sách, Ngày triển khai…"
                value={newName}
                maxLength={MAX_CUSTOM_FIELD_NAME}
                onChange={(event) => setNewName(event.target.value)}
                className="min-h-10 rounded-xl border border-slate-300 bg-white px-3 text-sm focus:border-indigo-500 focus:outline-none focus:ring-4 focus:ring-indigo-500/15 sm:col-span-6"
              />
              <select
                aria-label="Kiểu trường mới"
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
                  <option key={type} value={type}>{CUSTOM_FIELD_TYPE_LABEL[type]}</option>
                ))}
              </select>
              <label className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-slate-200 bg-white px-3 text-xs font-semibold text-slate-700 sm:col-span-3">
                <input
                  type="checkbox"
                  checked={newRequired}
                  onChange={(event) => setNewRequired(event.target.checked)}
                  className="size-4 rounded border-slate-300 text-indigo-600"
                />
                <span>Bắt buộc</span>
              </label>
            </div>

            {newType === 'SELECT' && (
              <div className="space-y-2 rounded-xl border border-slate-200 bg-white p-3">
                <div className="flex flex-wrap gap-1.5">
                  {newOptions.length === 0 ? (
                    <span className="text-xs text-slate-500">Chưa có lựa chọn nào. Thêm ít nhất 1 lựa chọn bên dưới.</span>
                  ) : (
                    newOptions.map((option) => (
                      <span
                        key={option}
                        className="inline-flex items-center gap-1 rounded-full bg-indigo-50 px-2.5 py-0.5 text-xs font-semibold text-indigo-800"
                      >
                        <span>{option}</span>
                        <button
                          type="button"
                          aria-label={`Bỏ lựa chọn ${option}`}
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
                    aria-label="Giá trị lựa chọn mới"
                    value={newOptionInput}
                    maxLength={MAX_SELECT_OPTION_LENGTH}
                    placeholder="Ví dụ: Production, Staging…"
                    onChange={(event) => setNewOptionInput(event.target.value)}
                    onKeyDown={(event) => {
                      if (event.key === 'Enter') {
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
                    <span>Thêm lựa chọn</span>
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
                <span>{saving ? 'Đang thêm…' : 'Thêm trường'}</span>
              </button>
            </div>
          </fieldset>
        </form>
      )}
    </dialog>
  );
}
