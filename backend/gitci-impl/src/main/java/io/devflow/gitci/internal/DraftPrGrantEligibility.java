package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class DraftPrGrantEligibility {
    private final AuthApi auth;
    private final BoardApi boards;
    private final GitCiService gitCi;
    private final DraftPrSettingsService settings;
    private final WorkspaceWriteFence fence;

    DraftPrGrantEligibility(AuthApi auth, BoardApi boards, GitCiService gitCi,
                            DraftPrSettingsService settings, WorkspaceWriteFence fence) {
        this.auth = auth;
        this.boards = boards;
        this.gitCi = gitCi;
        this.settings = settings;
        this.fence = fence;
    }

    record Resolution(UUID workspaceId, UUID repositoryId, UUID family) {
        @Override public String toString() { return "Draft PR grant scope"; }
    }

    Resolution require(UUID actor, UUID taskId, UUID pipelineId) {
        if (taskId == null || pipelineId == null) {
            throw GitCiReadException.validationFailed("A task and pipeline are required.");
        }
        if (!settings.enabled()) throw GitCiReadException.draftDisabled();
        UUID family = auth.currentActiveBrowserFamily(actor).orElseThrow(GitCiReadException::draftAccessDenied);
        TaskContext task = boards.findTaskContext(taskId).filter(TaskContext::active)
                .orElseThrow(GitCiReadException::taskNotFound);
        UUID workspace = task.workspaceId();
        try {
            fence.require(workspace);
        } catch (WorkspaceWriteDeniedException denied) {
            throw GitCiReadException.taskNotFound();
        }
        if (!auth.isWorkspaceMember(actor, workspace)) throw GitCiReadException.taskNotFound();

        var attempt = gitCi.findDraftAttempt(workspace, taskId, pipelineId)
                .orElseThrow(GitCiReadException::draftIneligible);
        var binding = settings.lockBinding(workspace, attempt.repositoryId());
        if (!binding.active() || !binding.optedIn() || binding.optInRevision() <= 0
                || binding.bindingRevision() <= 0 || binding.installationId() == null
                || binding.installationId() <= 0) {
            throw GitCiReadException.draftDisabled();
        }
        if (task.boardId() == null || !task.boardId().equals(binding.boardId()) || attempt.runAttempt() <= 0) {
            throw GitCiReadException.draftIneligible();
        }
        positiveId(binding.remoteId());
        positiveId(attempt.providerRunId());
        return new Resolution(workspace, attempt.repositoryId(), family);
    }

    private static void positiveId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
            throw GitCiReadException.draftIneligible();
        }
        try {
            Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw GitCiReadException.draftIneligible();
        }
    }
}
