import { useCallback, useEffect, useRef, useState } from 'react';
import { ApiError } from '../types/board';

export function isDenied(error: unknown) {
  return error instanceof ApiError && (error.status === 403 || error.status === 404);
}

interface Loaded<T> {
  data: T | null;
  error: unknown;
  loading: boolean;
}

/** One request with its own state. A failed reload keeps the data, unless the access itself is gone. */
export function useLoaded<T>(load: (signal: AbortSignal) => Promise<T>, enabled: boolean) {
  const [state, setState] = useState<Loaded<T>>({ data: null, error: null, loading: true });
  const controllerRef = useRef<AbortController | null>(null);
  const reload = useCallback(() => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setState((current) => ({ ...current, loading: true }));
    load(controller.signal).then(
      (data) => { if (!controller.signal.aborted) setState({ data, error: null, loading: false }); },
      (error: unknown) => {
        if (!controller.signal.aborted) setState((current) => ({ data: isDenied(error) ? null : current.data, error, loading: false }));
      },
    );
  }, [load]);
  useEffect(() => {
    if (!enabled) return undefined;
    reload();
    return () => controllerRef.current?.abort();
  }, [enabled, reload]);
  return { ...state, reload, setState };
}
