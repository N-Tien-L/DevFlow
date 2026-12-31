package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectFilter;
import io.devflow.board.api.ProjectFacts;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Runs a filter over the facts of one request. */
final class FilterEngine {
    static final int MAX_TASKS = 50;
    static final String NOBODY = "none";
    static final Duration RECENT = Duration.ofDays(7);
    private static final int MAX_DROPS = 3;
    private static final int MAX_LABELS = 50;
    private static final int SOON_DAYS = 3;
    private static final int OLD_SPRINT_DAYS = 60;
    private static final Pattern KEY = Pattern.compile("t-\\d{3,}");
    private static final List<String> PRIORITIES = List.of("URGENT", "HIGH", "MEDIUM", "LOW");

    private static final Comparator<ProjectFacts.Task> BY_KEY = Comparator.comparing(ProjectFacts.Task::key,
            Comparator.nullsLast(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder())));
    private static final Comparator<ProjectFacts.Task> ORDER = Comparator
            .comparing(ProjectFacts.Task::dueAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparingInt(FilterEngine::priorityRank)
            .thenComparing(BY_KEY);

    private FilterEngine() {
    }

    /** The matching tasks in scope: earliest due first, then the most urgent, then by key. */
    static List<ProjectFacts.Task> match(ProjectFilter filter, AskFacts facts) {
        return facts.tasks().stream().filter(condition(filter, facts)).sorted(ORDER).toList();
    }

    static boolean needsGit(ProjectFilter filter) {
        return filter.code() != null;
    }

    static ProjectAnswer.TaskList answer(ProjectFilter filter, List<String> changed, AskFacts facts) {
        List<ProjectFacts.Task> tasks = match(filter, facts);
        return new ProjectAnswer.TaskList(filter, changed, tasks.size(),
                (int) tasks.stream().filter(task -> isOverdue(task, facts)).count(),
                tasks.stream().limit(MAX_TASKS).map(task -> view(task, facts)).toList(),
                tasks.isEmpty() ? drops(filter, facts) : List.of(), choices(filter, facts));
    }

    static ProjectAnswer.Task view(ProjectFacts.Task task, AskFacts facts) {
        TaskGitSummary git = git(task, facts);
        TaskGitPrSummary pr = git == null ? null : git.primaryPr();
        String ci = git == null || git.ci() == null || git.ci().staleForLatestCommit() ? null : git.ci().status();
        String board = facts.project().boards().stream().filter(one -> one.id().equals(task.boardId()))
                .map(ProjectFacts.Board::name).findFirst().orElse(null);
        String sprint = facts.project().sprints().stream().filter(one -> one.id().equals(task.sprintId()))
                .map(ProjectFacts.Sprint::name).findFirst().orElse(null);
        return new ProjectAnswer.Task(task.id(), task.key(), task.title(), task.boardId(), board, task.status(),
                task.assigneeIds().stream().map(facts.names()::get).filter(Objects::nonNull).toList(), task.dueAt(),
                isOverdue(task, facts), task.priority(), task.points(), sprint, pr == null ? null : pr.prNumber(),
                pr == null ? null : pr.status(), ci, blockerKeys(task),
                (int) task.assigneeIds().stream().filter(id -> !facts.names().containsKey(id)).count());
    }

    static List<String> blockerKeys(ProjectFacts.Task task) {
        return task.blockers().stream().map(ProjectFacts.Blocker::key).filter(Objects::nonNull).toList();
    }

    static boolean isDone(ProjectFacts.Task task) {
        return "DONE".equals(task.status());
    }

    /** The board's rule: the due time has passed. */
    static boolean isOverdue(ProjectFacts.Task task, AskFacts facts) {
        return !isDone(task) && task.dueAt() != null && task.dueAt().isBefore(facts.now());
    }

    /** As the board shows it: a result of an earlier commit does not count, and neither does a timeout. */
    static boolean isCiFailed(ProjectFacts.Task task, AskFacts facts) {
        TaskGitSummary git = git(task, facts);
        return git != null && git.ci() != null && "FAILED".equals(git.ci().status())
                && !git.ci().staleForLatestCommit();
    }

    static boolean isDoneSince(ProjectFacts.Task task, Instant since) {
        return isDone(task) && task.completedAt() != null && !task.completedAt().isBefore(since);
    }

    static Comparator<ProjectFacts.Task> byKey() {
        return BY_KEY;
    }

    static TaskGitSummary git(ProjectFacts.Task task, AskFacts facts) {
        return facts.git() == null ? null : facts.git().get(task.id());
    }

    static List<ProjectFacts.Sprint> sprints(AskFacts facts) {
        return facts.project().sprints().stream()
                .filter(sprint -> facts.boardId() == null || facts.boardId().equals(sprint.boardId())).toList();
    }

    /** The name, with the board when another sprint in scope is called the same. */
    static String sprintName(ProjectFacts.Sprint sprint, AskFacts facts) {
        boolean shared = sprints(facts).stream().anyMatch(other -> !other.id().equals(sprint.id())
                && Folding.fold(other.name()).equals(Folding.fold(sprint.name())));
        return facts.project().boards().stream().filter(board -> shared && board.id().equals(sprint.boardId()))
                .map(board -> sprint.name() + " (" + board.name() + ")").findFirst().orElse(sprint.name());
    }

    private static Predicate<ProjectFacts.Task> condition(ProjectFilter filter, AskFacts facts) {
        Predicate<ProjectFacts.Task> all = task -> true;
        for (var field : FilterFields.of(filter).entrySet()) {
            all = all.and(condition(field.getKey(), field.getValue(), facts));
        }
        return all;
    }

    private static Predicate<ProjectFacts.Task> condition(String field, String value, AskFacts facts) {
        return switch (field) {
            case "assignee" -> task -> NOBODY.equals(value) ? task.assigneeIds().isEmpty()
                    : task.assigneeIds().contains(UUID.fromString(value));
            case "status" -> task -> "OPEN".equals(value) ? !isDone(task) : value.equals(task.status());
            case "priority" -> task -> "HIGH_UP".equals(value)
                    ? "HIGH".equals(task.priority()) || "URGENT".equals(task.priority())
                    : value.equals(task.priority());
            case "due" -> task -> isDue(task, value, facts);
            case "sprint" -> task -> NOBODY.equals(value) ? task.sprintId() == null
                    : UUID.fromString(value).equals(task.sprintId());
            case "code" -> task -> "CI_FAILED".equals(value) ? isCiFailed(task, facts) : hasOpenPr(task, facts);
            case "blocked" -> task -> !task.blockers().isEmpty();
            case "completed" -> task -> isDoneSince(task, facts.now().minus(RECENT));
            case "label" -> {
                String label = labelKey(value);
                yield task -> task.labels().stream().anyMatch(name -> labelKey(name).equals(label));
            }
            case "text" -> hasText(value);
            default -> throw new IllegalArgumentException(field);
        };
    }

    /** A name without any Latin letter would fold to nothing. */
    private static String labelKey(String name) {
        String folded = Folding.fold(name);
        return folded.isEmpty() ? name : folded;
    }

    private static boolean isDue(ProjectFacts.Task task, String value, AskFacts facts) {
        if ("NONE".equals(value) || task.dueAt() == null) {
            return "NONE".equals(value) && task.dueAt() == null;
        }
        if (isDone(task)) {
            return false;
        }
        LocalDate today = facts.today();
        LocalDate due = LocalDate.ofInstant(task.dueAt(), facts.zone());
        return switch (value) {
            case "OVERDUE" -> isOverdue(task, facts);
            case "TODAY" -> due.equals(today);
            case "SOON" -> !isOverdue(task, facts) && !due.isAfter(today.plusDays(SOON_DAYS));
            case "THIS_WEEK" -> {
                LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                yield !due.isBefore(monday) && due.isBefore(monday.plusWeeks(1));
            }
            default -> throw new IllegalArgumentException(value);
        };
    }

    private static boolean hasOpenPr(ProjectFacts.Task task, AskFacts facts) {
        TaskGitSummary git = git(task, facts);
        return git != null && git.openPrCount() > 0;
    }

    /** A whole key names one task, so T-100 does not find T-1000. */
    private static Predicate<ProjectFacts.Task> hasText(String value) {
        String key = Folding.fold(value);
        String text = plain(value);
        return task -> KEY.matcher(key).matches() && task.key() != null && key.equals(Folding.fold(task.key()))
                || !text.isEmpty() && plain(task.title()).contains(text)
                || !KEY.matcher(key).matches() && !key.isEmpty() && task.key() != null
                        && Folding.fold(task.key()).contains(key);
    }

    private static String plain(String text) {
        return Folding.fold(text.replace('-', ' '));
    }

    private static int priorityRank(ProjectFacts.Task task) {
        int rank = PRIORITIES.indexOf(task.priority());
        return rank < 0 ? PRIORITIES.size() : rank;
    }

    private static List<ProjectAnswer.Drop> drops(ProjectFilter filter, AskFacts facts) {
        Map<String, String> fields = FilterFields.of(filter);
        if (fields.size() < 2) {
            return List.of();
        }
        var drops = new ArrayList<ProjectAnswer.Drop>();
        for (String field : fields.keySet()) {
            var fewer = new LinkedHashMap<>(fields);
            fewer.remove(field);
            drops.add(new ProjectAnswer.Drop(field, match(FilterFields.toFilter(fewer), facts).size()));
        }
        return drops.stream().filter(drop -> drop.total() > 0)
                .sorted(Comparator.comparingInt(ProjectAnswer.Drop::total).reversed()).limit(MAX_DROPS).toList();
    }

    private static ProjectAnswer.Choices choices(ProjectFilter filter, AskFacts facts) {
        List<ProjectAnswer.Named> people = facts.names().entrySet().stream()
                .map(person -> new ProjectAnswer.Named(person.getKey(), person.getValue(),
                        person.getKey().equals(facts.caller())))
                .sorted(Comparator.comparing(ProjectAnswer.Named::current).reversed()
                        .thenComparing(person -> Folding.fold(person.name()))
                        .thenComparing(ProjectAnswer.Named::id))
                .toList();
        LocalDate oldest = facts.today().minusDays(OLD_SPRINT_DAYS);
        // The sprint of the filter stays, however old, because its name is shown.
        List<ProjectAnswer.Named> sprints = sprints(facts).stream()
                .filter(sprint -> !"COMPLETED".equals(sprint.status()) || sprint.endDate() == null
                        || !sprint.endDate().isBefore(oldest) || sprint.id().toString().equals(filter.sprint()))
                .map(sprint -> new ProjectAnswer.Named(sprint.id(), sprintName(sprint, facts),
                        "ACTIVE".equals(sprint.status())))
                .toList();
        return new ProjectAnswer.Choices(people, sprints, labels(facts).stream().limit(MAX_LABELS).toList());
    }

    /** The label names in scope, each once however it is written. */
    static List<String> labels(AskFacts facts) {
        var labels = new TreeMap<String, String>();
        facts.tasks().forEach(task -> task.labels().forEach(name -> labels.putIfAbsent(labelKey(name), name)));
        return List.copyOf(labels.values());
    }
}
