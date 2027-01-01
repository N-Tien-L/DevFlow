package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectHome;
import io.devflow.board.api.ProjectFacts;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.gitci.api.TaskGitSummary;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Counts and summaries that need no question: what changed, what needs attention, how the sprint stands. */
final class ProjectDigest {
    private static final int MAX_CHANGES = 20;
    private static final int MAX_HOME_CHANGES = 5;
    private static final int MAX_HOME_AT_RISK = 5;
    private static final int MAX_AT_RISK = 4;
    /** The name Board's task history uses for the due date. */
    private static final String DUE_FIELD = "dueDate";

    private ProjectDigest() {
    }

    static ProjectAnswer.Changes changes(AskFacts facts) {
        Instant since = facts.now().minus(FilterEngine.RECENT);
        List<ProjectFacts.Task> tasks = facts.tasks();
        List<ProjectAnswer.Change> items = items(facts, since, MAX_CHANGES + 1);
        return new ProjectAnswer.Changes(
                (int) tasks.stream().filter(task -> FilterEngine.isDoneSince(task, since)).count(),
                (int) tasks.stream().filter(task -> ciFailedSince(task, since, facts)).count(),
                items.stream().limit(MAX_CHANGES).toList(),
                items.size() > MAX_CHANGES || facts.project().changes().size() >= ProjectFacts.MAX_CHANGES);
    }

    static ProjectHome home(AskFacts facts, List<RiskLabels.Labelled> risks) {
        List<ProjectFacts.Task> open = facts.tasks().stream().filter(task -> !FilterEngine.isDone(task)).toList();
        Instant yesterday = facts.today().minusDays(1).atStartOfDay(facts.zone()).toInstant();
        return new ProjectHome(facts.git() != null,
                (int) open.stream().filter(task -> FilterEngine.isOverdue(task, facts)).count(),
                (int) open.stream().filter(task -> FilterEngine.isCiFailed(task, facts)).count(),
                (int) open.stream().filter(task -> !task.blockers().isEmpty()).count(),
                (int) open.stream().filter(task -> task.assigneeIds().isEmpty()).count(),
                risks.size(),
                risks.stream().limit(MAX_HOME_AT_RISK).map(ProjectDigest::atRiskTask).toList(),
                items(facts, yesterday, MAX_HOME_CHANGES));
    }

    private static ProjectHome.AtRiskTask atRiskTask(RiskLabels.Labelled labelled) {
        ProjectFacts.Task task = labelled.task();
        return new ProjectHome.AtRiskTask(task.id(), task.key(), task.title(), task.boardId(),
                labelled.label().severity().name(), RiskLabels.reasons(labelled.label()));
    }

