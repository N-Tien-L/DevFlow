package io.devflow.ai.internal.risk;

import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What the deadline-risk scan and its purge need from storage. The monolith uses {@link DeadlineRiskFlagger},
 * {@link TaskCompletionTracker}, {@link TaskCiStates} and {@link RiskDataEraser}. The split AI service has neither JPA nor in-process
 * events, so it brings its own implementation of the same rules.
 */
public final class RiskData {

    private RiskData() {
    }

    /** As the labels decide it: a run of an older commit says nothing about the work of today. */
    public static Set<UUID> failingOf(TaskGitSummaryBatchResponse summaries) {
        return summaries.items().stream()
                .filter(task -> task.ci() != null && "FAILED".equals(task.ci().status())
                        && !task.ci().staleForLatestCommit())
                .map(TaskGitSummary::taskId).collect(Collectors.toSet());
    }

    public interface Flags {
        /** Called once before the first flag of a run. */
        default void startRun() {
        }

        /**
         * Records the flag and makes sure that its alert is sent.
         *
         * @return {@code false} when the same or a higher severity was already flagged for this task, due date and
         *         assignee, so that no alert is sent
         */
        boolean flag(TaskDeadlineCandidate candidate, DeadlineRiskRules.Assessment assessment);
    }

    public interface Pace {
        /** Completions of {@code workspaceId} strictly after {@code since}. */
        long completionsSince(UUID workspaceId, Instant since);

        /** Deletes completions older than {@code cutoff}; returns how many were deleted. */
        int purgeOlderThan(Instant cutoff);
    }

    /** Whether the latest CI run of a task failed. */
    public interface Ci {
        /** The most tasks that one call may name. GitCI answers no more. */
        int BATCH = 50;

        /** Those of {@code tasks} whose CI fails now. Throws when that cannot be read. */
        Set<UUID> failing(UUID workspaceId, List<UUID> tasks);
    }

    public interface ExpiredFlags {
        /** Deletes flags whose due date is before {@code cutoff}; returns how many were deleted. */
        int purgeFlagsDueBefore(Instant cutoff);
    }
}
