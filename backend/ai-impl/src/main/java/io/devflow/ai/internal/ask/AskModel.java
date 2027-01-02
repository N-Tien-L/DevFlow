package io.devflow.ai.internal.ask;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectExplanation;
import io.devflow.ai.api.ProjectFilter;
import io.devflow.ai.internal.ask.Interpretation.Why;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.board.api.ProjectFacts;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** The two model calls. Neither can state a fact: one fills a filter that code checks, one words given figures. */
@Component
class AskModel {
    private static final int MAX_EXPLANATION_CHARS = 900;
    private static final Pattern TASK_KEY = Pattern.compile("\\bT-\\d{1,9}\\b");
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final Pattern ISO_DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    /** What the model is told instead of a value that is project data. */
    private static final String SET = "SET";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AiChatGateway gateway;
    private final AiProperties properties;

    AskModel(AiChatGateway gateway, AiProperties properties) {
        this.gateway = gateway;
        this.properties = properties;
    }

    /**
     * One call. The model gets the question and, for a follow-up, which conditions the previous answer had: nothing
     * else about the project.
     */
    Interpretation read(String question, ProjectFilter previous, AskFacts facts) {
        String prompt = AskPrompts.question(PromptDefense.protectTrustedQuestion(question));
        if (previous != null && !previous.equals(ProjectFilter.EMPTY)) {
            prompt = AskPrompts.previous(shape(previous)) + "\n" + prompt;
        }
        AskedFilter asked = gateway.completeEntity(AiFeature.PROJECT_FILTER, AskPrompts.FILTER, prompt, AskedFilter.class,
                properties.getQa().getMaxOutputTokens(), answer -> {
                    if (answer.intent() == null) throw new AiMalformedOutputException("no intent");
                    return answer;
                }).entity();
        return interpret(asked, previous, facts);
    }

    /** Fields with fixed values are given as they are; a person, sprint, label or text only as {@code SET}. */
    private static String shape(ProjectFilter f) {
        return Stream.of(part("person", set(f.assignee())), part("status", f.status()), part("priority", f.priority()),
                        part("due", f.due()), part("sprint", set(f.sprint())), part("code", f.code()),
                        part("blocked", f.blocked() == null ? null : "true"),
                        part("completedLast7Days", f.completed() == null ? null : "true"),
                        part("label", set(f.label())), part("text", set(f.text())))
                .filter(Objects::nonNull).collect(Collectors.joining(", "));
    }

    private static String set(String value) {
        return value == null ? null : SET;
    }

    private static String part(String name, String value) {
        return value == null ? null : name + "=" + value;
    }

    private static Interpretation interpret(AskedFilter answer, ProjectFilter previous, AskFacts facts) {
        AskedFilter asked = plain(answer);
        ProjectFilter before = Boolean.TRUE.equals(answer.followUp()) ? previous : null;
        if (before != null) asked = withoutEcho(asked);
        try {
            return switch (asked.intent()) {
                // Neither answer can be narrowed, so a condition would be lost without a word.
                case "CHANGES" -> asked.equals(only("CHANGES", null)) ? new Interpretation.Changes()
                        : unknown(Why.CONTRADICTORY);
                case "SPRINT_OUTLOOK" -> outlook(asked, facts);
                case "LIST" -> resolve(asked, before, facts);
                default -> unknown(Why.OFF_TOPIC);
            };
        } catch (AiMalformedOutputException outsideTheList) {
            return unknown(Why.UNKNOWN_VALUE);
        }
    }

    private static Interpretation unknown(Why why) {
        return new Interpretation.Unknown("", why);
    }

    /** The model may repeat the placeholder it was given. It names nothing, so the condition stays as it was. */
    private static AskedFilter withoutEcho(AskedFilter f) {
        return new AskedFilter(f.intent(), echo(f.person()), f.status(), f.priority(), f.due(), echo(f.sprint()),
                f.code(), f.blocked(), f.completedLast7Days(), echo(f.label()), echo(f.text()));
    }

    private static String echo(String value) {
        return SET.equals(value) ? null : value;
    }

