package io.devflow.ai.api;

import java.util.List;
import java.util.UUID;

/**
 * Deadline-risk labels of the open tasks that are at risk, computed by fixed rules on every read without a model.
 *
 * @param gitKnown false when pull requests and CI could not be read, so no label names CI
 * @param items    the tasks at risk, most severe first
 */
public record DeadlineRisks(boolean gitKnown, List<Item> items) {

    /**
     * @param taskId   the task the label belongs to
     * @param severity LOW, MEDIUM or HIGH
     * @param reasons  why the task is at risk, the time reason first
     */
    public record Item(UUID taskId, String severity, List<Reason> reasons) {
    }

    /**
     * @param code  OVERDUE, NOT_STARTED, NOT_FINISHED, SLOW_PACE, LARGE, URGENT, BLOCKED or CI_FAILED
     * @param hours whole hours until (or past) the due date
     */
    public record Reason(String code, long hours) {
    }
}
