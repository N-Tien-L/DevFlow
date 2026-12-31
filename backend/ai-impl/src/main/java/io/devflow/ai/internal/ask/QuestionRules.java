package io.devflow.ai.internal.ask;

import static io.devflow.ai.internal.ask.QuestionPatterns.*;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectFilter;
import io.devflow.board.api.ProjectFacts;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Turns a Vietnamese or English question into a filter, without a model. Every word must be used by a rule or be a
 * known filler. Anything else is {@link Interpretation.Unknown}, because a word that is skipped may be the one that
 * changes the meaning ("không", "not").
 */
final class QuestionRules {
    private static final int MAX_NAME_WORDS = 4;
    private static final int MAX_SPRINT_WORDS = 6;
    private static final int MAX_TEXT = 100;
    private static final List<ProjectAnswer.Named> NO_CHOICE = List.of(new ProjectAnswer.Named(null, null, false));

    private final Words words;
    private final AskFacts facts;
    private final PeopleNames names;
    private final Map<String, String> found = new LinkedHashMap<>();
    /** Words of a value that contradicts one already found. */
    private final List<String> conflicts = new ArrayList<>();
    private Set<UUID> people;
    private List<ProjectFacts.Sprint> sprints = List.of();
    private boolean noSprint;
    private String dueText;
    private List<List<Words.Folded>> titles;

    private QuestionRules(Words words, AskFacts facts) {
        this.words = words;
        this.facts = facts;
        this.names = new PeopleNames(facts.names());
    }

    static Interpretation interpret(String question, ProjectFilter previous, AskFacts facts) {
        String text = question.replaceAll("(?i)\\bpull[ -]?requests?\\b", "PR");
        if (new Words(text).has(REVIEWERS)) {
            return new Interpretation.Missing(ProjectAnswer.Missing.REVIEWERS);
        }
        var changes = new QuestionRules(new Words(text), facts);
        if (changes.asks(CHANGES, CHANGES_REST)) {
            return new Interpretation.Changes();
        }
        for (Pattern judgement : List.of(JUDGEMENT, SPRINT_DONE)) {
            var rules = new QuestionRules(new Words(text), facts);
            rules.takeSprint();
            boolean other = rules.sprints.stream().anyMatch(sprint -> !"ACTIVE".equals(sprint.status()));
            boolean named = rules.noSprint || !rules.sprints.isEmpty() || rules.words.has(words("du an|project"));
            if (!other && (judgement == JUDGEMENT || named) && rules.asks(judgement, JUDGEMENT_REST)) {
                return new Interpretation.Judgement(
                        rules.sprints.stream().map(ProjectFacts.Sprint::id).toList());
            }
        }
        return list(text, previous, facts);
    }

    /** Whether the question asks this and nothing else. */
    private boolean asks(Pattern what, Pattern rest) {
        words.take(FOLLOW_UP, Words.TAKEN);
        words.take(START, Words.TAKEN);
        if (words.take(what, Words.TAKEN) == null) {
            return false;
        }
        words.takeAll(rest, Words.TAKEN);
        takeFillers();
        return words.rest().isEmpty();
    }

    private static Interpretation list(String question, ProjectFilter previous, AskFacts facts) {
        Matcher quoted = QUOTED.matcher(question);
        String text = null;
        var words = new Words(question);
        if (quoted.find() && !QUOTED_NAME.matcher(Folding.fold(question.substring(0, quoted.start()))).matches()
                && !Folding.fold(quoted.group(1)).isEmpty()) {
            text = quoted.group(1).strip();
            words = new Words(question.substring(0, quoted.start()), question.substring(quoted.end()));
        }
        return new QuestionRules(words, facts).list(text, previous);
    }