    private static AskedFilter only(String intent, String sprint) {
        return new AskedFilter(intent, null, null, null, null, sprint, null, null, null, null, null);
    }

    /** The model writes an unused field as null, as an empty text or as false. */
    private static AskedFilter plain(AskedFilter f) {
        return new AskedFilter(f.intent(), blank(f.person()), blank(f.status()), blank(f.priority()), blank(f.due()),
                blank(f.sprint()), blank(f.code()), Boolean.TRUE.equals(f.blocked()) ? true : null,
                Boolean.TRUE.equals(f.completedLast7Days()) ? true : null, blank(f.label()), blank(f.text()));
    }

    /** Figures exist only for a whole active sprint, so a question about anything else is not understood. */
    static Interpretation outlook(AskedFilter asked, AskFacts facts) {
        String sprint = blank(asked.sprint());
        if (!asked.equals(only("SPRINT_OUTLOOK", sprint))) return unknown(Why.CONTRADICTORY);
        if (sprint == null || sprint.equalsIgnoreCase("current")) return new Interpretation.Judgement(List.of());
        List<ProjectFacts.Sprint> named = sprints(sprint, facts);
        return named.isEmpty() || !named.stream().allMatch(found -> "ACTIVE".equals(found.status()))
                ? unknown(Why.UNKNOWN_VALUE)
                : new Interpretation.Judgement(named.stream().map(ProjectFacts.Sprint::id).toList());
    }

    /**
     * Every name is looked up here. One that does not exist is said to be missing and never dropped.
     *
     * @param previous for a follow-up, the conditions that are kept unless the question replaces them
     */
    static Interpretation resolve(AskedFilter asked, ProjectFilter previous, AskFacts facts) {
        String person = blank(asked.person());
        String sprint = blank(asked.sprint());
        String sprintId = null;
        if (sprint != null) {
            List<ProjectFacts.Sprint> named = sprints(sprint, facts);
            if (sprint.equalsIgnoreCase("none")) {
                sprintId = "none";
            } else if (named.size() == 1) {
                sprintId = named.getFirst().id().toString();
            } else if (named.isEmpty() && sprint.equalsIgnoreCase("current")) {
                return new Interpretation.Missing(ProjectAnswer.Missing.SPRINT);
            } else if (named.isEmpty() || person != null) {
                return unknown(Why.UNKNOWN_VALUE);
            } else {
                return new Interpretation.Choose(named.stream().map(found -> new ProjectAnswer.Option(
                        FilterEngine.sprintName(found, facts),
                        merged(filter(asked, found.id().toString()), previous))).toList());
            }
        }
        ProjectFilter filter = filter(asked, sprintId);
        // A finished task is never due, so the list would always be empty.
        if (("DONE".equals(filter.status()) || filter.completed() != null) && filter.due() != null
                && !"NONE".equals(filter.due())) {
            return unknown(Why.CONTRADICTORY);
        }
        if (person == null) {
            // Nothing that the fields can express.
            return filter.equals(ProjectFilter.EMPTY) ? unknown(Why.OFF_TOPIC) : filtered(filter, previous);
        }
        if (person.equalsIgnoreCase("none")) return filtered(assigned(filter, "none", previous), previous);
        if (person.equalsIgnoreCase("me")) {
            return filtered(assigned(filter, facts.caller().toString(), previous), previous);
        }
        List<UUID> people = people(person, facts);
        return switch (people.size()) {
            case 0 -> new Interpretation.Missing(ProjectAnswer.Missing.PERSON);
            case 1 -> filtered(assigned(filter, people.getFirst().toString(), previous), previous);
            default -> new Interpretation.Choose(people.stream().map(id -> new ProjectAnswer.Option(
                    facts.names().get(id), merged(assigned(filter, id.toString(), previous), previous))).toList());
        };
    }

    /** A follow-up is merged as in the rules. */
    private static ProjectFilter merged(ProjectFilter filter, ProjectFilter previous) {
        return previous == null ? filter : QuestionRules.complete(new LinkedHashMap<>(FilterFields.of(filter)), previous);
    }

