package io.devflow.split;

import java.util.UUID;

/** Private reads of one workspace, only after the caller was found to belong to it. Anything else throws. */
interface WorkspaceReads {
    <T> T read(String owner, String read, UUID workspaceId, String rest, Class<T> type);
}