    private Interpretation list(String quoted, ProjectFilter previous) {
        boolean everything = words.has(EVERYTHING);
        boolean wasAssigned = words.has(WAS_ASSIGNED);
        boolean followUp = previous != null && words.take(FOLLOW_UP, Words.TAKEN) != null;
        if (words.take(START, Words.TAKEN) != null && words.has(FOR_ME)) {
            conflicts.add(words.text(words.find(FOR_ME)));
        }
        if (quoted != null) {
            found.put("text", quoted);
            words.take(ABOUT_QUOTED, Words.TAKEN);
        }
        takeLabel();
        takeTitleAbout();
        takeKeys();
        takeNames(false);
        BEFORE_SPRINTS.forEach(this::apply);
        takeSprint();
        takeSlotNames();
        RULES.forEach(this::apply);
        Words.Span caller;
        while ((caller = words.take(THE_CALLER, Words.TAKEN)) != null) {
            mention(Set.of(facts.caller()), words.text(caller));
        }
        if (found.containsKey("code")) {
            words.takeAll(PR, Words.FILLER);
        }
        takeAbout();
        takeFillers();
        resolveTimes(wasAssigned);
        boolean unknownPerson = takeRest();
        if (people != null && found.containsKey("assignee")) {
            conflicts.add(names(people));
        }

        String rest = String.join(" ", conflicts.isEmpty() ? List.of(words.rest()) : conflicts);
        if (unknownPerson && conflicts.isEmpty()) {
            return new Interpretation.Missing(ProjectAnswer.Missing.PERSON);
        }
        boolean nothing = found.isEmpty() && people == null && sprints.isEmpty() && !noSprint;
        if (!rest.isEmpty() || nothing && (followUp || !everything)) {
            return new Interpretation.Unknown(rest);
        }
        if (noSprint) {
            return new Interpretation.Missing(ProjectAnswer.Missing.SPRINT);
        }
        return result(followUp ? previous : null);
    }

    private void takeFillers() {
        words.takeAll(END, Words.TAKEN);
        words.takeAll(facts.boardId() == null ? WORKSPACE : THIS_BOARD, Words.FILLER);
        words.takeAll(FILLERS, Words.FILLER);
    }

    private String names(Set<UUID> ids) {
        return String.join(", ", ids.stream().map(id -> facts.names().getOrDefault(id, "?")).toList());
    }

    private Interpretation result(ProjectFilter previous) {
        List<ProjectAnswer.Option> options = new ArrayList<>();
        for (ProjectAnswer.Named person : choices(people)) {
            for (ProjectAnswer.Named sprint : sprints.isEmpty() ? NO_CHOICE : sprintChoices()) {
                var fields = new LinkedHashMap<>(found);
                if (person.id() != null) {
                    fields.put("assignee", person.id().toString());
                }
                if (sprint.id() != null) {
                    fields.put("sprint", sprint.id().toString());
                }
                var label = new ArrayList<String>();
                if (people != null && people.size() > 1) {
                    label.add(person.name());
                }
                if (sprints.size() > 1) {
                    label.add(sprint.name());
                }
                options.add(new ProjectAnswer.Option(String.join(", ", label), complete(fields, previous)));
            }
        }
        if (options.size() > 1) {
            return new Interpretation.Choose(List.copyOf(options));
        }
        ProjectFilter filter = options.getFirst().filter();
        return new Interpretation.Filtered(filter, previous == null ? List.of() : changed(previous, filter));
    }

    private List<ProjectAnswer.Named> choices(Set<UUID> ids) {
        return ids == null ? NO_CHOICE : ids.stream()
                .map(id -> new ProjectAnswer.Named(id, facts.names().getOrDefault(id, ""), false))
                .sorted(Comparator.comparing((ProjectAnswer.Named person) -> Folding.fold(person.name()))
                        .thenComparing(ProjectAnswer.Named::id))
                .toList();
    }

    private List<ProjectAnswer.Named> sprintChoices() {
        return sprints.stream().map(sprint -> new ProjectAnswer.Named(sprint.id(),
                FilterEngine.sprintName(sprint, facts), false)).toList();
    }

