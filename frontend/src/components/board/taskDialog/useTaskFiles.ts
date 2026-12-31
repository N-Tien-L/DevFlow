import { useCallback, useEffect, useRef, useState } from 'react';
import { deleteTaskAttachment, isTaskAttachment, listTaskAttachments, uploadTaskAttachment } from '../../../api/boardApi';
import { useAuth } from '../../../auth/AuthProvider';
import type { TaskAttachment } from '../../../types/board';
import { useStableT } from '../../../utils/useStableT';
import { attachmentErrorMessage, formatBytes, isFileRefused } from '../attachmentText';

export const MAX_COMMENT_FILES = 10;
const DEFAULT_MAX_FILE_BYTES = 10_485_760;

export interface PendingFile {
  key: string;
  file: File;
  /** Set once the file is uploaded and waits for its comment. */
  attachmentId?: string;
}

/** The files of the task and the ones that wait in the composer. */
export function useCommentFiles(taskId: string, refreshVersion: number, enabled: boolean) {
  const t = useStableT();
  const { request } = useAuth();
  const [items, setItems] = useState<TaskAttachment[] | null>(null);
  const [listFailed, setListFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [pending, setPending] = useState<PendingFile[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [uploading, setUploading] = useState(false);
  const maxFileBytes = useRef(DEFAULT_MAX_FILE_BYTES);
  const pendingRef = useRef(pending);
  pendingRef.current = pending;
  const taskRef = useRef(taskId);
  taskRef.current = taskId;
  const controllerRef = useRef<AbortController | null>(null);
  const nextKey = useRef(0);
  /** The server may have published the comment although its answer was lost. */
  const unsureRef = useRef(false);

  const reload = useCallback(() => setAttempt((value) => value + 1), []);

  useEffect(() => {
    unsureRef.current = false;
    setItems(null);
    setPending([]);
    setError(null);
    setUploading(false);
    return () => controllerRef.current?.abort();
  }, [taskId]);

  useEffect(() => {
    if (!enabled) return undefined;
    const controller = new AbortController();
    setListFailed(false);
    listTaskAttachments(request, taskId, controller.signal).then((response) => {
      if (controller.signal.aborted) return;
      if (!Array.isArray(response?.items)) { setListFailed(true); return; }
      if (response.maxFileBytes > 0) maxFileBytes.current = response.maxFileBytes;
      setItems(response.items.filter(isTaskAttachment));
    }).catch(() => { if (!controller.signal.aborted) setListFailed(true); });
    return () => controller.abort();
  }, [attempt, enabled, refreshVersion, request, taskId]);

  const change = (next: PendingFile[]) => { pendingRef.current = next; setPending(next); };

  const add = (files: Iterable<File>) => {
    setError(null);
    let next = pendingRef.current;
    for (const file of files) {
      if (next.length >= MAX_COMMENT_FILES) {
        setError(t('taskComments.tooManyFiles', { max: MAX_COMMENT_FILES }));
        break;
      }
      if (file.size > maxFileBytes.current) {
        setError(t('taskAttachments.theFileIsOverThe', { value: formatBytes(maxFileBytes.current) }));
        continue;
      }
      nextKey.current += 1;
      next = [...next, { key: `file-${nextKey.current}`, file }];
    }
    change(next);
  };

  /** An uploaded file that no comment will name is deleted, so that it does not stay on the task. */
  const forget = async (files: PendingFile[]) => {
    let ids = files.flatMap((file) => file.attachmentId ?? []);
    if (ids.length === 0) return;
    try {
      if (unsureRef.current) {
        const { items: saved } = await listTaskAttachments(request, taskId);
        ids = ids.filter((id) => saved.some((item) => item.id === id && !item.commentId));
      }
      await Promise.all(ids.map((id) => deleteTaskAttachment(request, id)));
    } catch {
      // Without the list nothing is deleted: a file too many is better than a comment without its file.
      reload();
    }
  };

  const remove = (key: string) => {
    const file = pendingRef.current.find((item) => item.key === key);
    if (file) void forget([file]);
    change(pendingRef.current.filter((item) => item.key !== key));
  };

  /** Uploads what is not uploaded yet. Null when one failed: the reason is shown, and a refused file leaves the composer. */
  const upload = async (): Promise<string[] | null> => {
    const forTask = taskId;
    const controller = new AbortController();
    controllerRef.current = controller;
    setError(null);
    setUploading(true);
    try {
      for (const item of pendingRef.current) {
        if (item.attachmentId) continue;
        try {
          const saved = await uploadTaskAttachment(request, forTask, item.file, { signal: controller.signal });
          if (controller.signal.aborted || taskRef.current !== forTask) return null;
          change(pendingRef.current.map((entry) => entry.key === item.key ? { ...entry, attachmentId: saved.id } : entry));
        } catch (reason) {
          if (controller.signal.aborted || taskRef.current !== forTask) return null;
          setError(`${item.file.name}: ${attachmentErrorMessage(reason, maxFileBytes.current, t)}`);
          if (isFileRefused(reason)) change(pendingRef.current.filter((entry) => entry.key !== item.key));
          return null;
        }
      }
      return pendingRef.current.map((item) => item.attachmentId!);
    } finally {
      if (taskRef.current === forTask) setUploading(false);
    }
  };

  const unsure = () => { unsureRef.current = true; };
  const sent = () => { unsureRef.current = false; change([]); setError(null); reload(); };
  const uploadAgain = () => change(pendingRef.current.map(({ key, file }) => ({ key, file })));
  const discard = () => { void forget(pendingRef.current); change([]); setError(null); };

  const deleteListed = async (attachment: TaskAttachment) => {
    setError(null);
    try {
      await deleteTaskAttachment(request, attachment.id);
      setItems((current) => current?.filter((item) => item.id !== attachment.id) ?? null);
    } catch (reason) {
      setError(attachmentErrorMessage(reason, maxFileBytes.current, t));
      reload();
    }
  };

  const waiting = new Set(pending.map((item) => item.attachmentId));
  return {
    items,
    /** Files that belong to no comment. */
    loose: (items ?? []).filter((item) => !item.commentId && !waiting.has(item.id)),
    listFailed, pending, error, uploading, reload, add, remove, upload, sent, unsure, uploadAgain, discard, deleteListed,
  };
}
