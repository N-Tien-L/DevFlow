package io.devflow.ai.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * An answer as facts. The client writes the sentences in the reader's language, so no number comes from a model.
 *
 * @param kind        decides which other parts are present
 * @param gitKnown    false when pull requests and CI could not be read, or not for every task
 * @param list        for LIST
 * @param changes     for CHANGES
 * @param figures     for JUDGEMENT
 * @param options     for CHOICE: what the question may have meant
 * @param missing     for MISSING: the data DevFlow does not have
 * @param notUnderstood for UNKNOWN: the words no rule and no model could use, may be empty
 * @param ai          whether a model was asked, and what came of it
 */
public record ProjectAnswer(Kind kind, boolean gitKnown, TaskList list, Changes changes, Figures figures,
        List<Option> options, Missing missing, String notUnderstood, Ai ai) {

    /**
     * CHAT is a request to plan work when planning is off: the client sends it to the earlier chat instead.
     * GREETING is answered in the panel without reading project data; PLAN opens the planning table.
     */
    public enum Kind { LIST, CHANGES, JUDGEMENT, CHOICE, MISSING, UNKNOWN, CHAT, GREETING, PLAN }

    /** REVIEWERS: who was asked to review. SPRINT: there is no active sprint. PERSON: nobody with a task here has that name. */
    public enum Missing { REVIEWERS, SPRINT, PERSON }

    /** LIMITED and UNAVAILABLE say why the rest of a question was not understood. */
    public enum AiState { NOT_USED, USED, LIMITED, UNAVAILABLE }

    /** @param retryAfterSeconds for LIMITED */
    public record Ai(AiState state, Long retryAfterSeconds) {
        public static final Ai NOT_USED = new Ai(AiState.NOT_USED, null);
    }

    /**
     * @param changed fields a follow-up replaced or added
     * @param total   every match; {@code tasks} holds at most 50 of them, the earliest due first
     * @param overdue how many of all matches are overdue
     * @param drops   for an empty list: conditions without which there would be a result
     */
    public record TaskList(ProjectFilter filter, List<String> changed, int total, int overdue, List<Task> tasks,
            List<Drop> drops, Choices choices) {
    }

    public record Drop(String field, int total) {
    }

    /** What the reader can pick for a condition, besides the fixed values. */
    public record Choices(List<Named> people, List<Named> sprints, List<String> labels) {
    }

    /** @param current the caller, or the active sprint */
    public record Named(UUID id, String name, boolean current) {
    }

    /** @param formerAssignees people who still have the task but whose name is no longer known here */
    public record Task(UUID id, String key, String title, UUID boardId, String boardName, String status,
            List<String> assignees, Instant dueAt, boolean overdue, String priority, Integer points,
            String sprintName, Integer prNumber, String prStatus, String ciStatus, List<String> blockedBy, int formerAssignees) {
    }

    /** The last seven days.
     *  @param completed tasks finished  @param ciFailed tasks whose latest CI run failed
     *  @param more there are changes that {@code items} lacks */
    public record Changes(int completed, int ciFailed, List<Change> items, boolean more) {
    }

    /**
     * @param kind   CREATED, MOVED, COMPLETED, REOPENED, DUE_CHANGED, BLOCKED or CI_FAILED
     * @param status for MOVED: the category it is in now
     * @param detail for BLOCKED: keys of the blocking tasks. For CI_FAILED: the pull request, such as {@code #8}
     */
    public record Change(String kind, UUID taskId, UUID boardId, String key, String title, String status,
            String detail, Instant at) {
    }

    /**
     * How an active sprint stands. Points count when every one of its tasks has them, otherwise tasks do.
     *
     * @param unit     POINTS or TASKS
     * @param daysLeft whole days until and including the last one, 0 after it, {@code null} without an end date
     * @param atRisk   the tasks most likely to miss the end, at most 4
     */
    public record Figures(UUID sprintId, String sprintName, String unit, int total, int done, int doneLast7Days, LocalDate endDate,
            Integer daysLeft, List<Task> atRisk) {
    }

    /** @param label a name, shown as it is */
    public record Option(String label, ProjectFilter filter) {
    }
}
