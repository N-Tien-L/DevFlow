package io.devflow.gitci.api;

import java.util.List;
import java.util.UUID;

/**
 * What GitCI knows about one failed run, so that AI can decide whether an analysis is needed (ci-ai-flow-redesign D2).
 *
 * @param groupId          the failure group, or null while there is none
 * @param groupingFinished false while a group may still be assigned
 * @param label            short safe name of the failure
 * @param taskIds          the linked tasks, possibly empty
 * @param superseded       a newer run of the same repository and workflow failed for a common task or passed on the same branch
 * @param teamFixFailureId the failure that holds the saved fix of the group, or null
 * @param teamFixFailed    a linked task failed in this group before, after that fix was saved
 * @param repeated         the previous run of the same task and workflow failed in the same group
 */
public record CiFailureContext(
        UUID pipelineId, UUID failureId, UUID repositoryId, UUID groupId, boolean groupingFinished, String label,
        List<UUID> taskIds, boolean superseded, UUID teamFixFailureId, boolean teamFixFailed, boolean repeated) {

    public CiFailureContext {
        taskIds = taskIds == null ? List.of() : List.copyOf(taskIds);
    }
}
