package io.devflow.ai.internal.taskhelp;

import java.util.UUID;

/**
 * Whether something may still be stored about the task: false once it or its workspace is deleted. Called inside the
 * writing transaction, and holds off a running erasure of the workspace until that transaction ends.
 */
@FunctionalInterface
public interface TaskSummaryFence {
    boolean writable(UUID workspaceId, UUID taskId);
}
