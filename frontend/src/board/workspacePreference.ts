const WORKSPACE_PREFERENCE_KEY = 'devflow.workspace.v1';

// Several people can sign in to one browser, so each account has its own last workspace.
const keyOf = (userId: string) => `${WORKSPACE_PREFERENCE_KEY}:${userId}`;

/** Last workspace this user looked at; preselects the board and the global search scope. */
export function readWorkspacePreference(userId: string | undefined): string | null {
  if (!userId) return null;
  try {
    const value = window.localStorage.getItem(keyOf(userId));
    return value && value.trim() ? value : null;
  } catch {
    return null;
  }
}

export function writeWorkspacePreference(userId: string | undefined, workspaceId: string): void {
  if (!userId || !workspaceId) return;
  try {
    window.localStorage.setItem(keyOf(userId), workspaceId);
  } catch {
    // Storage can be unavailable in private browsing; the picker still works for this session.
  }
}

/** Removes the stored workspace after it was deleted so no stale scope can be restored. */
export function clearWorkspacePreference(userId: string | undefined): void {
  try {
    // Earlier versions kept one value for all accounts.
    window.localStorage.removeItem(WORKSPACE_PREFERENCE_KEY);
    if (userId) window.localStorage.removeItem(keyOf(userId));
  } catch {
    // Storage can be unavailable in private browsing; nothing to clear.
  }
}