    private static ProjectFilter complete(Map<String, String> fields, ProjectFilter previous) {
        if (previous == null || FilterEngine.NOBODY.equals(fields.get("assignee"))) {
            if (fields.containsKey("assignee") && !fields.containsKey("completed")) {
                fields.putIfAbsent("status", "OPEN");
            }
        }
        if (previous == null) {
            return FilterFields.toFilter(fields);
        }
        Map<String, String> merged = FilterFields.of(previous);
        // Only finished tasks can be recently finished, so the newer of the two conditions replaces the other.
        if (fields.containsKey("completed")) {
            merged.remove("status");
            merged.remove("due");
        } else if (fields.containsKey("status") && !"DONE".equals(fields.get("status"))) {
            merged.remove("completed");
        }
        // A finished task is never due, so here too the newer condition replaces the other.
        if (isDeadline(fields.get("due")) && !fields.containsKey("completed")) {
            merged.remove("completed");
            merged.remove("status", "DONE");
        } else if ("DONE".equals(fields.get("status")) && isDeadline(merged.get("due"))) {
            merged.remove("due");
        }
        merged.putAll(fields);
        return FilterFields.toFilter(merged);
    }

    private static boolean isDeadline(String due) {
        return due != null && !"NONE".equals(due);
    }

    private static List<String> changed(ProjectFilter previous, ProjectFilter filter) {
        Map<String, String> before = FilterFields.of(previous);
        Map<String, String> after = FilterFields.of(filter);
        var fields = new TreeSet<>(before.keySet());
        fields.addAll(after.keySet());
        return fields.stream().filter(field -> !Objects.equals(before.get(field), after.get(field))).toList();
    }

    private void apply(QuestionPatterns.Rule rule) {
        Words.Span span;
        while ((span = words.take(rule.words(), Words.TAKEN)) != null) {
            if (rule.field() != null) {
                String text = words.text(span);
                put(rule.field(), rule.field().startsWith("@") ? text : rule.value(), text);
            }
        }
    }

    private void put(String field, String value, String text) {
        String old = found.putIfAbsent(field, value);
        if (field.equals("due") && old == null) {
            dueText = text;
        }
        if (old == null || old.equals(value) || field.startsWith("@")) {
            return;
        }
        // Of two conditions where one contains the other, the narrower one says both.
        if (field.equals("status") && value.equals("OPEN") && !old.equals("DONE")
                || field.equals("priority") && value.equals("HIGH_UP") && old.equals("URGENT")) {
            return;
        }
        if (field.equals("status") && old.equals("OPEN") && !value.equals("DONE")) {
            found.put(field, value);
            return;
        }
        conflicts.add(text);
    }

    /** "Tuần này" is when a task is due, but for a finished task it is when it was finished. */
    private void resolveTimes(boolean wasAssigned) {
        String week = found.remove(WEEK);
        String past = found.remove(PAST);
        String today = found.remove(TODAY);
        if (wasAssigned) {
            Stream.of(week, past, today).filter(Objects::nonNull).forEach(conflicts::add);
            return;
        }
        boolean done = "DONE".equals(found.get("status"));
        if (past != null || week != null && (done || found.containsKey("completed"))) {
            if (done) {
                found.remove("status");
                found.put("completed", "LAST_7_DAYS");
            } else if (!found.containsKey("completed")) {
                conflicts.add(past);
            }
        } else if (week != null) {
            put("due", "THIS_WEEK", week);
        }
        if (today != null && (done || found.containsKey("completed"))) {
            conflicts.add(today);
        } else if (today != null && !("IN_PROGRESS".equals(found.get("status"))
                && new Words(words.text(0, words.size())).has(QuestionPatterns.WHAT_IS_DONE))) {
            put("due", "TODAY", today);
        }
        if (isDeadline(found.get("due")) && ("DONE".equals(found.get("status")) || found.containsKey("completed"))) {
            conflicts.add(dueText);
        }
    }