    /**
     * Empty without an active sprint. Of several it is the one that ends next; the answer always names it.
     *
     * @param among IDs of the sprints that may be meant, empty for any
     */
    static Optional<ProjectAnswer.Figures> figures(AskFacts facts, List<UUID> among,
            List<RiskLabels.Labelled> risks) {
        Map<UUID, Severity> severity = risks.stream().collect(Collectors.toMap(
                item -> item.task().id(), item -> item.label().severity(), (first, same) -> first));
        return FilterEngine.sprints(facts).stream().filter(sprint -> "ACTIVE".equals(sprint.status()))
                .filter(sprint -> among.isEmpty() || among.contains(sprint.id()))
                .min(Comparator.comparing((ProjectFacts.Sprint sprint) ->
                                sprint.endDate() != null && sprint.endDate().isBefore(facts.today()))
                        .thenComparing(ProjectFacts.Sprint::endDate, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(sprint -> figures(sprint, facts, severity));
    }

    private static ProjectAnswer.Figures figures(ProjectFacts.Sprint sprint, AskFacts facts,
            Map<UUID, Severity> severity) {
        List<ProjectFacts.Task> tasks =
                facts.tasks().stream().filter(task -> sprint.id().equals(task.sprintId())).toList();
        boolean points = tasks.stream().allMatch(task -> task.points() != null)
                && tasks.stream().mapToInt(ProjectFacts.Task::points).sum() > 0;
        Instant since = facts.now().minus(FilterEngine.RECENT);
        LocalDate end = sprint.endDate();
        return new ProjectAnswer.Figures(sprint.id(), FilterEngine.sprintName(sprint, facts), points ? "POINTS" : "TASKS", size(tasks, points),
                size(tasks.stream().filter(FilterEngine::isDone).toList(), points),
                size(tasks.stream().filter(task -> FilterEngine.isDoneSince(task, since)).toList(), points), end,
                end == null ? null : (int) Math.max(0, ChronoUnit.DAYS.between(facts.today(), end)),
                atRisk(tasks, end, facts, severity));
    }

    private static int size(List<ProjectFacts.Task> tasks, boolean points) {
        return points ? tasks.stream().mapToInt(ProjectFacts.Task::points).sum() : tasks.size();
    }

    private static List<ProjectAnswer.Task> atRisk(List<ProjectFacts.Task> tasks, LocalDate end, AskFacts facts,
            Map<UUID, Severity> severity) {
        Comparator<ProjectFacts.Task> risk = Comparator
                .comparing((ProjectFacts.Task task) -> severityRank(severity.get(task.id())),
                        Comparator.reverseOrder())
                .thenComparing(task -> !FilterEngine.isOverdue(task, facts))
                .thenComparing(task -> !FilterEngine.isCiFailed(task, facts))
                .thenComparing(task -> task.blockers().isEmpty())
                .thenComparing(task -> !isDueUnstarted(task, end, facts))
                .thenComparing(ProjectFacts.Task::points, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(FilterEngine.byKey());
        return tasks.stream().filter(task -> !FilterEngine.isDone(task)).sorted(risk).limit(MAX_AT_RISK)
                .map(task -> FilterEngine.view(task, facts)).toList();
    }

    private static int severityRank(Severity severity) {
        if (severity == null) {
            return 0;
        }
        return switch (severity) {
            case LOW -> 1;
            case MEDIUM -> 2;
            case HIGH -> 3;
        };
    }

    private static boolean isDueUnstarted(ProjectFacts.Task task, LocalDate end, AskFacts facts) {
        return "TODO".equals(task.status()) && task.dueAt() != null && end != null
                && !LocalDate.ofInstant(task.dueAt(), facts.zone()).isAfter(end);
    }

    private static boolean ciFailedSince(ProjectFacts.Task task, Instant since, AskFacts facts) {
        if (!FilterEngine.isCiFailed(task, facts)) {
            return false;
        }
        Instant finished = FilterEngine.git(task, facts).ci().finishedAt();
        return finished != null && !finished.isBefore(since);
    }

    /** Newest first, and only the newest of a kind for each task. */
    private static List<ProjectAnswer.Change> items(AskFacts facts, Instant since, int limit) {
        Map<UUID, ProjectFacts.Task> tasks = facts.tasks().stream()
                .collect(Collectors.toMap(ProjectFacts.Task::id, Function.identity(), (first, same) -> first));
        var items = new ArrayList<ProjectAnswer.Change>();
        var moved = new HashSet<UUID>();
        facts.project().changes().stream().filter(change -> !change.at().isBefore(since))
                .filter(change -> tasks.containsKey(change.taskId()))
                .sorted(Comparator.comparing(ProjectFacts.Change::at).reversed())
                .forEach(change -> item(change, tasks, moved).ifPresent(items::add));
        for (ProjectFacts.Task task : tasks.values()) {
            if (ciFailedSince(task, since, facts)) {
                TaskGitSummary git = FilterEngine.git(task, facts);
                items.add(change("CI_FAILED", task, null,
                        git.primaryPr() == null ? null : "#" + git.primaryPr().prNumber(), git.ci().finishedAt()));
            }
        }
        var seen = new HashSet<String>();
        return items.stream().sorted(Comparator.comparing(ProjectAnswer.Change::at).reversed())
                .filter(item -> seen.add(item.kind() + item.taskId())).limit(limit).toList();
    }

    /** @param moved tasks with a newer move, so an older one no longer says where they are */
    private static Optional<ProjectAnswer.Change> item(ProjectFacts.Change change,
            Map<UUID, ProjectFacts.Task> tasks, HashSet<UUID> moved) {
        ProjectFacts.Task task = tasks.get(change.taskId());
        return switch (change.action()) {
            case "CREATE" -> Optional.of(change("CREATED", task, null, null, change.at()));
            case "MOVE" -> move(change, task, moved);
            case "UPDATE" -> change.fields().contains(DUE_FIELD)
                    ? Optional.of(change("DUE_CHANGED", task, null, null, change.at())) : Optional.empty();
            case "LINK_CREATED" -> blocked(task, tasks).map(blocked -> change("BLOCKED", blocked, null,
                    String.join(", ", FilterEngine.blockerKeys(blocked)), change.at()));
            default -> Optional.empty();
        };
    }

    private static Optional<ProjectAnswer.Change> move(ProjectFacts.Change change, ProjectFacts.Task task,
            HashSet<UUID> moved) {
        if (change.toStatus() == null || change.toStatus().equals(change.fromStatus())) {
            return Optional.empty();
        }
        boolean newest = moved.add(task.id());
        if ("DONE".equals(change.toStatus())) {
            return Optional.of(change("COMPLETED", task, null, null, change.at()));
        }
        if ("DONE".equals(change.fromStatus())) {
            return Optional.of(change("REOPENED", task, null, null, change.at()));
        }
        return newest ? Optional.of(change("MOVED", task, task.status(), null, change.at())) : Optional.empty();
    }

    /**
     * The history names the task whose page the link was added on, which may be either side. So the blocked task is
     * known only when just one task fits; a guess would report an old link as news.
     */
    private static Optional<ProjectFacts.Task> blocked(ProjectFacts.Task task, Map<UUID, ProjectFacts.Task> tasks) {
        List<ProjectFacts.Task> fitting = tasks.values().stream()
                .filter(other -> other.id().equals(task.id()) ? !other.blockers().isEmpty()
                        : other.blockers().stream().anyMatch(blocker -> blocker.id().equals(task.id())))
                .limit(2).toList();
        return fitting.size() == 1 ? Optional.of(fitting.getFirst()) : Optional.empty();
    }

    private static ProjectAnswer.Change change(String kind, ProjectFacts.Task task, String status, String detail,
            Instant at) {
        return new ProjectAnswer.Change(kind, task.id(), task.boardId(), task.key(), task.title(), status, detail, at);
    }
}
