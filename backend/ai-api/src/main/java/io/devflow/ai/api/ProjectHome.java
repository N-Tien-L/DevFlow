package io.devflow.ai.api;

import java.util.List;
import java.util.UUID;

/**
 * What the reader sees before asking. Computed without AI.
 *
 * @param unassigned   unfinished tasks that nobody has
 * @param atRisk       open tasks at risk of missing their due date
 * @param atRiskTasks  up to 5 of the tasks at risk, most severe first
 * @param changes      since yesterday, newest first, at most 5
 */
public record ProjectHome(boolean gitKnown, int overdue, int ciFailing, int blocked, int unassigned, int atRisk,
        List<AtRiskTask> atRiskTasks, List<ProjectAnswer.Change> changes) {

    /**
     * @param id       the task
     * @param key      the task key, such as T-017
     * @param title    the task title
     * @param boardId  board of the task, for the link
     * @param severity LOW, MEDIUM or HIGH
     * @param reasons  why the task is at risk, the time reason first
     */
    public record AtRiskTask(UUID id, String key, String title, UUID boardId, String severity,
            List<DeadlineRisks.Reason> reasons) {
    }
}
