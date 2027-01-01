package io.devflow.ai.internal.plan;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.devflow.ai.api.TaskPlan;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.security.PromptDefense;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.springframework.lang.Nullable;

/** What the model returns: questions or tasks, never both. */
@JsonIgnoreProperties(ignoreUnknown = true)
record PlanOutput(List<String> questions, List<PlannedTask> tasks) {
    static final int MAX_QUESTIONS = 3;
    /** The client sends a question back with its answer, so this is the limit of the request too. */
    static final int MAX_QUESTION = 300;
    static final int MAX_TASKS = 6;
    static final int MAX_TITLE = 200;
    static final int MAX_DESCRIPTION = 4_000;
    static final int MAX_CHECKLIST = 10;
    static final int MAX_CHECKLIST_ITEM = 200;
    private static final Set<String> PRIORITIES = Set.of("LOW", "MEDIUM", "HIGH", "URGENT");

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PlannedTask(String title, String description, @Nullable String priority, List<String> checklist) {
    }

    /**
     * Nothing is cut: an answer outside the limits is refused as a whole. The messages name the rule and no text of the
     * model, so they can be logged and sent back to it.
     */
    TaskPlan checked(boolean mayAsk) {
        List<String> asked = lines(questions, MAX_QUESTIONS, MAX_QUESTION, "questions");
        List<PlannedTask> planned = tasks == null ? List.of() : tasks.stream().filter(Objects::nonNull).toList();
        require(asked.isEmpty() != planned.isEmpty(), "fill exactly one of questions and tasks");
        require(mayAsk || asked.isEmpty(), "questions are not allowed here, return tasks");
        require(planned.size() <= MAX_TASKS, "at most " + MAX_TASKS + " tasks");
        return asked.isEmpty()
                ? new TaskPlan(TaskPlan.Kind.TASKS, List.of(), List.of(),
                        planned.stream().map(PlanOutput::task).toList(), false)
                : new TaskPlan(TaskPlan.Kind.QUESTIONS, List.of(), asked, List.of(), false);
    }

    private static TaskPlan.Task task(PlannedTask task) {
        String title = line(task.title());
        String description = text(task.description());
        require(!title.isEmpty() && title.length() <= MAX_TITLE, "title of 1 to " + MAX_TITLE + " characters");
        require(description.length() <= MAX_DESCRIPTION, "description of at most " + MAX_DESCRIPTION + " characters");
        String priority = task.priority() == null ? "" : task.priority().strip().toUpperCase(Locale.ROOT);
        return new TaskPlan.Task(title, description, PRIORITIES.contains(priority) ? priority : null,
                lines(task.checklist(), MAX_CHECKLIST, MAX_CHECKLIST_ITEM, "checklist"));
    }

    private static List<String> lines(List<String> values, int max, int length, String what) {
        List<String> lines = values == null ? List.of()
                : values.stream().map(PlanOutput::line).filter(line -> !line.isEmpty()).toList();
        require(lines.size() <= max, what + ": at most " + max);
        require(lines.stream().allMatch(line -> line.length() <= length), what + ": at most " + length + " characters");
        return lines;
    }

    private static String line(String value) {
        return text(value).replaceAll("\\s+", " ");
    }

    private static String text(String value) {
        return value == null ? "" : PromptDefense.stripEchoedDatamarkers(
                PromptDefense.stripInvisibleAndControl(value)).strip();
    }

    private static void require(boolean kept, String rule) {
        if (!kept) throw new AiMalformedOutputException(rule);
    }
}
