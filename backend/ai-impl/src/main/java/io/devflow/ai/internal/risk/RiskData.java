package io.devflow.ai.internal.risk;

import io.devflow.board.api.TaskDeadlineCandidate;
import java.time.Instant;
import java.util.UUID;

/**
 * What the deadline-risk scan and its purge need from storage. The monolith uses {@link DeadlineRiskFlagger},
 * {@link TaskCompletionTracker} and {@link RiskDataEraser}. The split AI service has neither JPA nor in-process
 * events, so it brings its own implementation of the same rules.
 */
public final class RiskData {

    private RiskData() {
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

    public interface ExpiredFlags {
        /** Deletes flags whose due date is before {@code cutoff}; returns how many were deleted. */
        int purgeFlagsDueBefore(Instant cutoff);
    }
}
