package io.devflow.auth.internal.workspace;

import java.util.UUID;

/**
 * Exists only where the other modules have databases of their own. Auth then cannot erase their data in its own
 * transaction, so it records there what has to be erased, and the erasure follows after the commit. The monolith has no
 * such bean and erases everything at once.
 */
public interface DeferredErasure {

    /** Call it in the transaction that deletes the workspace. The receipt follows when everything is erased. */
    void workspace(UUID workspaceId);

    /** Call it in the transaction that deletes the account. */
    void user(UUID userId);
}