    private void takeLabel() {
        List<String> labels = FilterEngine.labels(facts);
        for (int i = 0; i < words.size(); i++) {
            if (!words.free(i) || !LABEL.matcher(words.word(i)).matches()) {
                continue;
            }
            int start = i + 1;
            if (Set.of("la", "as", "with").contains(words.word(start))) {
                start++;
            }
            String best = null;
            int from = i;
            int to = i + 1;
            for (String label : labels) {
                int length = Words.split(label.replace('-', ' ')).size();
                if (length == 0 || best != null && length <= to - from - 1) {
                    continue;
                }
                if (matches(start, label, length)) {
                    best = label;
                    from = i;
                    to = start + length;
                } else if (best == null && matches(i - length, label, length)) {
                    best = label;
                    from = i - length;
                    to = i + 1;
                }
            }
            if (best != null) {
                String text = words.text(from, to);
                words.take(from, to, Words.TAKEN);
                words.takeAll(words("(?:duoc )?(?:gan|mang|co|with|have|the)(?= \\|)"), Words.TAKEN);
                put("label", best, text);
            }
        }
    }

    private boolean matches(int from, String name, int length) {
        return from >= 0 && from + length <= words.size() && free(from, from + length)
                && Folding.fold(words.text(from, from + length)).equals(Folding.fold(name.replace('-', ' ')));
    }

    private boolean free(int from, int to) {
        for (int i = from; i < to; i++) {
            if (!words.free(i)) {
                return false;
            }
        }
        return true;
    }

    private void takeKeys() {
        for (int i = 0; i < words.size(); i++) {
            Matcher key = KEY.matcher(words.word(i));
            if (words.free(i) && key.matches()) {
                String number = key.group(1) == null ? key.group(2) : key.group(1);
                String text = words.text(i, i + 1);
                words.take(i, i + 1, Words.TAKEN);
                put("text", "T-%03d".formatted(Long.parseLong(number)), text);
            }
        }
    }

    /** @param single whether one word is enough; otherwise at least two words of a name must stand together */
    private void takeNames(boolean single) {
        for (int length = names.longest(); length >= (single ? 1 : 2); length--) {
            for (int i = 0; i + length <= words.size(); i++) {
                if (free(i, i + length)) {
                    takeName(i, length);
                }
            }
        }
    }

    private boolean takeName(int from, int length) {
        var typed = new ArrayList<Words.Folded>();
        for (int i = from; i < from + length; i++) {
            typed.add(words.folded(i));
        }
        boolean slot = length > 1 || isPersonSlot(from);
        Set<UUID> who = names.find(typed, slot);
        // Without accents "minh" is also how "mình" is typed.
        if (length == 1 && words.word(from).equals("minh") && !words.accented() && !words.word(from + 1).equals("s")
                && !new Words(words.text(0, words.size())).has(ENGLISH)) {
            who = new TreeSet<>(who);
            who.add(facts.caller());
        }
        if (who.isEmpty()) {
            return false;
        }
        String text = words.text(from, from + length);
        words.take(from, from + length, Words.PERSON);
        mention(who, text);
        return true;
    }

    /** One word is a name where a person must stand, even if it is also a common word such as "Lâm". */
    private void takeSlotNames() {
        for (int i = 0; i < words.size(); i++) {
            int name = HONORIFICS.contains(words.word(i)) && words.free(i + 1)
                    && isPersonSlot(i) && !names.find(List.of(words.folded(i + 1)), true).isEmpty() ? i + 1 : i;
            boolean caller = words.word(i).equals(Words.ME)
                    || Set.of("my", "me").contains(words.word(i)) && !words.word(i - 1).equals("cua");
            if (!caller && words.free(name) && (isPersonSlot(i) || words.word(i + 1).equals("s"))) {
                takeName(name, 1);
            }
        }
    }

    /** Whether the word at this place comes after "của", "giao cho", "of", "assigned to" or "done by". */
    private boolean isPersonSlot(int index) {
        String before = words.word(index - 1);
        return before.equals("cua") || before.equals("of")
                || before.equals("cho") && words.word(index - 2).equals("giao")
                || before.equals("to") && words.word(index - 2).equals("assigned")
                || before.equals("by") && FINISHED.contains(words.word(index - 2));
    }

