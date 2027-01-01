package io.devflow.ai.internal.plan;

import io.devflow.ai.internal.ask.Folding;
import io.devflow.board.api.ProjectFacts;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Compares a request with the titles of existing tasks, by the measure of {@code pg_trgm}: shared trigrams of the words
 * without accents, divided by all of them. The threshold and the three rules below come from {@code title-pairs.txt}.
 */
final class SimilarTitles {
    static final double THRESHOLD = 0.71;
    /** Below this a title is too far from the request to be worth showing as context. */
    static final double CLOSEST_FLOOR = 0.25;
    /** "Đăng nhập" also starts "Đăng nhập bằng Google", so shorter titles are only compared with the whole request. */
    private static final int MIN_START_WORDS = 3;
    /** Words that ask for work and do not say which. The count is bounded because Java matches groups recursively. */
    private static final Pattern ASKING = Pattern.compile("^(?:(?:hay|lam|giup|minh|can|muon|co|them|tao|xay dung|"
            + "tich hop|chuc nang|tinh nang|viec|please|you|we|i|need|want|to|add|create|build|implement|integrate|"
            + "make|a|an|the) ){1,12}");
    private static final Pattern POLITE = Pattern.compile("(?: (?:nhe|nha|giup|minh|please)){1,4}$");
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final Pattern NOT_A_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern OTHER_SCRIPT = Pattern.compile("[^\\P{L}\\p{IsLatin}]");

    private record Scored(ProjectFacts.Task task, String title, double score) {
    }

    private final List<Scored> scored;

    SimilarTitles(String request, List<ProjectFacts.Task> tasks) {
        String[] asked = subject(normal(request));
        Set<String> askedTrigrams = trigrams(asked, asked.length);
        Set<String> askedNumbers = numbers(asked);
        Map<Integer, Set<String>> starts = new HashMap<>();
        scored = tasks.stream().map(task -> {
            String title = normal(task.title());
            String[] words = subject(title);
            Set<String> numbers = numbers(words);
            // "Release 1.2" is not "Release 1.3".
            if (!numbers.isEmpty() && !askedNumbers.isEmpty() && !numbers.equals(askedNumbers)) {
                return new Scored(task, title, 0);
            }
            Set<String> trigrams = trigrams(words, words.length);
            double score = similarity(askedTrigrams, trigrams);
            // A request goes on after naming the work. What comes before it ("test for", "refund of") is other work.
            if (words.length >= MIN_START_WORDS && words.length < asked.length) {
                score = Math.max(score, similarity(
                        starts.computeIfAbsent(words.length, length -> trigrams(asked, length)), trigrams));
            }
            return new Scored(task, title, score);
        }).sorted(Comparator.comparingDouble(Scored::score).reversed()).toList();
    }

    /** Tasks with nearly the same title, open ones first. */
    List<ProjectFacts.Task> similar(int max) {
        return scored.stream().filter(found -> found.score() >= THRESHOLD).map(Scored::task)
                .sorted(Comparator.comparing(task -> !isOpen(task))).limit(max).toList();
    }

    /** The nearest titles that are near enough to be worth showing. */
    List<ProjectFacts.Task> closest(int max) {
        return scored.stream().filter(found -> found.score() >= CLOSEST_FLOOR).limit(max).map(Scored::task).toList();
    }

    /** Open tasks by their title as {@link #normal} writes it. */
    Map<String, ProjectFacts.Task> openByTitle() {
        return scored.stream().filter(found -> isOpen(found.task()) && !found.title().isEmpty())
                .collect(Collectors.toMap(Scored::title, Scored::task, (first, same) -> first));
    }

    /** Lower case words without accents. A title in another script keeps its letters, which folding would remove. */
    static String normal(String title) {
        String text = OTHER_SCRIPT.matcher(title).find() ? title.toLowerCase(Locale.ROOT) : Folding.fold(title);
        return NOT_A_WORD.matcher(text).replaceAll(" ").strip();
    }

    private static boolean isOpen(ProjectFacts.Task task) {
        return !"DONE".equals(task.status());
    }

    private static String[] subject(String normal) {
        String rest = POLITE.matcher(ASKING.matcher(normal + " ").replaceFirst("").strip()).replaceFirst("");
        return (rest.isEmpty() ? normal : rest).split(" ");
    }

    private static Set<String> numbers(String[] words) {
        return NUMBER.matcher(String.join(" ", words)).results()
                .map(MatchResult::group).collect(Collectors.toSet());
    }

    private static Set<String> trigrams(String[] words, int length) {
        var trigrams = new HashSet<String>();
        for (int word = 0; word < length; word++) {
            if (words[word].isEmpty()) continue;
            String padded = "  " + words[word] + " ";
            for (int at = 0; at + 3 <= padded.length(); at++) trigrams.add(padded.substring(at, at + 3));
        }
        return trigrams;
    }

    private static double similarity(Set<String> first, Set<String> second) {
        if (first.isEmpty() || second.isEmpty()) return 0;
        Set<String> smaller = first.size() < second.size() ? first : second;
        Set<String> larger = smaller == first ? second : first;
        long shared = smaller.stream().filter(larger::contains).count();
        return (double) shared / (first.size() + second.size() - shared);
    }
}