    private static Interpretation filtered(ProjectFilter asked, ProjectFilter previous) {
        ProjectFilter filter = merged(asked, previous);
        return new Interpretation.Filtered(filter,
                previous == null ? List.of() : QuestionRules.changed(previous, filter));
    }

    private static ProjectFilter filter(AskedFilter asked, String sprintId) {
        return new ProjectFilter(null, one(asked.status(), "OPEN", "TODO", "IN_PROGRESS", "IN_REVIEW", "DONE"),
                one(asked.priority(), "URGENT", "HIGH_UP", "MEDIUM", "LOW"),
                one(asked.due(), "OVERDUE", "TODAY", "SOON", "THIS_WEEK", "NONE"), sprintId,
                one(asked.code(), "CI_FAILED", "PR_OPEN"), Boolean.TRUE.equals(asked.blocked()) ? "YES" : null,
                Boolean.TRUE.equals(asked.completedLast7Days()) ? "LAST_7_DAYS" : null,
                cut(asked.label(), 50), cut(asked.text(), 100));
    }

    /**
     * @return the explanation, with the keys of the tasks the model was given
     * @throws AiMalformedOutputException when it names a task or a number that it was not given
     */
    ProjectExplanation explain(ProjectAnswer.Figures figures, String language, ZoneId zone) {
        Set<String> given = figures.atRisk().stream()
                .flatMap(task -> Stream.concat(Stream.of(task.key()), task.blockedBy().stream()))
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        String data = json(new Data(protect(figures.sprintName()), figures.unit(), figures.total(), figures.done(),
                figures.total() - figures.done(),
                figures.total() == 0 ? 0 : Math.round(100f * figures.done() / figures.total()),
                figures.doneLast7Days(), figures.daysLeft(),
                figures.atRisk().stream().map(task -> new DataTask(task.key(), protect(task.title()), task.status(),
                        task.assignees().stream().map(AskModel::protect).toList(),
                        task.dueAt() == null ? null : LocalDate.ofInstant(task.dueAt(), zone).toString(), task.overdue(),
                        task.points(), task.ciStatus(), task.prStatus(), task.blockedBy())).toList()));
        // The digits of a key or a date are not a figure: a due date in December would otherwise allow "12 tasks".
        NUMBER.matcher(ISO_DATE.matcher(TASK_KEY.matcher(data).replaceAll(" ")).replaceAll(" ")).results()
                .forEach(number -> given.add(number.group()));
        Pattern dates = dates(figures.atRisk().stream().filter(task -> task.dueAt() != null)
                .map(task -> LocalDate.ofInstant(task.dueAt(), zone)).distinct().toList());
        String text = gateway.completeEntity(AiFeature.PROJECT_EXPLANATION,
                AskPrompts.EXPLAIN.formatted("vi".equals(language) ? "Vietnamese" : "English"), AskPrompts.data(data),
                Explained.class, properties.getQa().getMaxOutputTokens(), answer -> checked(answer, given, dates))
                .entity().text();
        return new ProjectExplanation(text,
                figures.atRisk().stream().map(ProjectAnswer.Task::key).filter(Objects::nonNull).toList());
    }

