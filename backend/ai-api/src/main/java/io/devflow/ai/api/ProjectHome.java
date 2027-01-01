package io.devflow.ai.api;

import java.util.List;

/**
 * What the reader sees before asking. Computed without AI.
 *
 * @param unassigned unfinished tasks that nobody has
 * @param changes    since yesterday, newest first, at most 5
 */
public record ProjectHome(boolean gitKnown, int overdue, int ciFailing, int blocked, int unassigned,
        List<ProjectAnswer.Change> changes) {
}
