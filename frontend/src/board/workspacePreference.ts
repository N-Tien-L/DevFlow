const WORKSPACE_PREFERENCE_KEY = 'devflow.workspace.v1';

/** Last workspace the user looked at; used to preselect the global search scope. */
export function readWorkspacePreference(): string | null {
  try {
    const value = window.localStorage.getItem(WORKSPACE_PREFERENCE_KEY);
    return value && value.trim() ? value : null;
  } catch {
    return null;
  }
}

export function writeWorkspacePreference(workspaceId: string): void {
  try {
    if (workspaceId) window.localStorage.setItem(WORKSPACE_PREFERENCE_KEY, workspaceId);
  } catch {
    // Storage can be unavailable in private browsing; the picker still works for this session.
  }
}

/** Removes the stored workspace after it was deleted so no stale scope can be restored. */
export function clearWorkspacePreference(): void {
  try {
    window.localStorage.removeItem(WORKSPACE_PREFERENCE_KEY);
  } catch {
    // Storage can be unavailable in private browsing; nothing to clear.
  }
}