    /** The ways a model writes one of these days, in Vietnamese and English. */
    private static Pattern dates(List<LocalDate> days) {
        if (days.isEmpty()) return null;
        return Pattern.compile(days.stream().map(day -> {
            String d = "0?" + day.getDayOfMonth();
            String m = "0?" + day.getMonthValue();
            String year = Integer.toString(day.getYear());
            String name = day.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
            String month = "(?:" + name + "|" + name.substring(0, 3) + "\\.?)";
            String th = "(?:st|nd|rd|th)?";
            return String.join("|", day.toString(),
                    d + "[/-]" + m + "(?:[/-]" + year + ")?",
                    "ngày " + d + "(?: tháng " + m + "(?: năm " + year + ")?)?",
                    d + " tháng " + m + "(?: năm " + year + ")?",
                    month + " " + d + th + "(?:,? " + year + ")?",
                    d + th + " " + month + "(?:,? " + year + ")?");
        }).collect(Collectors.joining("|", "(?<![\\d/-])(?:", ")(?![\\d/]|-\\d)")),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static Explained checked(Explained answer, Set<String> given) {
        return checked(answer, given, null);
    }

    /**
     * @param given the task keys and the numbers of the data
     * @param dates the due dates of the data, which may be repeated
     */
    static Explained checked(Explained answer, Set<String> given, Pattern dates) {
        String text = answer.text() == null ? "" : PromptDefense.stripEchoedDatamarkers(
                PromptDefense.stripInvisibleAndControl(answer.text())).strip();
        if (text.isEmpty() || text.length() > MAX_EXPLANATION_CHARS) {
            throw new AiMalformedOutputException("explanation length");
        }
        if (!given.containsAll(TASK_KEY.matcher(text).results().map(key -> key.group()).toList())) {
            throw new AiMalformedOutputException("unknown task key");
        }
        String figures = TASK_KEY.matcher(text).replaceAll(" ");
        if (dates != null) figures = dates.matcher(figures).replaceAll(" ");
        if (!NUMBER.matcher(figures).results()
                .allMatch(number -> given.contains(number.group()))) {
            throw new AiMalformedOutputException("unknown number");
        }
        return new Explained(text);
    }

    /**
     * Tasks of a person are the open ones unless the question says otherwise, as in the rules. A follow-up keeps the
     * status it had instead, except for tasks nobody has.
     */
    private static ProjectFilter assigned(ProjectFilter f, String assignee, ProjectFilter previous) {
        boolean open = previous == null || FilterEngine.NOBODY.equals(assignee);
        String status = open && f.status() == null && f.completed() == null ? "OPEN" : f.status();
        return new ProjectFilter(assignee, status, f.priority(), f.due(), f.sprint(), f.code(), f.blocked(),
                f.completed(), f.label(), f.text());
    }

    /** The full name wins over a part of it, so that "Minh Anh" is not also "Anh". */
    private static List<UUID> people(String person, AskFacts facts) {
        String wanted = Folding.fold(person);
        if (wanted.isEmpty()) return List.of();
        List<UUID> full = named(facts, name -> name.equals(wanted));
        return full.isEmpty() ? named(facts, name -> (" " + name + " ").contains(" " + wanted + " ")) : full;
    }

    private static List<UUID> named(AskFacts facts, java.util.function.Predicate<String> matches) {
        return facts.names().entrySet().stream().filter(entry -> matches.test(Folding.fold(entry.getValue())))
                .map(java.util.Map.Entry::getKey).sorted().toList();
    }

    /** "4" also finds "Sprint 4". */
    private static List<ProjectFacts.Sprint> sprints(String name, AskFacts facts) {
        String wanted = Folding.fold(name);
        return FilterEngine.sprints(facts).stream()
                .filter(sprint -> name.equalsIgnoreCase("current") ? "ACTIVE".equals(sprint.status())
                        : !wanted.isEmpty() && Set.of(wanted, "sprint " + wanted).contains(Folding.fold(sprint.name())))
                .toList();
    }

    /** A value outside the list would be a condition that code does not know. */
    private static String one(String value, String... allowed) {
        String wanted = blank(value);
        if (wanted == null) return null;
        String upper = wanted.toUpperCase(Locale.ROOT);
        if (!List.of(allowed).contains(upper)) throw new AiMalformedOutputException("unknown value");
        return upper;
    }

    private static String blank(String value) {
        return value == null || value.isBlank() || value.equalsIgnoreCase("null") ? null : value.strip();
    }

    private static String cut(String value, int max) {
        String text = blank(value);
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    private static String protect(String text) {
        return PromptDefense.protectSnapshotValue(text);
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    record Explained(String text) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record Data(String sprint, String unit, int total, int done, int left, int percentDone,
            int doneInLast7Days,
            Integer daysLeft, List<DataTask> tasksAtRisk) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record DataTask(String key, String title, String status, List<String> assignees, String due,
            boolean overdue, Integer points, String ci, String pullRequest, List<String> blockedBy) {
    }
}
