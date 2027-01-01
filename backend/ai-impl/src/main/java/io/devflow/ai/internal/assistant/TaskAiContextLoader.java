package io.devflow.ai.internal.assistant;

import io.devflow.ai.api.CiAnalysisResponse;
import io.devflow.ai.internal.analysis.CiAnalysisService;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskSprint;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.DeletedUser;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.devflow.gitci.api.TaskGitSummary;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Loads what the assistant may know about one task, for a workspace that the caller was already found to belong to.
 * Every value is sanitized and cut. Logs carry IDs only.
 */
@Component
public class TaskAiContextLoader {

    /** Everything added for the task context stays within this many characters. */
    static final int MAX_NEW_FACTS_CHARS = 2_500;
    static final int MAX_CHECKLIST_ITEMS = 30;
    static final int MAX_BLOCKERS = 10;
    private static final int MAX_COMMENTS = 8;
    private static final int MAX_COMMENT_CHARS = 300;
    private static final int MAX_CHECKLIST_TITLE = 200;
    private static final int MAX_BLOCKER_TITLE = 200;
    private static final int MAX_BLOCKER_KEY = 40;
    private static final int MAX_ASSIGNEE_CHARS = 500;
    private static final int MAX_SPRINT_CHARS = 240;
    private static final int MAX_KEY_CHARS = 40;
    private static final int MAX_PRIORITY_CHARS = 40;
    private static final int OMISSION_NOTE_RESERVE = 96;
    private static final int MIN_TITLE_CHARS = 8;
    private static final String FORMER_MEMBER = "a former member";
    private static final DateTimeFormatter LOCAL_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);
    private static final Pattern UUID_SHAPE = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Logger log = LoggerFactory.getLogger(TaskAiContextLoader.class);

    private final BoardApi boardApi;
    private final AuthApi authApi;
    private final GitCiApi gitCi;
    private final TaskCiSummaryResolver resolver;
    private final CiAnalysisService analyses;
    private final LogSanitizer secrets;
    private final Clock clock;

    @Autowired
    TaskAiContextLoader(BoardApi boardApi, AuthApi authApi, GitCiApi gitCi, TaskCiSummaryResolver resolver,
            CiAnalysisService analyses, LogSanitizer secrets) {
        this(boardApi, authApi, gitCi, resolver, analyses, secrets, Clock.systemUTC());
    }

    TaskAiContextLoader(BoardApi boardApi, AuthApi authApi, GitCiApi gitCi, TaskCiSummaryResolver resolver,
            CiAnalysisService analyses, LogSanitizer secrets, Clock clock) {
        this.boardApi = boardApi;
        this.authApi = authApi;
        this.gitCi = gitCi;
        this.resolver = resolver;
        this.analyses = analyses;
        this.secrets = secrets;
        this.clock = clock;
    }

    /**
     * @param hasFailure    a stored summary or analysis of a failed run is part of the data
     * @param ciUnavailable the CI data could not be read
     */
    record TaskAiContext(String data, boolean hasFailure, boolean ciUnavailable) {}

    TaskAiContext load(UUID workspaceId, UUID taskId) {
        return load(workspaceId, taskId, ZoneId.of("UTC"), Integer.MAX_VALUE);
    }

    TaskAiContext load(UUID workspaceId, UUID taskId, ZoneId zone) {
        return load(workspaceId, taskId, zone, Integer.MAX_VALUE);
    }

    TaskAiContext load(UUID workspaceId, UUID taskId, ZoneId zone, int maxDataChars) {
        ZoneId readerZone = zone == null ? ZoneId.of("UTC") : zone;
        StringBuilder data = new StringBuilder();
        TaskSummary task;
        try {
            task = boardApi.findTask(taskId).orElse(null);
        } catch (RuntimeException failure) {
            log.error("Task could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }

        ProjectFacts facts = null;
        boolean factsUnreadable = false;
        try {
            facts = boardApi.findProjectFacts(workspaceId);
            if (facts == null) {
                factsUnreadable = true;
            }
        } catch (RuntimeException failure) {
            log.warn("Project facts could not be read for the assistant workspaceId={} taskId={} exceptionType={}",
                    workspaceId, taskId, failure.getClass().getSimpleName());
            factsUnreadable = true;
        }
        boolean factsAvailable = !factsUnreadable && facts != null;
        ProjectFacts.Task fact = factsAvailable && facts.tasks() != null ? facts.tasks().stream()
                .filter(found -> found != null && taskId.equals(found.id())).findFirst().orElse(null) : null;

        String title = fact != null && fact.title() != null ? fact.title() : task == null ? null : task.title();
        line(data, "Task", title, 300);
        String status = fact != null && fact.status() != null ? fact.status() : task == null ? null : task.status();
        line(data, "Status", status, 80);

        boolean planningKnown = fact != null || (task != null && task.planning() != null);
        String planningUnknown = factsUnreadable ? "could not be read" : "unknown";
        var dueAt = fact != null && fact.dueAt() != null ? fact.dueAt()
                : task != null && task.planning() != null ? task.planning().dueAt() : null;
        field(data, "Due date", dueAt != null ? localTime(dueAt, readerZone)
                : planningKnown ? "none" : planningUnknown);
        field(data, "Current time", localTime(clock.instant(), readerZone));
        if (task != null && task.blocked()) {
            data.append("Marked as blocked\n");
        }

        data.append(facts(facts, fact, task, factsUnreadable, planningKnown, planningUnknown, workspaceId, taskId,
                readerZone));

        ThreadData thread = thread(workspaceId, taskId);
        if (thread.unreadable()) {
            data.append("Comments: could not be read\n");
        } else {
            block(data, "Description", thread.description(), 1500);
        }

        boolean hasFailure = false;
        boolean ciUnavailable = false;
        try {
            TaskFailedCiAttempt attempt = resolver.findLatestAttempt(workspaceId, taskId).orElse(null);
            if (attempt != null) {
                hasFailure = failure(data, workspaceId, attempt);
            } else {
                data.append("CI: no failed run is recorded\n");
            }
        } catch (RuntimeException failure) {
            log.warn("CI data could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            data.append("CI: could not be read\n");
            ciUnavailable = true;
        }
        git(data, workspaceId, taskId);
        appendComments(data, thread.commentLines(), maxDataChars);
        return new TaskAiContext(data.toString().strip(), hasFailure, ciUnavailable);
    }

    private String facts(ProjectFacts facts, ProjectFacts.Task fact, TaskSummary task, boolean factsUnreadable,
            boolean planningKnown, String planningUnknown, UUID workspaceId, UUID taskId, ZoneId zone) {
        StringBuilder block = new StringBuilder();
        String taskKey = fact != null && fact.key() != null ? fact.key()
                : task != null && task.planning() != null ? task.planning().taskKey() : null;
        field(block, "Task key", taskKey == null ? planningKnown ? "none" : planningUnknown
                : cleanLine(taskKey, MAX_KEY_CHARS));

        List<UUID> assigneeIds = fact != null && fact.assigneeIds() != null ? fact.assigneeIds()
                : task != null ? task.assigneeIds() : null;
        field(block, "Assignees", assigneeIds == null ? planningUnknown : assigneeText(assigneeIds));

        String priority = fact != null && fact.priority() != null ? fact.priority()
                : task != null && task.priority() != null ? task.priority().name() : null;
        field(block, "Priority", priority == null ? task != null || fact != null ? "none" : planningUnknown
                : cleanLine(priority, MAX_PRIORITY_CHARS));

        Integer points = fact != null && fact.points() != null ? fact.points()
                : task != null && task.planning() != null ? task.planning().storyPoints() : null;
        field(block, "Story points", points == null ? planningKnown ? "none" : planningUnknown
                : points.toString());

        String sprint = sprintText(facts, fact, task);
        field(block, "Sprint", sprint != null ? sprint : planningKnown ? "none" : planningUnknown);

        checklist(block, workspaceId, taskId);
        blockers(block, facts, fact, factsUnreadable);
        return block.toString();
    }

    private String sprintText(ProjectFacts facts, ProjectFacts.Task fact, TaskSummary task) {
        ProjectFacts.Sprint found = null;
        if (fact != null && fact.sprintId() != null && facts != null && facts.sprints() != null) {
            found = facts.sprints().stream()
                    .filter(sprint -> sprint != null && fact.sprintId().equals(sprint.id())).findFirst().orElse(null);
            if (found == null) {
                return "unknown";
            }
        }
        TaskSprint planned = task != null && task.planning() != null ? task.planning().sprint() : null;
        String name;
        String status;
        Object start;
        Object end;
        if (found != null) {
            name = found.name();
            status = found.status();
            start = found.startDate();
            end = found.endDate();
        } else if (planned != null) {
            name = planned.name();
            status = planned.status();
            start = planned.startDate();
            end = planned.endDate();
        } else {
            return null;
        }
        String cleanName = cleanLine(name, 140);
        if (cleanName.isEmpty()) {
            cleanName = "(unnamed)";
        }
        StringBuilder text = new StringBuilder(cleanName).append(" (")
                .append(cleanLine(status, 20));
        if (start != null || end != null) {
            text.append(", ").append(start == null ? "?" : start).append(" to ").append(end == null ? "?" : end);
        }
        text.append(')');
        return AiTextSanitizer.truncate(text.toString(), MAX_SPRINT_CHARS);
    }

    private void checklist(StringBuilder facts, UUID workspaceId, UUID taskId) {
        List<TaskChecklistItem> items;
        try {
            items = boardApi.findTaskChecklistItems(workspaceId, taskId);
        } catch (RuntimeException failure) {
            log.warn("Checklist could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            facts.append("Checklist: could not be read\n");
            return;
        }
        if (items == null) {
            facts.append("Checklist: could not be read\n");
            return;
        }
        if (items.isEmpty()) {
            facts.append("Checklist: none\n");
            return;
        }
        facts.append("Checklist:\n");
        int limit = Math.min(items.size(), MAX_CHECKLIST_ITEMS);
        int shown = 0;
        for (int i = 0; i < limit; i++) {
            TaskChecklistItem item = items.get(i);
            String prefix = item != null && item.done() ? "- [x] " : "- [ ] ";
            int room = MAX_NEW_FACTS_CHARS - facts.length() - prefix.length() - 1 - OMISSION_NOTE_RESERVE;
            if (room < MIN_TITLE_CHARS) {
                break;
            }
            String title = cleanLine(item == null ? "" : item.title(), Math.min(MAX_CHECKLIST_TITLE, room));
            if (title.isEmpty()) {
                title = "(untitled)";
            }
            facts.append(prefix).append(title).append('\n');
            shown++;
        }
        int leftOut = items.size() - shown;
        if (leftOut > 0) {
            appendNote(facts, leftOut + " more checklist items not shown");
        }
    }

    private void blockers(StringBuilder facts, ProjectFacts factsOfProject, ProjectFacts.Task fact,
            boolean factsUnreadable) {
        if (factsUnreadable) {
            facts.append("Blocking tasks: could not be read\n");
            return;
        }
        if (fact == null) {
            facts.append("Blocking tasks: unknown\n");
            return;
        }
        List<ProjectFacts.Blocker> blockers = fact.blockers() == null ? List.of() : fact.blockers();
        if (blockers.isEmpty()) {
            facts.append("Blocking tasks: none\n");
            return;
        }
        Map<UUID, ProjectFacts.Task> byId = new HashMap<>();
        if (factsOfProject.tasks() != null) {
            for (ProjectFacts.Task listed : factsOfProject.tasks()) {
                if (listed != null) {
                    byId.put(listed.id(), listed);
                }
            }
        }
        List<ResolvedBlocker> resolved = new ArrayList<>();
        for (ProjectFacts.Blocker blocker : blockers) {
            ProjectFacts.Task found = blocker == null ? null : byId.get(blocker.id());
            if (found == null) {
                facts.append("Blocking tasks: unknown\n");
                return;
            }
            String key = found.key() != null ? found.key() : blocker.key();
            resolved.add(new ResolvedBlocker(key, found.title()));
        }
        facts.append("Blocking tasks:\n");
        int limit = Math.min(resolved.size(), MAX_BLOCKERS);
        int shown = 0;
        for (int i = 0; i < limit; i++) {
            ResolvedBlocker blocker = resolved.get(i);
            String key = cleanLine(blocker.key(), MAX_BLOCKER_KEY);
            if (key.isEmpty()) {
                key = "unknown key";
            }
            String prefix = "- " + key + ": ";
            int room = MAX_NEW_FACTS_CHARS - facts.length() - prefix.length() - 1 - OMISSION_NOTE_RESERVE;
            if (room < MIN_TITLE_CHARS) {
                break;
            }
            String title = cleanLine(blocker.title(), Math.min(MAX_BLOCKER_TITLE, room));
            if (title.isEmpty()) {
                title = "(untitled)";
            }
            facts.append(prefix).append(title).append('\n');
            shown++;
        }
        int leftOut = resolved.size() - shown;
        if (leftOut > 0) {
            appendNote(facts, leftOut + " more blocking tasks not shown");
        }
    }

    private record ResolvedBlocker(String key, String title) {
    }

    private static void appendNote(StringBuilder block, String note) {
        int room = MAX_NEW_FACTS_CHARS - block.length() - 1;
        if (room <= 0) {
            return;
        }
        block.append(AiTextSanitizer.truncate(note, room)).append('\n');
    }

    private String assigneeText(List<UUID> assigneeIds) {
        if (assigneeIds.isEmpty()) {
            return "none";
        }
        List<String> names = new ArrayList<>();
        for (UUID id : assigneeIds) {
            if (id == null) {
                continue;
            }
            names.add(assigneeName(id));
        }
        if (names.isEmpty()) {
            return "none";
        }
        String joined = String.join(", ", names);
        return AiTextSanitizer.truncate(joined, MAX_ASSIGNEE_CHARS);
    }

    private String assigneeName(UUID id) {
        if (DeletedUser.ID.equals(id)) {
            return FORMER_MEMBER;
        }
        try {
            String name = authApi.findUser(id).map(UserSummary::displayName).orElse(null);
            if (name == null) {
                return FORMER_MEMBER;
            }
            String stripped = name.strip();
            if (stripped.isEmpty() || stripped.indexOf('@') >= 0 || UUID_SHAPE.matcher(stripped).matches()) {
                return FORMER_MEMBER;
            }
            return cleanLine(stripped, 120);
        } catch (RuntimeException failure) {
            log.warn("Assignee name lookup failed for the assistant exceptionType={}",
                    failure.getClass().getSimpleName());
            return FORMER_MEMBER;
        }
    }

    private static String localTime(java.time.Instant instant, ZoneId zone) {
        return LOCAL_TIME.format(instant.atZone(zone)) + " (" + zone.getId() + ")";
    }

    private boolean failure(StringBuilder data, UUID workspaceId, TaskFailedCiAttempt attempt) {
        line(data, "Failed run repository", attempt.repoName(), 200);
        line(data, "Failed run commit", attempt.commitSha(), 64);
        var summary = analyses.summaryMarkdown(workspaceId, attempt.pipelineId());
        summary.ifPresent(text -> block(data, "CI failure summary", text, 2000));
        var analysis = analyses.stored(workspaceId, attempt.pipelineId());
        analysis.ifPresent(found -> block(data, "Stored analysis", render(found), 3000));
        return summary.isPresent() || analysis.isPresent();
    }

    private static String render(CiAnalysisResponse.Analysis analysis) {
        StringBuilder text = new StringBuilder(analysis.summary());
        for (String step : analysis.steps()) {
            text.append("\n- ").append(step);
        }
        if (analysis.diff() != null) {
            text.append('\n').append(analysis.diff());
        }
        if (analysis.places() != null) {
            for (var place : analysis.places()) {
                text.append("\nPlace: ").append(place.path());
                if (place.line() != null) {
                    text.append(':').append(place.line());
                }
            }
        }
        if (analysis.hypotheses() != null) {
            for (var guess : analysis.hypotheses()) {
                text.append("\nNot proven: ").append(guess.text()).append(" Check: ").append(guess.check());
            }
        }
        for (String caveat : analysis.caveats()) {
            text.append("\nCaveat: ").append(caveat);
        }
        return text.toString();
    }

    private record ThreadData(String description, List<String> commentLines, boolean unreadable) {
    }

    private ThreadData thread(UUID workspaceId, UUID taskId) {
        TaskCommentThread thread;
        try {
            thread = boardApi.findTaskCommentThread(workspaceId, taskId, MAX_COMMENTS)
                    .filter(found -> workspaceId.equals(found.workspaceId())).orElse(null);
        } catch (RuntimeException failure) {
            log.warn("Comments could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            return new ThreadData(null, List.of(), true);
        }
        if (thread == null) {
            return new ThreadData(null, List.of(), true);
        }
        List<TaskCommentExcerpt> comments = thread.comments();
        List<String> lines = new ArrayList<>();
        // Newest first as read; appended oldest first when they fit.
        for (TaskCommentExcerpt comment : comments) {
            if (comment == null) {
                continue;
            }
            String content = cleanLine(comment.content(), MAX_COMMENT_CHARS);
            if (!content.isEmpty()) {
                lines.add("Comment: " + content);
            }
        }
        return new ThreadData(thread.description(), lines, false);
    }

    private static void appendComments(StringBuilder data, List<String> newestFirst, int maxDataChars) {
        List<String> selected = new ArrayList<>();
        long used = data.length();
        for (String line : newestFirst) {
            if (used + line.length() + 1 > maxDataChars) {
                break;
            }
            selected.add(line);
            used += line.length() + 1;
        }
        for (int i = selected.size() - 1; i >= 0; i--) {
            data.append(selected.get(i)).append('\n');
        }
    }

    private void git(StringBuilder data, UUID workspaceId, UUID taskId) {
        try {
            var summaries = gitCi.findTaskGitSummaries(workspaceId, List.of(taskId));
            if (summaries == null || summaries.items() == null) {
                data.append("Pull requests and CI: could not be read\n");
                return;
            }
            boolean foundTask = false;
            for (TaskGitSummary summary : summaries.items()) {
                if (summary == null || !taskId.equals(summary.taskId())) {
                    continue;
                }
                foundTask = true;
                data.append("Linked commits: ").append(summary.commitCount()).append('\n');
                if (summary.latestCommit() != null) {
                    line(data, "Latest commit", summary.latestCommit().messagePreview(), 300);
                }
                if (summary.primaryPr() != null) {
                    line(data, "Pull request #" + summary.primaryPr().prNumber(), summary.primaryPr().title(), 300);
                    line(data, "Pull request status", summary.primaryPr().status(), 40);
                } else {
                    data.append("Pull request: none\n");
                }
                if (summary.ci() != null) {
                    line(data, "Latest CI status", summary.ci().status(), 40);
                } else {
                    data.append("Latest CI status: none\n");
                }
            }
            if (!foundTask) {
                data.append("Linked commits: 0\n");
                data.append("Pull request: none\n");
                data.append("Latest CI status: none\n");
            }
        } catch (RuntimeException failure) {
            log.warn("Git data could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            data.append("Pull requests and CI: could not be read\n");
        }
    }

    private static void field(StringBuilder data, String label, String value) {
        if (value != null && !value.isEmpty()) {
            data.append(label).append(": ").append(value).append('\n');
        }
    }

    private String cleanLine(String value, int maxChars) {
        return PromptDefense.taskText(secrets, value, maxChars).replaceAll("\\s+", " ");
    }

    private void line(StringBuilder data, String label, String value, int maxChars) {
        String clean = cleanLine(value, maxChars);
        if (!clean.isEmpty()) {
            data.append(label).append(": ").append(clean).append('\n');
        }
    }

    private void block(StringBuilder data, String label, String value, int maxChars) {
        String clean = PromptDefense.taskText(secrets, value, maxChars);
        if (!clean.isEmpty()) {
            data.append(label).append(":\n").append(clean).append('\n');
        }
    }
}
