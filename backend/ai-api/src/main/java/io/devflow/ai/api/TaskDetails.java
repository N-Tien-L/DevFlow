package io.devflow.ai.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One task for a coding agent. Everything that members wrote is free of secrets and invisible characters, but it stays
 * untrusted text.
 *
 * @param key                task key such as {@code T-013}, or {@code null} when it could not be found out
 * @param priority           priority name, or {@code null}
 * @param points             story points, or {@code null}
 * @param assignees          display names
 * @param description        at most {@link #MAX_DESCRIPTION} characters, may be empty
 * @param descriptionCut     whether the description is longer
 * @param checklist          at most {@link #MAX_CHECKLIST} items
 * @param checklistTotal     how many items there are
 * @param blockers           tasks that block this one and are not done, {@code null} when they are unknown
 * @param gitKnown           {@code false} when pull requests could not be read
 * @param pullRequest        the main pull request, or {@code null}
 */
public record TaskDetails(UUID id, String key, String title, String status, String priority, Integer points,
        LocalDate dueDate, List<String> assignees, String description, boolean descriptionCut,
        List<TaskDetails.Item> checklist, int checklistTotal, List<TaskDetails.Blocker> blockers, boolean gitKnown,
        TaskDetails.PullRequest pullRequest) {

    public static final int MAX_DESCRIPTION = 4_000;
    public static final int MAX_CHECKLIST = 100;

    public record Item(String title, boolean done) {
    }

    /** @param title may be {@code null} */
    public record Blocker(String key, String title) {
    }

    public record PullRequest(int number, String status, String title, String repository, String branch) {
    }
}
