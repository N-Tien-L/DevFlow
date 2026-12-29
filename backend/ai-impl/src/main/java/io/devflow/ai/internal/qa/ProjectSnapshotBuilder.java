package io.devflow.ai.internal.qa;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.qa.ProjectSnapshot.AssigneeLoad;
import io.devflow.ai.internal.qa.ProjectSnapshot.SprintLoad;
import io.devflow.ai.internal.qa.ProjectSnapshot.Summary;
import io.devflow.ai.internal.qa.ProjectSnapshot.TaskEntry;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskPlanning;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.TaskSprint;
import io.devflow.board.api.TaskSummary;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns a project's tasks into the JSON data block for the model: exact counts over all tasks,
 * asker-pinned assignee summaries, and query-scoped (or unfinished-first board-order) tasks sized
 * with {@code O(1)} incremental character-length accounting without repeated full-snapshot serialization.
 * Titles and names are protected via {@link PromptDefense#protectSnapshotValue} before single-line
 * truncation; nothing else about a task (description, comments) is sent.
 */
final class ProjectSnapshotBuilder {

    static final String SUMMARY_ID = "S0";
    static final String UNKNOWN_MEMBER = "Unknown member";
    static final int MAX_NAME_CHARS = 80;
    static final int MAX_SPRINT_NAME_CHARS = 60;
    static final int MAX_SPRINTS = 6;

    private static final String DONE = ColumnStatusCategory.DONE.name();
    private static final String ACTIVE_SPRINT = "ACTIVE";
    private static final String COMPLETED_SPRINT = "COMPLETED";
    private static final int DUE_SOON_DAYS = 7;
    private static final int WARNING_KEY_OVERHEAD = ",\"partialSnapshotWarning\":\"\"".length();

    /** Above everything else together: a question that names a task needs that task. */
    private static final double SCORE_KEY = 100.0;
    private static final double SCORE_SPRINT = 5.0;
    private static final double SCORE_DONE_THIS_WEEK = 5.0;
    private static final double SCORE_SELF = 4.0;
    private static final double SCORE_OVERDUE = 3.0;
    private static final double SCORE_DUE_SOON = 2.0;
    private static final double SCORE_UNASSIGNED = 3.0;
    private static final double SCORE_PRIORITY = 3.0;
    private static final double SCORE_BLOCKED = 3.0;
    private static final double SCORE_STATUS = 2.5;
    private static final double SCORE_LEXICAL_PER_TOKEN = 1.5;
    private static final double SCORE_LEXICAL_CAP = 9.0;

    // Control characters (newlines included) and whitespace runs collapse to one space.
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");
    private static final Pattern WORD_TOKEN = Pattern.compile("[\\p{L}\\p{Nd}]+", Pattern.UNICODE_CHARACTER_CLASS);

    private static final Pattern ASKS_SELF = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:my|me|i|mine|myself|c\\u1ee7a\\s+t\\u00f4i|c\\u1ee7a\\s+m\\u00ecnh"
                    + "|t\\u00f4i|m\\u00ecnh|cua\\s+toi|cua\\s+minh)(?!\\p{L})");
    private static final Pattern ASKS_OVERDUE = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:overdue|late|past\\s+due|missed|delayed"
                    + "|qu\\u00e1\\s+h\\u1ea1n|tr\\u1ec5\\s+h\\u1ea1n|tr\\u1ec5|ch\\u1eadm\\s+ti\\u1ebfn\\s+\\u0111\\u1ed9"
                    + "|qua\\s+han|tre\\s+han)(?!\\p{L})");
    private static final Pattern ASKS_DUE_SOON = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:due\\s+soon|upcoming|this\\s+week|next\\s+7\\s+days|next\\s+week|tomorrow|today"
                    + "|s\\u1eafp\\s+\\u0111\\u1ebfn\\s+h\\u1ea1n|s\\u1eafp\\s+h\\u1ebft\\s+h\\u1ea1n"
                    + "|tu\\u1ea7n\\s+n\\u00e0y|h\\u00f4m\\s+nay|ng\\u00e0y\\s+mai"
                    + "|sap\\s+den\\s+han|sap\\s+het\\s+han|tuan\\s+nay|hom\\s+nay|ngay\\s+mai)(?!\\p{L})");
    private static final Pattern ASKS_UNASSIGNED = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:unassigned|no\\s+assignee|without\\s+assignee|nobody|no\\s+one"
                    + "|ch\\u01b0a\\s+g\\u00e1n|ch\\u01b0a\\s+giao|ch\\u01b0a\\s+c\\u00f3\\s+ng\\u01b0\\u1eddi"
                    + "|kh\\u00f4ng\\s+ai|chua\\s+gan|chua\\s+giao)(?!\\p{L})");
    private static final Pattern ASKS_PRIORITY = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:urgent|priority|priorities|important|critical"
                    + "|kh\\u1ea9n(?:\\s+c\\u1ea5p)?|g\\u1ea5p|\\u01b0u\\s+ti\\u00ean|quan\\s+tr\\u1ecdng"
                    + "|khan\\s+cap|uu\\s+tien|quan\\s+trong)(?!\\p{L})");
    private static final Pattern ASKS_BLOCKED = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:blocked|blocker|blockers|stuck|waiting\\s+on"
                    + "|b\\u1ecb\\s+ch\\u1eb7n|b\\u1ecb\\s+k\\u1eb9t|v\\u01b0\\u1edbng|bi\\s+chan|bi\\s+ket)(?!\\p{L})");
    private static final Pattern STATUS_TODO = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:todo|to-do|to_do|backlog|not\\s+started"
                    + "|c\\u1ea7n\\s+l\\u00e0m|ch\\u01b0a\\s+b\\u1eaft\\s+\\u0111\\u1ea7u"
                    + "|to\\s+do\\s+(?:tasks?|items?|cards?|column|status|list))(?!\\p{L})");
    private static final Pattern STATUS_IN_PROGRESS = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:in\\s+progress|in-progress|in_progress|doing|wip|ongoing"
                    + "|\\u0111ang\\s+th\\u1ef1c\\s+hi\\u1ec7n|\\u0111ang\\s+x\\u1eed\\s+l\\u00fd"
                    + "|\\u0111ang\\s+ti\\u1ebfn\\s+h\\u00e0nh|dang\\s+thuc\\s+hien|dang\\s+xu\\s+ly"
                    + "|(?:status|column|c\\u1ed9t|tr\\u1ea1ng\\s+th\\u00e1i|tasks?|vi\\u1ec7c"
                    + "|c\\u00f4ng\\s+vi\\u1ec7c)\\s+\\u0111ang\\s+l\\u00e0m)(?!\\p{L})");
    private static final Pattern STATUS_IN_REVIEW = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:in\\s+review|in-review|in_review|reviewing|code\\s+review|pr\\s+review"
                    + "|\\u0111ang\\s+duy\\u1ec7t|ch\\u1edd\\s+duy\\u1ec7t|\\u0111ang\\s+review"
                    + "|dang\\s+duyet|cho\\s+duyet)(?!\\p{L})");
    private static final Pattern STATUS_DONE = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:completed|finished|closed|\\u0111\\u00e3\\s+xong"
                    + "|\\u0111\\u00e3\\s+ho\\u00e0n\\s+th\\u00e0nh|da\\s+xong|da\\s+hoan\\s+thanh"
                    + "|(?<!not )done|(?<!ch\\u01b0a )ho\\u00e0n\\s+th\\u00e0nh)(?!\\p{L})");

    private static final Pattern TASK_KEY = Pattern.compile(
            "(?iuU)(?<![\\p{L}\\p{Nd}])t-?0*(\\d{1,6})(?![\\p{L}\\p{Nd}])");
    private static final Pattern ASKS_SPRINT = Pattern.compile("(?iuU)(?<!\\p{L})sprints?(?!\\p{L})");
    private static final Pattern ASKS_THIS_WEEK = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:this\\s+week|tu\\u1ea7n\\s+n\\u00e0y|tuan\\s+nay)(?!\\p{L})");
    private static final Pattern ASKS_FINISHED = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?<!ch\\u01b0a )(?<!chua )(?<!not )(?:done|completed?|finish(?:ed)?|closed|xong"
                    + "|ho\\u00e0n\\s+th\\u00e0nh|hoan\\s+thanh"
                    + "|l\\u00e0m\\s+\\u0111\\u01b0\\u1ee3c|lam\\s+duoc)(?!\\p{L})");

    private static final Set<String> QUERY_STOPWORDS = Set.of(
            "the", "and", "for", "with", "from", "about", "that", "this", "these", "those",
            "are", "was", "were", "have", "has", "had", "does", "did", "not", "but", "into",
            "how", "many", "much", "what", "who", "when", "where", "why", "which", "whose",
            "in", "on", "to", "of", "at", "by", "or", "is", "be", "an", "as", "it", "we", "you",
            "still", "yet", "left", "remaining", "open", "all", "any", "list", "show", "tell",
            "task", "tasks", "card", "cards", "ticket", "tickets", "item", "items", "project", "board",
            "c\u1ee7a", "l\u00e0", "c\u00f3", "v\u00e0", "c\u00e1c", "cho", "v\u1edbi", "trong", "n\u00e0y",
            "\u0111\u00f3", "ai", "g\u00ec", "n\u00e0o", "bao", "nhi\u00eau", "c\u00f2n", "\u0111ang",
            "l\u00e0m", "vi\u1ec7c", "c\u00f4ng", "d\u1ef1", "\u00e1n", "ch\u01b0a", "xong", "kh\u00f4ng",
            "nh\u1eefng", "m\u1ed9t", "\u0111\u01b0\u1ee3c", "khi");

    private final AiProperties.Qa limits;
    private final ObjectMapper mapper;

    ProjectSnapshotBuilder(AiProperties.Qa limits) {
        this(limits, ProjectSnapshot.JSON);
    }

    /** Package-private hook for tests verifying {@code O(1)} full-snapshot serialization count. */
    ProjectSnapshotBuilder(AiProperties.Qa limits, ObjectMapper mapper) {
        this.limits = limits;
        this.mapper = mapper;
    }

    /**
     * Built snapshot JSON, counts, exact valid citation IDs ({@code "S0"} plus final listed {@code "T1".."Tn"}),
     * and compact entry summaries keyed by those IDs for conditional Pass-2 NLI verification.
     */
    record Built(String json, int totalTasks, int tasksListed, Set<String> validIds,
            Map<String, String> citedEntrySummaries) {
    }

    Built build(List<TaskSummary> tasks, Function<UUID, String> names, UUID askerId, ReaderTime time, int maxChars) {
        return build(tasks, names, askerId, time, maxChars, null);
    }

    /**
     * The result stays within {@code min(maxChars, devflow.ai.qa.max-context-chars)} whenever the bare summary
     * fits. The asking user ({@code asker == true}) is pinned at index {@code 0} of {@code summary.assignees}
     * before slicing to {@code maxAssignees} and stays pinned during budget trimming unless even a single
     * assignee cannot fit. When {@code question} is non-blank, tasks are prioritized by EN/VI relevance signals
     * with deterministic unfinished-first then original board-order tie-breaking; {@code summary} always covers
     * every task.
     */
    Built build(List<TaskSummary> tasks, Function<UUID, String> names, UUID askerId, ReaderTime time, int maxChars,
            String question) {
        Map<UUID, String> nameCache = new HashMap<>();
        Function<UUID, String> name = id -> id == null ? null : nameCache.computeIfAbsent(id,
                key -> protectSingleLine(names.apply(key), MAX_NAME_CHARS, UNKNOWN_MEMBER));

        Totals totals = aggregate(tasks, name, askerId, time);
        int totalTasks = tasks.size();
        int totalAssignees = totals.allAssignees.size();
        int maxPeople = Math.min(limits.getMaxAssignees(), totalAssignees);
        List<AssigneeLoad> candidateAssignees = totals.allAssignees.subList(0, maxPeople);
        boolean hasAsker = !candidateAssignees.isEmpty() && candidateAssignees.get(0).asker();

        int budget = Math.min(maxChars, limits.getMaxContextChars());

        // Measure bare summary JSON (no assignees, no tasks, no partialSnapshotWarning) once.
        int bareNoWarningLen = json(new ProjectSnapshot(
                summary(time, totalTasks, 0, totals, List.of(), null), List.of())).length();
        // Counts for the whole project matter more than counts per sprint, so a tiny budget drops sprints first.
        int warningLen = WARNING_KEY_OVERHEAD + partialWarning(Math.max(1, totalTasks), totalTasks).length();
        while (bareNoWarningLen + warningLen > budget && !totals.sprints.isEmpty()) {
            totals.sprints.remove(totals.sprints.size() - 1);
            bareNoWarningLen = json(new ProjectSnapshot(
                    summary(time, totalTasks, 0, totals, List.of(), null), List.of())).length();
        }
        BudgetModel model = new BudgetModel(bareNoWarningLen, totalTasks, totalAssignees, new int[maxPeople + 1]);

        int people = 0;
        List<TaskEntry> finalEntries = new ArrayList<>();

        if (bareNoWarningLen <= budget) {
            for (int k = 0; k < maxPeople; k++) {
                int entryLen = json(candidateAssignees.get(k)).length();
                model.assigneePrefix[k + 1] = model.assigneePrefix[k] + (k > 0 ? 1 : 0) + entryLen;
            }

            int bareWithWarningLen = model.length(0, 0, 0, true);
            int minPeople = (hasAsker && model.length(0, 0, 1, true) <= budget) ? 1 : 0;
            int peopleBudget = bareWithWarningLen + Math.max(0, budget - bareWithWarningLen) / 2;
            people = maxPeople;
            while (people > minPeople && model.length(0, 0, people, true) > peopleBudget) {
                people--;
            }

            List<TaskSummary> ordered = orderTasks(tasks, name, askerId, time, question);
            int maxCandidates = Math.min(limits.getMaxTasks(), totalTasks);
            boolean canDropWarning = totalTasks <= limits.getMaxTasks();
            List<TaskEntry> serializedCandidates = new ArrayList<>(maxCandidates);
            int runningTaskChars = 0;
            int bestListed = 0;
            int bestTaskChars = 0;

            for (int i = 0; i < maxCandidates; i++) {
                TaskEntry entry = entry("T" + (i + 1), ordered.get(i), name, time);
                int entryLen = json(entry).length();
                int nextTaskChars = runningTaskChars + (i > 0 ? 1 : 0) + entryLen;
                int nextListed = i + 1;
                int lenWithWarning = model.length(nextListed, nextTaskChars, people, true);
                if (lenWithWarning <= budget) {
                    serializedCandidates.add(entry);
                    runningTaskChars = nextTaskChars;
                    bestListed = nextListed;
                    bestTaskChars = nextTaskChars;
                    continue;
                }
                // If all tasks can fit once tasksNotListed hits 0 and partialSnapshotWarning disappears,
                // keep probing until even the warning-free size exceeds budget.
                if (canDropWarning && model.length(nextListed, nextTaskChars, people, false) <= budget) {
                    serializedCandidates.add(entry);
                    runningTaskChars = nextTaskChars;
                    continue;
                }
                break;
            }
            if (bestListed > 0) {
                finalEntries = new ArrayList<>(serializedCandidates.subList(0, bestListed));
            }

            // Give unused room back to named people (asker stays first at index 0).
            while (people < maxPeople && model.length(bestListed, bestTaskChars, people + 1, true) <= budget) {
                people++;
            }
        }

        List<AssigneeLoad> selectedAssignees = candidateAssignees.subList(0, people);
        String finalJson = json(buildSnapshot(time, totalTasks, totals, selectedAssignees, finalEntries));

        // Bounded safety guard against any unexpected length divergence (never needed when BudgetModel is exact).
        while (finalJson.length() > budget && (!finalEntries.isEmpty() || people > 0)) {
            if (!finalEntries.isEmpty()) {
                finalEntries.remove(finalEntries.size() - 1);
            } else {
                people--;
                selectedAssignees = candidateAssignees.subList(0, people);
            }
            finalJson = json(buildSnapshot(time, totalTasks, totals, selectedAssignees, finalEntries));
        }

        // Build validIds and citedEntrySummaries strictly from the FINAL listed entries after slicing/popping.
        Set<String> validIds = new LinkedHashSet<>(finalEntries.size() + 1);
        Map<String, String> entrySummaries = new LinkedHashMap<>(finalEntries.size() + 1);
        validIds.add(SUMMARY_ID);
        entrySummaries.put(SUMMARY_ID, summarizeSummary(time, totalTasks, finalEntries.size(), totals,
                selectedAssignees));
        for (TaskEntry entry : finalEntries) {
            validIds.add(entry.id());
            entrySummaries.put(entry.id(), summarizeTask(entry));
        }

        return new Built(finalJson, totalTasks, finalEntries.size(),
                Collections.unmodifiableSet(validIds), Collections.unmodifiableMap(entrySummaries));
    }

    private static ProjectSnapshot buildSnapshot(ReaderTime time, int totalTasks, Totals totals,
            List<AssigneeLoad> assignees, List<TaskEntry> listed) {
        int tasksListed = listed.size();
        int tasksNotListed = totalTasks - tasksListed;
        return new ProjectSnapshot(summary(time, totalTasks, tasksListed, totals, assignees,
                partialWarning(tasksNotListed, totalTasks)), List.copyOf(listed));
    }

    private static Summary summary(ReaderTime time, int totalTasks, int tasksListed, Totals totals,
            List<AssigneeLoad> assignees, String warning) {
        int otherSprints = totals.sprintCount - totals.sprints.size();
        // An empty list says that there is no sprint, so a list that is unknown or did not fit is left out.
        boolean sprintsKnown = totals.planningKnown && (otherSprints == 0 || !totals.sprints.isEmpty());
        return new Summary(time.today().toString(), time.zone().getId(), totalTasks, tasksListed,
                totalTasks - tasksListed, totals.byStatus, totals.notDone, totals.done, totals.unassignedNotDone,
                totals.overdueNotDone, totals.dueSoonNotDone, totals.urgentNotDone, totals.highNotDone,
                totals.blockedNotDone, totals.planningKnown ? totals.doneThisWeek : null,
                sprintsKnown ? List.copyOf(totals.sprints) : null, otherSprints == 0 ? null : otherSprints,
                List.copyOf(assignees),
                totals.allAssignees.size() - assignees.size(), warning);
    }

    private static Totals aggregate(List<TaskSummary> tasks, Function<UUID, String> name, UUID askerId,
            ReaderTime time) {
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        for (ColumnStatusCategory category : ColumnStatusCategory.values()) {
            byStatus.put(category.name(), 0);
        }
        // Per assignee: {not done, done, overdue, points not done}, in order of first appearance.
        Map<UUID, int[]> loads = new LinkedHashMap<>();
        int done = 0;
        int unassignedNotDone = 0;
        int overdueNotDone = 0;
        int dueSoonNotDone = 0;
        int urgentNotDone = 0;
        int highNotDone = 0;
        int blockedNotDone = 0;
        int doneThisWeek = 0;
        // Per sprint: {not done, done, points not done, points done}.
        Map<UUID, TaskSprint> sprints = new LinkedHashMap<>();
        Map<UUID, int[]> sprintLoads = new HashMap<>();
        // Every task has a key, so without any key the facts come from a Board that does not send them yet.
        boolean planningKnown = tasks.isEmpty();
        for (TaskSummary task : tasks) {
            planningKnown |= task.planning() != null && task.planning().taskKey() != null;
            byStatus.merge(statusOf(task), 1, Integer::sum);
            boolean finished = isDone(task);
            boolean overdue = isOverdue(task, time);
            int points = task.planning() == null || task.planning().storyPoints() == null ? 0
                    : task.planning().storyPoints();
            TaskSprint sprint = sprintOf(task);
            if (sprint != null) {
                sprints.putIfAbsent(sprint.id(), sprint);
                int[] load = sprintLoads.computeIfAbsent(sprint.id(), ignored -> new int[4]);
                load[finished ? 1 : 0]++;
                load[finished ? 3 : 2] += points;
            }
            if (finished) {
                done++;
                if (isDoneThisWeek(task, time)) {
                    doneThisWeek++;
                }
            } else {
                if (task.assigneeId() == null) {
                    unassignedNotDone++;
                }
                if (overdue) {
                    overdueNotDone++;
                }
                if (isDueSoon(task, time)) {
                    dueSoonNotDone++;
                }
                if (task.priority() == TaskPriority.URGENT) {
                    urgentNotDone++;
                }
                if (task.priority() == TaskPriority.HIGH) {
                    highNotDone++;
                }
                if (task.blocked()) {
                    blockedNotDone++;
                }
            }
            if (task.assigneeId() != null) {
                int[] load = loads.computeIfAbsent(task.assigneeId(), ignored -> new int[4]);
                load[finished ? 1 : 0]++;
                load[3] += finished ? 0 : points;
                if (overdue) {
                    load[2]++;
                }
            }
        }
        List<AssigneeLoad> sorted = new ArrayList<>(loads.size());
        loads.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<UUID, int[]> load) -> load.getValue()[0]).reversed())
                .map(load -> new AssigneeLoad(name.apply(load.getKey()), load.getKey().equals(askerId),
                        load.getValue()[0], load.getValue()[1], load.getValue()[2], load.getValue()[3]))
                .forEach(sorted::add);

        // Pin asker at index 0 before slicing maxAssignees and before tail-trimming for budget.
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).asker()) {
                AssigneeLoad asker = sorted.remove(i);
                sorted.add(0, asker);
                break;
            }
        }
        return new Totals(byStatus, tasks.size() - done, done, unassignedNotDone, overdueNotDone, dueSoonNotDone,
                urgentNotDone, highNotDone, blockedNotDone, planningKnown, doneThisWeek,
                sprintLoads(sprints, sprintLoads), sprints.size(), sorted);
    }

    /** The active sprints, then the planned ones by start, then the completed ones with the latest end first. */
    private static List<SprintLoad> sprintLoads(Map<UUID, TaskSprint> sprints, Map<UUID, int[]> loads) {
        Comparator<TaskSprint> byStart = Comparator.comparing(TaskSprint::startDate,
                Comparator.nullsLast(Comparator.naturalOrder()));
        Comparator<TaskSprint> byEnd = Comparator.comparing(TaskSprint::endDate,
                Comparator.nullsLast(Comparator.reverseOrder()));
        return sprints.values().stream()
                .sorted(Comparator.comparingInt(ProjectSnapshotBuilder::sprintRank)
                        .thenComparing((a, b) -> sprintRank(a) == 2 ? byEnd.compare(a, b) : byStart.compare(a, b)))
                .limit(MAX_SPRINTS)
                .map(sprint -> {
                    int[] load = loads.get(sprint.id());
                    return new SprintLoad(sprintName(sprint), sprint.status(), text(sprint.startDate()),
                            text(sprint.endDate()), load[0], load[1], load[2], load[3]);
                })
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private static int sprintRank(TaskSprint sprint) {
        return ACTIVE_SPRINT.equals(sprint.status()) ? 0 : COMPLETED_SPRINT.equals(sprint.status()) ? 2 : 1;
    }

    private static String sprintName(TaskSprint sprint) {
        return protectSingleLine(sprint.name(), MAX_SPRINT_NAME_CHARS, "(unnamed)");
    }

    private static TaskSprint sprintOf(TaskSummary task) {
        return task.planning() == null ? null : task.planning().sprint();
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static List<TaskSummary> orderTasks(List<TaskSummary> tasks, Function<UUID, String> name, UUID askerId,
            ReaderTime time, String question) {
        if (tasks.isEmpty()) {
            return List.of();
        }
        QuerySignals signals = QuerySignals.parse(question);
        if (signals == null) {
            List<TaskSummary> ordered = new ArrayList<>(tasks);
            ordered.sort(Comparator.comparingInt(task -> isDone(task) ? 1 : 0));
            return ordered;
        }
        Set<UUID> askedSprints = signals.asksSprint ? askedSprints(tasks, signals.normalized) : Set.of();
        List<ScoredTask> scored = new ArrayList<>(tasks.size());
        for (int i = 0; i < tasks.size(); i++) {
            TaskSummary task = tasks.get(i);
            double score = scoreTask(task, name.apply(task.assigneeId()), askerId, time, signals, askedSprints);
            scored.add(new ScoredTask(task, i, score, isDone(task)));
        }
        scored.sort(Comparator.comparingDouble(ScoredTask::score).reversed()
                .thenComparingInt(st -> st.done() ? 1 : 0)
                .thenComparingInt(ScoredTask::index));
        List<TaskSummary> ordered = new ArrayList<>(tasks.size());
        for (ScoredTask st : scored) {
            ordered.add(st.task());
        }
        return ordered;
    }

    /** The sprints that the question names, or the active ones when it names none. */
    private static Set<UUID> askedSprints(List<TaskSummary> tasks, String question) {
        Set<UUID> named = new HashSet<>();
        Set<UUID> active = new HashSet<>();
        Set<UUID> seen = new HashSet<>();
        for (TaskSummary task : tasks) {
            TaskSprint sprint = sprintOf(task);
            if (sprint == null || !seen.add(sprint.id())) {
                continue;
            }
            if (ACTIVE_SPRINT.equals(sprint.status())) {
                active.add(sprint.id());
            }
            if (containsWords(question, QuerySignals.normalize(sprint.name()))) {
                named.add(sprint.id());
            }
        }
        return named.isEmpty() ? active : named;
    }

    private static boolean containsWords(String text, String words) {
        for (int at = words.isEmpty() ? -1 : text.indexOf(words); at >= 0; at = text.indexOf(words, at + 1)) {
            int end = at + words.length();
            if ((at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1)))
                    && (end == text.length() || !Character.isLetterOrDigit(text.charAt(end)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasKey(TaskSummary task, Set<Integer> numbers) {
        if (numbers.isEmpty() || task.planning() == null || task.planning().taskKey() == null) {
            return false;
        }
        Matcher key = TASK_KEY.matcher(task.planning().taskKey());
        return key.matches() && numbers.contains(Integer.valueOf(key.group(1)));
    }

    private static double scoreTask(TaskSummary task, String assigneeName, UUID askerId, ReaderTime time,
            QuerySignals signals, Set<UUID> askedSprints) {
        double score = 0.0;
        boolean finished = isDone(task);
        if (hasKey(task, signals.taskNumbers)) {
            score += SCORE_KEY;
        }
        if (sprintOf(task) != null && askedSprints.contains(sprintOf(task).id())) {
            score += SCORE_SPRINT;
        }
        if (signals.asksDoneThisWeek && isDoneThisWeek(task, time)) {
            score += SCORE_DONE_THIS_WEEK;
        }
        if (signals.asksSelf && askerId != null && askerId.equals(task.assigneeId())) {
            score += SCORE_SELF;
        }
        if (signals.asksOverdue && isOverdue(task, time)) {
            score += SCORE_OVERDUE;
        }
        if (signals.asksDueSoon && !finished && isDueSoon(task, time)) {
            score += SCORE_DUE_SOON;
        }
        if (signals.asksUnassigned && !finished && task.assigneeId() == null) {
            score += SCORE_UNASSIGNED;
        }
        if (signals.asksPriority && !finished) {
            score += task.priority() == TaskPriority.URGENT ? SCORE_PRIORITY
                    : task.priority() == TaskPriority.HIGH ? SCORE_PRIORITY / 2 : 0;
        }
        if (signals.asksBlocked && !finished && task.blocked()) {
            score += SCORE_BLOCKED;
        }
        if (!signals.targetStatuses.isEmpty() && signals.targetStatuses.contains(statusOf(task))) {
            score += SCORE_STATUS;
        }
        if (!signals.queryTokens.isEmpty()) {
            Set<String> matched = new HashSet<>();
            collectMatchingTokens(task.title(), signals.queryTokens, matched);
            collectMatchingTokens(assigneeName, signals.queryTokens, matched);
            if (!matched.isEmpty()) {
                score += Math.min(SCORE_LEXICAL_CAP, matched.size() * SCORE_LEXICAL_PER_TOKEN);
            }
        }
        return score;
    }

    private static void collectMatchingTokens(String text, Set<String> queryTokens, Set<String> matched) {
        if (text == null || text.isEmpty() || matched.size() * SCORE_LEXICAL_PER_TOKEN >= SCORE_LEXICAL_CAP) {
            return;
        }
        String nfc = Normalizer.normalize(PromptDefense.stripInvisibleAndControl(text), Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT);
        Matcher matcher = WORD_TOKEN.matcher(nfc);
        while (matcher.find()) {
            String token = matcher.group();
            if (token.length() >= 2 && queryTokens.contains(token)) {
                matched.add(token);
                if (matched.size() * SCORE_LEXICAL_PER_TOKEN >= SCORE_LEXICAL_CAP) {
                    return;
                }
            }
        }
    }

    private TaskEntry entry(String id, TaskSummary task, Function<UUID, String> name, ReaderTime time) {
        TaskPlanning planning = task.planning();
        TaskSprint sprint = sprintOf(task);
        return new TaskEntry(id, planning == null ? null : planning.taskKey(),
                protectSingleLine(task.title(), limits.getMaxTitleChars(), "(untitled)"),
                statusOf(task), name.apply(task.assigneeId()),
                text(dueDate(task, time)),
                isOverdue(task, time) ? Boolean.TRUE : null,
                task.priority() == null || task.priority() == TaskPriority.MEDIUM ? null : task.priority().name(),
                task.blocked() && !isDone(task) ? Boolean.TRUE : null,
                sprint == null ? null : sprintName(sprint),
                planning == null ? null : planning.storyPoints(),
                isDone(task) && planning != null && planning.completedAt() != null
                        ? time.dateOf(planning.completedAt()).toString() : null);
    }

    private static String protectSingleLine(String raw, int maxChars, String whenBlank) {
        // Protect before collapsing newlines so line-start headers (e.g. "\nSYSTEM:") are escaped,
        // then re-escape after collapsing whitespace so newline-split delimiters/tags cannot reassemble.
        return PromptDefense.escapeDelimitersAndRoleTags(
                oneLine(PromptDefense.protectSnapshotValue(raw), maxChars, whenBlank));
    }

    static String partialWarning(int notListed, int total) {
        if (notListed <= 0) {
            return null;
        }
        return "PARTIAL_SNAPSHOT: " + notListed + " of " + total
                + " tasks are omitted from 'tasks'. Use 'summary' for exact totals; "
                + "do not assume an omitted task does not exist.";
    }

    private static String summarizeSummary(ReaderTime time, int totalTasks, int tasksListed, Totals totals,
            List<AssigneeLoad> assignees) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("[S0] today=").append(time.today())
                .append(", timeZone=").append(time.zone().getId())
                .append(", totalTasks=").append(totalTasks)
                .append(", tasksListed=").append(tasksListed)
                .append(", tasksNotListed=").append(totalTasks - tasksListed)
                .append(", notDone=").append(totals.notDone)
                .append(", done=").append(totals.done)
                .append(", unassignedNotDone=").append(totals.unassignedNotDone)
                .append(", overdueNotDone=").append(totals.overdueNotDone)
                .append(", dueWithin7DaysNotDone=").append(totals.dueSoonNotDone)
                .append(", urgentNotDone=").append(totals.urgentNotDone)
                .append(", highPriorityNotDone=").append(totals.highNotDone)
                .append(", blockedNotDone=").append(totals.blockedNotDone)
                .append(totals.planningKnown ? ", doneThisWeek=" + totals.doneThisWeek : "")
                .append(", byStatus=").append(totals.byStatus);
        // Before the people: this text is cut at the end when it is too long for the second check.
        if (!totals.sprints.isEmpty()) {
            sb.append(", sprints=[").append(totals.sprints.stream().map(sprint -> sprint.name()
                    + "(status=" + sprint.status()
                    + (sprint.start() == null ? "" : ",start=" + sprint.start())
                    + (sprint.end() == null ? "" : ",end=" + sprint.end())
                    + ",notDone=" + sprint.notDone() + ",done=" + sprint.done()
                    + ",pointsNotDone=" + sprint.pointsNotDone() + ",pointsDone=" + sprint.pointsDone() + ")")
                    .collect(Collectors.joining(", "))).append(']');
        }
        if (!assignees.isEmpty()) {
            sb.append(", assignees=[");
            for (int i = 0; i < assignees.size(); i++) {
                AssigneeLoad a = assignees.get(i);
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(a.name()).append('(');
                if (a.asker()) {
                    sb.append("asker,");
                }
                sb.append("notDone=").append(a.notDone())
                        .append(",done=").append(a.done())
                        .append(",overdue=").append(a.overdue())
                        .append(",pointsNotDone=").append(a.pointsNotDone()).append(')');
            }
            sb.append(']');
        }
        int other = totals.allAssignees.size() - assignees.size();
        if (other > 0) {
            sb.append(", otherAssignees=").append(other);
        }
        return sb.toString();
    }

    private static String summarizeTask(TaskEntry entry) {
        return "[" + entry.id() + "] " + (entry.key() == null ? "" : entry.key() + " ") + entry.title()
                + " (status=" + entry.status()
                + ", assignee=" + (entry.assignee() == null ? "unassigned" : entry.assignee())
                + ", due=" + (entry.due() == null ? "none" : entry.due())
                + (entry.overdue() == null ? "" : ", overdue=true")
                + ", priority=" + (entry.priority() == null ? "MEDIUM" : entry.priority())
                + (entry.blocked() == null ? "" : ", blocked=true")
                + (entry.sprint() == null ? "" : ", sprint=" + entry.sprint())
                + (entry.points() == null ? "" : ", points=" + entry.points())
                + (entry.doneOn() == null ? "" : ", doneOn=" + entry.doneOn()) + ")";
    }

    static String oneLine(String value, int maxChars, String whenBlank) {
        String cleaned = value == null ? ""
                : WHITESPACE_RUN.matcher(CONTROL.matcher(value).replaceAll(" ")).replaceAll(" ").strip();
        if (cleaned.isEmpty()) {
            return whenBlank;
        }
        if (maxChars <= 0) {
            return "";
        }
        if (cleaned.length() <= maxChars) {
            return cleaned;
        }
        if (maxChars == 1) {
            return AiTextSanitizer.truncate(cleaned, 1);
        }
        return AiTextSanitizer.truncate(cleaned, maxChars - 1).strip() + "\u2026";
    }

    private static String statusOf(TaskSummary task) {
        return task.status() == null ? "UNKNOWN" : task.status();
    }

    private static boolean isDone(TaskSummary task) {
        return DONE.equals(task.status());
    }

    private static Instant dueAt(TaskSummary task) {
        return task.planning() == null ? null : task.planning().dueAt();
    }

    private static LocalDate dueDate(TaskSummary task, ReaderTime time) {
        return dueAt(task) == null ? task.dueDate() : time.dateOf(dueAt(task));
    }

    /** The board's rule: the due time has passed. Only a task whose due time is not known is compared by day. */
    private static boolean isOverdue(TaskSummary task, ReaderTime time) {
        if (isDone(task)) {
            return false;
        }
        return dueAt(task) != null ? dueAt(task).isBefore(time.now())
                : task.dueDate() != null && task.dueDate().isBefore(time.today());
    }

    private static boolean isDueSoon(TaskSummary task, ReaderTime time) {
        LocalDate due = dueDate(task, time);
        return due != null && !isOverdue(task, time) && !due.isBefore(time.today())
                && !due.isAfter(time.today().plusDays(DUE_SOON_DAYS));
    }

    private static boolean isDoneThisWeek(TaskSummary task, ReaderTime time) {
        return isDone(task) && task.planning() != null && task.planning().completedAt() != null
                && time.isThisWeek(task.planning().completedAt());
    }

    private static int digits(int n) {
        int v = Math.max(0, n);
        if (v < 10) {
            return 1;
        }
        if (v < 100) {
            return 2;
        }
        if (v < 1_000) {
            return 3;
        }
        if (v < 10_000) {
            return 4;
        }
        return Integer.toString(v).length();
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Project snapshot is not serializable", e);
        }
    }

    private record Totals(Map<String, Integer> byStatus, int notDone, int done, int unassignedNotDone,
            int overdueNotDone, int dueSoonNotDone, int urgentNotDone, int highNotDone, int blockedNotDone,
            boolean planningKnown, int doneThisWeek, List<SprintLoad> sprints, int sprintCount,
            List<AssigneeLoad> allAssignees) {
    }

    private record ScoredTask(TaskSummary task, int index, double score, boolean done) {
    }

    private static final class BudgetModel {

        private final int bareNoWarningLen;
        private final int totalTasks;
        private final int totalAssignees;
        private final int baseNotListedDigits;
        private final int baseOtherAssigneesDigits;
        private final int[] assigneePrefix;

        BudgetModel(int bareNoWarningLen, int totalTasks, int totalAssignees, int[] assigneePrefix) {
            this.bareNoWarningLen = bareNoWarningLen;
            this.totalTasks = totalTasks;
            this.totalAssignees = totalAssignees;
            this.baseNotListedDigits = digits(totalTasks);
            this.baseOtherAssigneesDigits = digits(totalAssignees);
            this.assigneePrefix = assigneePrefix;
        }

        int length(int listed, int taskChars, int people, boolean includeWarning) {
            int notListed = totalTasks - listed;
            int otherAssignees = totalAssignees - people;
            int len = bareNoWarningLen
                    + (digits(listed) - 1)
                    + (digits(notListed) - baseNotListedDigits)
                    + (digits(otherAssignees) - baseOtherAssigneesDigits)
                    + assigneePrefix[people]
                    + taskChars;
            if (includeWarning && notListed > 0) {
                len += WARNING_KEY_OVERHEAD + partialWarning(notListed, totalTasks).length();
            }
            return len;
        }
    }

    private record QuerySignals(boolean asksSelf, boolean asksOverdue, boolean asksDueSoon, boolean asksUnassigned,
            boolean asksPriority, boolean asksBlocked, boolean asksSprint, boolean asksDoneThisWeek,
            Set<Integer> taskNumbers, Set<String> targetStatuses, Set<String> queryTokens, String normalized) {

        static String normalize(String text) {
            return text == null ? "" : WHITESPACE_RUN.matcher(
                    Normalizer.normalize(PromptDefense.stripInvisibleAndControl(text), Normalizer.Form.NFC)
                            .toLowerCase(Locale.ROOT))
                    .replaceAll(" ").strip();
        }

        static QuerySignals parse(String question) {
            if (question == null || question.isBlank()) {
                return null;
            }
            String normalized = normalize(question);
            if (normalized.isEmpty()) {
                return null;
            }
            boolean self = ASKS_SELF.matcher(normalized).find();
            boolean overdue = ASKS_OVERDUE.matcher(normalized).find();
            boolean dueSoon = ASKS_DUE_SOON.matcher(normalized).find();
            boolean unassigned = ASKS_UNASSIGNED.matcher(normalized).find();
            boolean priority = ASKS_PRIORITY.matcher(normalized).find();
            boolean blocked = ASKS_BLOCKED.matcher(normalized).find();
            boolean sprint = ASKS_SPRINT.matcher(normalized).find();
            boolean doneThisWeek = ASKS_THIS_WEEK.matcher(normalized).find()
                    && ASKS_FINISHED.matcher(normalized).find();
            Set<Integer> taskNumbers = new HashSet<>();
            Matcher key = TASK_KEY.matcher(normalized);
            while (key.find()) {
                taskNumbers.add(Integer.valueOf(key.group(1)));
            }
            Set<String> statuses = new HashSet<>();
            if (STATUS_TODO.matcher(normalized).find()) {
                statuses.add(ColumnStatusCategory.TODO.name());
            }
            if (STATUS_IN_PROGRESS.matcher(normalized).find()) {
                statuses.add(ColumnStatusCategory.IN_PROGRESS.name());
            }
            if (STATUS_IN_REVIEW.matcher(normalized).find()) {
                statuses.add(ColumnStatusCategory.IN_REVIEW.name());
            }
            if (STATUS_DONE.matcher(normalized).find()) {
                statuses.add(ColumnStatusCategory.DONE.name());
            }
            Set<String> tokens = new HashSet<>();
            Matcher matcher = WORD_TOKEN.matcher(normalized);
            while (matcher.find()) {
                String token = matcher.group();
                if (token.length() >= 2 && !QUERY_STOPWORDS.contains(token)) {
                    tokens.add(token);
                }
            }
            if (!self && !overdue && !dueSoon && !unassigned && !priority && !blocked && !sprint
                    && !doneThisWeek && taskNumbers.isEmpty() && statuses.isEmpty() && tokens.isEmpty()) {
                return null;
            }
            return new QuerySignals(self, overdue, dueSoon, unassigned, priority, blocked, sprint, doneThisWeek,
                    taskNumbers, statuses, tokens, normalized);
        }
    }
}
