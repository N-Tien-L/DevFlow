package io.devflow.ai.internal.analysis;

import java.util.UUID;

/**
 * Whether something may still be stored for the workspace. Called inside the writing transaction, and holds off a
 * running erasure until that transaction ends.
 */
@FunctionalInterface
public interface CiAnalysisFence {
    boolean writable(UUID workspaceId);
}
