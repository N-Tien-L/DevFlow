package io.devflow.board.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Everything Board knows that a rule can answer a project question from: the tasks that are not archived, their
 * sprints and boards, and what changed lately. User IDs only, and no description or comment.
 *
 * @param totalTasks tasks in the workspace; more than {@code tasks} holds when the list was cut
 */
public record ProjectFacts(int totalTasks, List<Board> boards, List<Sprint> sprints, List<Task> tasks,
        List<Change> changes) {

    /** How far back {@link #changes} goes. */
    public static final int CHANGE_DAYS = 8;

    /** As many of the newest changes are read. A full list may lack older ones. */
    public static final int MAX_CHANGES = 1_000;

    public record Board(UUID id, String name) {
    }

    /** @param status PLANNED, ACTIVE or COMPLETED */
    public record Sprint(UUID id, UUID boardId, String name, String status, LocalDate startDate, LocalDate endDate) {
    }

    /**
     * @param status      category of the column: TODO, IN_PROGRESS, IN_REVIEW or DONE
     * @param completedAt last time the task became done, {@code null} unless it is done now
     * @param blockers    tasks that block this one and are not done yet
     */
    public record Task(UUID id, String key, String title, UUID boardId, String status, List<UUID> assigneeIds,
            Instant dueAt, String priority, Integer points, UUID sprintId, Instant completedAt, List<String> labels,
            List<Blocker> blockers) {
    }

    public record Blocker(UUID id, String key) {
    }

    /**
     * One entry of the task history, newest first.
     *
     * @param action     CREATE, UPDATE, MOVE, LINK_CREATED or LINK_DELETED
     * @param fromStatus category of the column it left, {@code null} unless the task moved
     * @param toStatus   category of the column it entered, {@code null} unless the task moved
     * @param fields     names of the changed fields
     */
    public record Change(UUID id, UUID taskId, String action, String fromStatus, String toStatus,
            List<String> fields, Instant at) {
    }
}