    private void mention(Set<UUID> who, String text) {
        if (people == null) {
            people = who;
        } else {
            var both = new TreeSet<>(people);
            both.retainAll(who);
            if (both.isEmpty()) {
                conflicts.add(text);
            } else {
                people = both;
            }
        }
        words.takeAll(AROUND_PERSON, Words.TAKEN);
    }

    private void takeSprint() {
        List<ProjectFacts.Sprint> scope = FilterEngine.sprints(facts);
        Map<String, List<ProjectFacts.Sprint>> names = scope.stream().collect(Collectors.groupingBy(
                sprint -> String.join(" ", Words.split(Folding.fold(sprint.name()).replace('-', ' ')))));
        for (int length = MAX_SPRINT_WORDS; length > 0; length--) {
            for (int i = 0; i + length <= words.size(); i++) {
                // A name of one word needs the word "sprint" in front of it.
                int from = length == 1 ? i - 1 : i;
                if (length == 1 && !words.word(from).equals("sprint") || !free(from, i + length)) {
                    continue;
                }
                String typed = Folding.fold(words.text(i, i + length));
                List<ProjectFacts.Sprint> named = names.getOrDefault(typed, List.of());
                if (named.isEmpty() && length == 1) {
                    named = scope.stream().filter(sprint -> typed.equals(number(sprint.name()))).toList();
                }
                if (!named.isEmpty()) {
                    words.take(from, i + length, Words.TAKEN);
                    mentionSprints(named, typed);
                    return;
                }
            }
        }
        List<ProjectFacts.Sprint> next = next(scope);
        if (!next.isEmpty() && words.take(NEXT_SPRINT, Words.TAKEN) != null) {
            mentionSprints(next, "sprint");
        } else if (!words.has(NEXT_SPRINT) && words.take(THIS_SPRINT, Words.TAKEN) != null) {
            List<ProjectFacts.Sprint> active =
                    scope.stream().filter(sprint -> "ACTIVE".equals(sprint.status())).toList();
            noSprint = active.isEmpty();
            mentionSprints(active, "sprint");
        }
    }

    private void mentionSprints(List<ProjectFacts.Sprint> which, String text) {
        if (found.containsKey("sprint")) {
            conflicts.add(text);
        }
        sprints = which;
    }

