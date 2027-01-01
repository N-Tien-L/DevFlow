package io.devflow.ai.internal.fix;

import io.devflow.ai.api.CiAnalysisLevel;
import io.devflow.ai.api.CiAnalysisResponse.Analysis;
import io.devflow.ai.api.CiAnalysisResponse.Hypothesis;
import io.devflow.ai.api.CiAnalysisResponse.Place;
import io.devflow.ai.api.SuggestedFixConfidence;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.gitci.api.CiFailureEvidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks the answer about a failed run and sets its level (ci-failure-levels D4). The level is never higher than the AI
 * asked for. Messages and reasons are fixed words and never hold text of the answer.
 */
final class CiDiagnosisCheck {

    static final int MAX_CAUSE = 600;
    static final int MAX_TEXT = 300;
    static final int MAX_STEPS = 8;
    static final int MAX_PLACES = 5;
    static final int MAX_HYPOTHESES = 2;
    static final List<String> MISSING = List.of("FULL_LOG", "TEST_SOURCE", "SOURCE_CODE", "PR_DIFF", "CONFIG",
            "ENVIRONMENT");

    private static final int MAX_IDS = 40;
    private static final int HANDOFF_PLACES = 3;
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Cf}\\s]+");
    private static final Pattern PLACE = Pattern.compile("^(.+):(\\d{1,6})$");
    private static final String TARGET = "(?: [\\w.@/][\\w.@/*-]{0,150})?";
    /** Commands that only change the format or what a linter can repair by itself. */
    private static final Pattern ALLOWED = Pattern.compile("\\./gradlew :?(?:[\\w-]{1,60}:){0,6}spotlessApply"
            + "|(?:\\./mvnw|mvn) spotless:apply"
            + "|(?:npx |pnpm |yarn )?(?:prettier --write|eslint --fix)" + TARGET
            + "|(?:npm|pnpm|yarn) run (?:format|format:fix|lint:fix)"
            + "|(?:ruff format|ruff check --fix|black|isort|gofmt -w)" + TARGET
            + "|cargo fmt");
    /** Sources of errors that such a command can be about. */
    private static final Set<String> FORMAT_TOOLS = Set.of("eslint", "log");

    private CiDiagnosisCheck() {
    }

    // ------------------------------------------------------------------ shape

    /** Rejects an answer of the wrong shape as a whole, so that the AI is asked once more. */
    static CiDiagnosisDraft normalize(CiDiagnosisDraft draft) {
        if (draft == null) {
            throw new AiMalformedOutputException("answer empty or did not match CiDiagnosisDraft");
        }
        String level = draft.level() == null ? "" : draft.level().strip().toUpperCase(Locale.ROOT);
        if (!List.of("FIX", "LOCATE", "HANDOFF").contains(level)) {
            throw new AiMalformedOutputException("level outside FIX-LOCATE-HANDOFF");
        }
        List<CiDiagnosisDraft.Hypothesis> hypotheses = new ArrayList<>();
        for (var guess : list(draft.hypotheses(), MAX_HYPOTHESES, "hypotheses")) {
            // One without a check is only dropped.
            if (guess != null && !line(guess.check()).isEmpty() && !line(guess.text()).isEmpty()) {
                hypotheses.add(new CiDiagnosisDraft.Hypothesis(required(guess.text(), MAX_TEXT, "hypothesis"),
                        ids(guess.evidence()), required(guess.check(), MAX_TEXT, "check")));
            }
        }
        List<String> steps = new ArrayList<>();
        for (String step : list(draft.steps(), MAX_STEPS, "steps")) {
            steps.add(required(step, MAX_TEXT, "steps item"));
        }
        return new CiDiagnosisDraft(level, required(draft.cause(), MAX_CAUSE, "cause"), ids(draft.evidence()),
                ids(draft.places()), List.copyOf(hypotheses), List.copyOf(steps), optional(draft.command(), "command"),
                optional(draft.verify(), "verify"),
                ids(draft.missing()).stream().filter(MISSING::contains).toList());
    }

    private static <T> List<T> list(List<T> values, int max, String field) {
        if (values == null) {
            return List.of();
        }
        if (values.size() > max) {
            throw new AiMalformedOutputException(field + " count outside 0-" + max);
        }
        return values;
    }

    private static List<String> ids(List<String> values) {
        return list(values, MAX_IDS, "ids").stream().map(value -> line(value).toUpperCase(Locale.ROOT)).distinct()
                .toList();
    }

    private static String required(String value, int max, String field) {
        String text = line(value);
        if (text.isEmpty() || text.length() > max) {
            throw new AiMalformedOutputException(field + " length outside 1-" + max);
        }
        return text;
    }

    private static String optional(String value, String field) {
        return line(value).isEmpty() ? null : required(value, MAX_TEXT, field);
    }

    private static String line(String value) {
        return value == null ? "" : CONTROL.matcher(value).replaceAll(" ").strip();
    }

    // ------------------------------------------------------------------ level

    static Analysis decide(CiDiagnosisDraft draft, CiFailureEvidence evidence, CiDiagnosisPrompts.Prompt sent,
            String language) {
        List<String> missing = new ArrayList<>(draft.missing());
        if (evidence.partial() && !missing.contains("FULL_LOG")) {
            missing.add("FULL_LOG");
        }
        List<Hypothesis> hypotheses = draft.hypotheses().stream()
                .filter(guess -> known(guess.evidence(), sent))
                .map(guess -> new Hypothesis(guess.text(), guess.evidence(), guess.check())).toList();
        if (!known(draft.evidence(), sent)) {
            return handoff(unknownCause(language), draft.evidence().isEmpty() ? "NO_EVIDENCE" : "UNKNOWN_EVIDENCE",
                    evidence, hypotheses, missing);
        }
        String reason = null;
        if ("FIX".equals(draft.level())) {
            reason = notAFix(draft, evidence, sent);
            if (reason == null) {
                List<String> steps = draft.steps().isEmpty() ? List.of(draft.command()) : draft.steps();
                return new Analysis(draft.cause(), steps, null, SuggestedFixConfidence.MEDIUM, List.of(),
                        CiAnalysisLevel.FIX, null, places(draft.places(), evidence, sent), hypotheses, draft.command(),
                        draft.verify(), missing);
            }
        }
        if ("HANDOFF".equals(draft.level())) {
            return handoff(draft.cause(), null, evidence, hypotheses, missing);
        }
        List<Place> places = places(draft.places(), evidence, sent);
        if (places.isEmpty()) {
            places = places(draft.evidence(), evidence, sent);
        }
        if (places.isEmpty()) {
            return handoff(draft.cause(), reason == null ? "NO_PLACE" : reason, evidence, hypotheses, missing);
        }
        return new Analysis(draft.cause(), draft.steps(), null, SuggestedFixConfidence.LOW, List.of(),
                CiAnalysisLevel.LOCATE, reason, places, hypotheses, null, draft.verify(), missing);
    }

    /** For a run about which the log says nothing. */
    static Analysis withoutEvidence(String language) {
        return new Analysis(unknownCause(language), List.of(), null, SuggestedFixConfidence.LOW, List.of(),
                CiAnalysisLevel.HANDOFF, "NO_EVIDENCE", List.of(), List.of(), null, null, List.of("FULL_LOG"));
    }

    private static String notAFix(CiDiagnosisDraft draft, CiFailureEvidence evidence, CiDiagnosisPrompts.Prompt sent) {
        if (draft.command() == null || !ALLOWED.matcher(draft.command()).matches() || draft.command().contains("..")) {
            return "COMMAND_NOT_ALLOWED";
        }
        if (!stands(draft.command(), sent.text())) {
            return "COMMAND_NOT_IN_LOG";
        }
        // Facts that were cut off may be of another kind.
        if (evidence.totalTests() > 0 || evidence.totalErrors() > evidence.errors().size()
                || !evidence.errors().stream().allMatch(error -> FORMAT_TOOLS.contains(error.tool()))
                // Another job fails for its own reason.
                || evidence.errors().stream().map(CiFailureEvidence.Failure::job).distinct().count() > 1) {
            return "OTHER_FAILURES";
        }
        return draft.verify() == null ? "NO_VERIFY" : null;
    }

    /** As a whole, so that a part of a longer command does not count. */
    private static boolean stands(String command, String text) {
        return Pattern.compile("(?<![\\w./:-])" + Pattern.quote(command) + "(?![\\w/:*-]|\\.\\w)").matcher(text).find();
    }

    private static boolean known(List<String> ids, CiDiagnosisPrompts.Prompt sent) {
        return !ids.isEmpty() && sent.ids().containsAll(ids);
    }

    private static Analysis handoff(String summary, String reason, CiFailureEvidence evidence,
            List<Hypothesis> hypotheses, List<String> missing) {
        List<String> all = new ArrayList<>();
        evidence.errors().forEach(error -> all.add(error.id()));
        evidence.tests().forEach(test -> all.add(test.id()));
        List<Place> places = places(all, evidence, null);
        return new Analysis(summary, hypotheses.stream().map(Hypothesis::check).toList(), null,
                SuggestedFixConfidence.LOW, List.of(), CiAnalysisLevel.HANDOFF, reason,
                List.copyOf(places.subList(0, Math.min(HANDOFF_PLACES, places.size()))), hypotheses, null, null, missing);
    }

    /** Path and line come from the evidence. A fact without a place, or one that was not sent, gives none. */
    private static List<Place> places(List<String> ids, CiFailureEvidence evidence, CiDiagnosisPrompts.Prompt sent) {
        List<Place> found = new ArrayList<>();
        for (String id : ids) {
            if (sent != null && !sent.ids().contains(id)) {
                continue;
            }
            evidence.errors().stream().filter(error -> id.equals(error.id()) && error.file() != null)
                    .forEach(error -> add(found, new Place(error.file(), error.line(), id)));
            evidence.tests().stream().filter(test -> id.equals(test.id())).flatMap(test -> test.places().stream())
                    .forEach(place -> {
                        Matcher parts = PLACE.matcher(place);
                        add(found, parts.matches() ? new Place(parts.group(1), Integer.valueOf(parts.group(2)), id)
                                : new Place(place, null, id));
                    });
        }
        return List.copyOf(found);
    }

    private static void add(List<Place> found, Place place) {
        if (found.size() < MAX_PLACES && found.stream().noneMatch(other -> other.path().equals(place.path())
                && java.util.Objects.equals(other.line(), place.line()))) {
            found.add(place);
        }
    }

    private static String unknownCause(String language) {
        return "vi".equals(language) ? "Log chưa đủ bằng chứng để kết luận nguyên nhân. Cần người xem tiếp."
                : "The log does not prove a cause. A person has to look further.";
    }
}
