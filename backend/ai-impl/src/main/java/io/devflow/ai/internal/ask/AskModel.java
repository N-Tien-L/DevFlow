package io.devflow.ai.internal.ask;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectExplanation;
import io.devflow.ai.api.ProjectFilter;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.board.api.ProjectFacts;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** The two model calls. Neither can state a fact: one fills a filter that code checks, one words given figures. */
@Component
class AskModel {
    private static final int MAX_EXPLANATION_CHARS = 900;
    private static final Pattern TASK_KEY = Pattern.compile("\\bT-\\d{1,9}\\b");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AiChatGateway gateway;
    private final AiProperties properties;

    AskModel(AiChatGateway gateway, AiProperties properties) {
        this.gateway = gateway;
        this.properties = properties;
    }

    /** One call. The model gets the question and nothing about the project. */
    Interpretation read(String question, AskFacts facts) {
        AskedFilter asked = gateway.completeEntity(AiFeature.PROJECT_FILTER, AskPrompts.FILTER,
                AskPrompts.question(PromptDefense.protectTrustedQuestion(question)), AskedFilter.class,
                properties.getQa().getMaxOutputTokens(), answer -> {
                    if (answer.intent() == null) throw new AiMalformedOutputException("no intent");
                    return answer;
                }).entity();
        return interpret(asked, facts);
    }

    private static Interpretation interpret(AskedFilter answer, AskFacts facts) {
        AskedFilter asked = plain(answer);
        return switch (asked.intent()) {
            // Neither answer can be narrowed, so a condition would be lost without a word.
            case "CHANGES" -> asked.equals(only("CHANGES", null)) ? new Interpretation.Changes()
                    : new Interpretation.Unknown("");
            case "SPRINT_OUTLOOK" -> outlook(asked, facts);
            case "LIST" -> resolve(asked, facts);
            default -> new Interpretation.Unknown("");
        };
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
        if (!asked.equals(only("SPRINT_OUTLOOK", sprint))) return new Interpretation.Unknown("");
        if (sprint == null || sprint.equalsIgnoreCase("current")) return new Interpretation.Judgement(List.of());
        List<ProjectFacts.Sprint> named = sprints(sprint, facts);
        return named.isEmpty() || !named.stream().allMatch(found -> "ACTIVE".equals(found.status()))
                ? new Interpretation.Unknown("")
                : new Interpretation.Judgement(named.stream().map(ProjectFacts.Sprint::id).toList());
    }

    /** Every name is looked up here. One that does not exist is said to be missing and never dropped. */
    static Interpretation resolve(AskedFilter asked, AskFacts facts) {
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
                return new Interpretation.Unknown("");
            } else {
                return new Interpretation.Choose(named.stream().map(found -> new ProjectAnswer.Option(
                        FilterEngine.sprintName(found, facts), filter(asked, found.id().toString()))).toList());
            }
        }
        ProjectFilter filter = filter(asked, sprintId);
        // A finished task is never due, so the list would always be empty.
        if (("DONE".equals(filter.status()) || filter.completed() != null) && filter.due() != null
                && !"NONE".equals(filter.due())) {
            return new Interpretation.Unknown("");
        }
        if (person == null) {
            return filter.equals(ProjectFilter.EMPTY) ? new Interpretation.Unknown("")
                    : new Interpretation.Filtered(filter, List.of());
        }
        if (person.equalsIgnoreCase("none")) return filtered(filter, "none");
        if (person.equalsIgnoreCase("me")) return filtered(filter, facts.caller().toString());
        List<UUID> people = people(person, facts);
        return switch (people.size()) {
            case 0 -> new Interpretation.Missing(ProjectAnswer.Missing.PERSON);
            case 1 -> filtered(filter, people.getFirst().toString());
            default -> new Interpretation.Choose(people.stream().map(id -> new ProjectAnswer.Option(
                    facts.names().get(id), with(filter, id.toString()))).toList());
        };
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
     * @throws AiMalformedOutputException when it names a task that it was not given
     */
    ProjectExplanation explain(ProjectAnswer.Figures figures, String language, ZoneId zone) {
        Set<String> given = figures.atRisk().stream()
                .flatMap(task -> java.util.stream.Stream.concat(java.util.stream.Stream.of(task.key()),
                        task.blockedBy().stream()))
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        String data = json(new Data(protect(figures.sprintName()), figures.unit(), figures.total(), figures.done(),
                figures.total() - figures.done(), figures.doneLast7Days(), figures.daysLeft(),
                figures.atRisk().stream().map(task -> new DataTask(task.key(), protect(task.title()), task.status(),
                        task.assignees().stream().map(AskModel::protect).toList(),
                        task.dueAt() == null ? null : LocalDate.ofInstant(task.dueAt(), zone).toString(), task.overdue(),
                        task.points(), task.ciStatus(), task.prStatus(), task.blockedBy())).toList()));
        String text = gateway.completeEntity(AiFeature.PROJECT_EXPLANATION,
                AskPrompts.EXPLAIN.formatted("vi".equals(language) ? "Vietnamese" : "English"), AskPrompts.data(data),
                Explained.class, properties.getQa().getMaxOutputTokens(), answer -> checked(answer, given))
                .entity().text();
        return new ProjectExplanation(text,
                figures.atRisk().stream().map(ProjectAnswer.Task::key).filter(Objects::nonNull).toList());
    }

    static Explained checked(Explained answer, Set<String> given) {
        String text = answer.text() == null ? "" : PromptDefense.stripEchoedDatamarkers(
                PromptDefense.stripInvisibleAndControl(answer.text())).strip();
        if (text.isEmpty() || text.length() > MAX_EXPLANATION_CHARS) {
            throw new AiMalformedOutputException("explanation length");
        }
        if (!given.containsAll(TASK_KEY.matcher(text).results().map(key -> key.group()).toList())) {
            throw new AiMalformedOutputException("unknown task key");
        }
        return new Explained(text);
    }

    private static Interpretation filtered(ProjectFilter filter, String assignee) {
        return new Interpretation.Filtered(with(filter, assignee), List.of());
    }

    /** Tasks of a person are the open ones unless the question says otherwise, as in the rules. */
    private static ProjectFilter with(ProjectFilter f, String assignee) {
        String status = f.status() == null && f.completed() == null ? "OPEN" : f.status();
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
    private record Data(String sprint, String unit, int total, int done, int left, int doneInLast7Days,
            Integer daysLeft, List<DataTask> tasksAtRisk) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record DataTask(String key, String title, String status, List<String> assignees, String due,
            boolean overdue, Integer points, String ci, String pullRequest, List<String> blockedBy) {
    }
}