    /** The first planned sprint of every board. */
    private static List<ProjectFacts.Sprint> next(List<ProjectFacts.Sprint> scope) {
        var next = new LinkedHashMap<UUID, ProjectFacts.Sprint>();
        scope.stream().filter(sprint -> "PLANNED".equals(sprint.status()))
                .sorted(Comparator.comparing(ProjectFacts.Sprint::startDate,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .forEach(sprint -> next.putIfAbsent(sprint.boardId(), sprint));
        return List.copyOf(next.values());
    }

    /** The only number in a sprint name, or {@code null}. */
    private static String number(String name) {
        List<String> numbers = Words.split(name).stream().filter(word -> word.matches("\\d+")).toList();
        return numbers.size() == 1 ? numbers.getFirst() : null;
    }

    /** "về X" where X up to the end stands in a title, even when it has words that a rule would use. */
    private void takeTitleAbout() {
        Words.Span intro = words.find(ABOUT);
        if (intro != null && intro.to() < words.size() && free(intro.to(), words.size())
                && !found.containsKey("text") && inTitle(intro.to(), words.size())) {
            String text = words.text(intro.to(), words.size());
            words.take(intro.from(), words.size(), Words.TAKEN);
            put("text", text, text);
        }
    }

    /** "về X", "about X": what follows is part of a title, up to the next condition. */
    private void takeAbout() {
        Words.Span intro = words.take(ABOUT, Words.FILLER);
        if (intro == null) {
            return;
        }
        int from = intro.to();
        int to = from;
        while (words.free(to)) {
            to++;
        }
        boolean end = to == words.size();
        if (end && to > from && words.word(to - 1).equals("khong")) {
            to--;
        }
        boolean negated = !end && to > from && NEGATIONS.contains(words.word(to - 1));
        while (to > from && TEXT_EDGE.contains(words.word(to - 1))) {
            to--;
        }
        while (from < to && TEXT_EDGE.contains(words.word(from))) {
            words.take(from, from + 1, Words.FILLER);
            from++;
        }
        String text = words.text(from, to);
        if (from == to || negated || NEGATIONS.contains(words.word(from)) || text.length() > MAX_TEXT
                || !inTitle(from, to) && hasName(from, to)) {
            conflicts.add(words.text(intro.from(), to));
            return;
        }
        words.take(from, to, Words.TAKEN);
        put("text", text, text);
    }

    private boolean hasName(int from, int to) {
        for (int i = from; i < to; i++) {
            if (!names.find(List.of(words.folded(i)), false).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Words no rule used: a part of a title or a name.
     *
     * @return whether they stand where a person must, but nobody is called that
     */
    private boolean takeRest() {
        int from = firstFree();
        boolean slot = from >= 0 && (isPersonSlot(from) || words.word(lastFree() + 1).equals("s"));
        if (!slot && from != lastFree()) {
            takeTitle();
        }
        takeNames(true);
        from = firstFree();
        if (from < 0) {
            return false;
        }
        if (slot && isName(from, lastFree() + 1)) {
            return true;
        }
        takeTitle();
        return false;
    }

    private boolean isName(int from, int to) {
        if (to - from > MAX_NAME_WORDS || !free(from, to)) {
            return false;
        }
        for (int i = from; i < to; i++) {
            String word = words.word(i);
            if (words.known(i) || NO_NAME.contains(word) || NEGATIONS.contains(word)
                    || !Character.isLetter(word.charAt(0))) {
                return false;
            }
        }
        return true;
    }

    /** Takes the rest when it stands word for word in a title. */
    private void takeTitle() {
        int from = firstFree();
        int to = lastFree() + 1;
        if (from < 0 || found.containsKey("text")) {
            return;
        }
        boolean meaningful = false;
        for (int i = from; i < to; i++) {
            if (words.taken(i)) {
                return;
            }
            String word = words.word(i);
            meaningful |= !words.known(i) && !NO_NAME.contains(word) && !NEGATIONS.contains(word) && word.length() > 2;
        }
        if (!meaningful || !inTitle(from, to)) {
            return;
        }
        // "Tìm" in "tìm kiếm" was taken as a filler, but belongs to the title.
        while (words.filler(from - 1) && inTitle(from - 1, to)) {
            from--;
        }
        while (words.filler(to) && inTitle(from, to + 1)) {
            to++;
        }
        String text = words.text(from, to);
        if (text.length() <= MAX_TEXT) {
            words.take(from, to, Words.TAKEN);
            found.put("text", text);
        }
    }

    /** Compares accents when the writer uses them, so the unknown person "Lan" is not found in "lần". */
    private boolean inTitle(int from, int to) {
        if (titles == null) {
            titles = facts.tasks().stream().map(task -> Words.folded(task.title())).toList();
        }
        return titles.stream().anyMatch(title -> {
            for (int start = 0; start + to - from <= title.size(); start++) {
                int same = from;
                while (same < to && Words.same(words.folded(same), title.get(start + same - from), words.accented())) {
                    same++;
                }
                if (same == to) {
                    return true;
                }
            }
            return false;
        });
    }

    private int firstFree() {
        for (int i = 0; i < words.size(); i++) {
            if (words.free(i)) {
                return i;
            }
        }
        return -1;
    }

    private int lastFree() {
        for (int i = words.size() - 1; i >= 0; i--) {
            if (words.free(i)) {
                return i;
            }
        }
        return -1;
    }
}
