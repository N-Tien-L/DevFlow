package io.devflow.ai.internal.qa;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;

/**
 * The project data block given to the model, serialized as JSON so task titles and names are escaped
 * strings and cannot change the block's structure. Counts in {@link Summary} are computed in code over
 * every task; {@code tasks} may be a partial list.
 */
record ProjectSnapshot(Summary summary, List<TaskEntry> tasks) {

    /** Own mapper: the block's shape must not change with the application's Jackson settings. */
    static final ObjectMapper JSON = new ObjectMapper();

    /**
     * @param today                  date the due-soon count refers to, in {@code timeZone}
     * @param timeZone               zone of every date in this block
     * @param byStatus               tasks per status category, in board order (TODO, IN_PROGRESS, IN_REVIEW, DONE)
     * @param doneThisWeek           tasks finished since Monday; those without a known completion time are not counted;
     *                               {@code null} when Board did not send such facts
     * @param sprints                sprints with tasks: the active ones, then the next planned, then the latest
     *                               completed; {@code null} when unknown or when none fits
     * @param otherSprints           sprints with tasks that are not in {@code sprints}, {@code null} for none
     * @param tasksNotListed         tasks counted here but missing from {@code tasks}
     * @param otherAssignees         people with tasks who are not in {@code assignees}
     * @param partialSnapshotWarning non-null notice emitted only when {@code tasksNotListed > 0}
     */
    record Summary(String today, String timeZone, int totalTasks, int tasksListed, int tasksNotListed,
            Map<String, Integer> byStatus, int notDone, int done, int unassignedNotDone, int overdueNotDone,
            int dueWithin7DaysNotDone, int urgentNotDone, int highPriorityNotDone, int blockedNotDone,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer doneThisWeek,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<SprintLoad> sprints,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer otherSprints, List<AssigneeLoad> assignees, int otherAssignees,
            @JsonInclude(JsonInclude.Include.NON_NULL) String partialSnapshotWarning) {
    }

    /** Tasks and story points of one sprint. A task without points counts as a task only. */
    record SprintLoad(String name, String status, @JsonInclude(JsonInclude.Include.NON_NULL) String start,
            @JsonInclude(JsonInclude.Include.NON_NULL) String end, int notDone, int done, int pointsNotDone,
            int pointsDone) {
    }

    /** @param asker true for the person asking the question */
    record AssigneeLoad(String name, boolean asker, int notDone, int done, int overdue, int pointsNotDone) {
    }

    /**
     * Facts that are absent or have their default value are left out to save room.
     *
     * @param id       short deterministic citation id ({@code "T1"}, {@code "T2"}, ...) assigned after slicing
     * @param key      the key people use for the task, such as {@code "T-017"}
     * @param assignee display name, {@code null} when unassigned
     * @param due      ISO date, {@code null} when there is no due date
     * @param overdue  true once the due time of an unfinished task has passed
     * @param priority LOW, HIGH or URGENT; left out for the default MEDIUM
     * @param blocked  true while an unfinished task blocks this one
     * @param sprint   name of the task's sprint
     * @param points   story points
     * @param doneOn   ISO date of the completion
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TaskEntry(String id, String key, String title, String status,
            @JsonInclude(JsonInclude.Include.ALWAYS) String assignee,
            @JsonInclude(JsonInclude.Include.ALWAYS) String due,
            Boolean overdue, String priority, Boolean blocked, String sprint, Integer points, String doneOn) {
    }
}
