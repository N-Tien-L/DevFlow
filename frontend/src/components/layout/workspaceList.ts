import { createContext, useContext, useEffect } from 'react';
import { listWorkspaces } from '../../api/boardApi';

// The rail and its page mount together. Share only concurrent reads within
// this route/session, never a settled role or a request from another user.
export function createWorkspaceLoader(): typeof listWorkspaces {
  let pending: ReturnType<typeof listWorkspaces> | undefined;
  let controller: AbortController;
  let readers = 0;
  return (request, signal) => {
    if (!signal) return listWorkspaces(request);
    if (signal.aborted) return Promise.reject(signal.reason);
    if (!pending) {
      controller = new AbortController();
      pending = listWorkspaces(request, controller.signal);
    }
    const current = pending;
    readers++;
    const release = () => {
      if (pending === current && --readers === 0) {
        pending = undefined;
        controller.abort();
      }
    };
    signal.addEventListener('abort', release, { once: true });
    return current.finally(() => {
      signal.removeEventListener('abort', release);
      if (pending === current) {
        pending = undefined;
        readers = 0;
      }
    });
  };
}

export const WorkspaceListContext = createContext(listWorkspaces);

// A denial from the authoritative endpoint overrides the navigation snapshot.
export const WorkspaceDeniedContext = createContext<(() => void) | null>(null);

export function useWorkspaceDenied(denied: boolean) {
  const revoke = useContext(WorkspaceDeniedContext);
  useEffect(() => {
    if (denied) revoke?.();
  }, [denied, revoke]);
}
