package io.devflow.ai.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What stops a task, computed from the board, pull requests and CI without a model. Nothing applies when every field
 * is false, empty or {@code null}.
 *
 * @param done       the task is finished, so nothing stops it any more and all other fields are empty
 * @param gitKnown   false when pull requests and CI could not be read, so their absence means nothing
 * @param blockedBy  unfinished tasks that block this one
 * @param overdue    {@code dueAt} has passed
 * @param unassigned nobody has the task
 * @param ciFailed   the latest CI run of the newest commit failed
 * @param openPr     the pull request that is still open, {@code null} for none
 */
public record TaskBlockers(UUID taskId, boolean done, boolean gitKnown, List<Task> blockedBy, boolean overdue,
        Instant dueAt, boolean unassigned, boolean ciFailed, PullRequest openPr) {

    /** @param status TODO, IN_PROGRESS or IN_REVIEW */
    public record Task(UUID id, String key, String title, UUID boardId, String status) {
    }

    public record PullRequest(int number, String title, String url) {
    }
}
