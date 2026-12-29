package io.devflow.ai.internal.qa;

import io.devflow.ai.internal.security.LanguageDetector;
import io.devflow.ai.internal.security.PromptDefense;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Post-processing grounding validator, EN/VI loose-abstention normalizer, and conditional Pass-2 NLI
 * fragility trigger detector for {@link ProjectQueryService} (T-082).
 *
 * <p>Uses Unicode {@code [\p{L}\p{Nd}]+} tokenization (preserving Vietnamese diacritics) and contains
 * zero dataset- or benchmark-specific logic.
 */
final class ProjectQueryValidator {

    private static final double MIN_QUOTE_TOKEN_OVERLAP = 0.40;
    private static final int MIN_QUOTE_TOKENS_FOR_OVERLAP = 4;
    private static final int MAX_SHORT_ENTITY_TOKENS = 4;

    private static final Pattern CONTENT_TOKEN = Pattern.compile("[\\p{L}\\p{Nd}]+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern YEAR_PATTERN = Pattern.compile("(?<!\\d)(?:1[5-9]\\d{2}|2[0-1]\\d{2})(?!\\d)");
    private static final Pattern SCRATCHPAD_CAVEAT = Pattern.compile(
            "(?iuU)(?<!\\p{L})(?:"
                    + "does not specify|does not mention|does not state|does not say"
                    + "|doesn't specify|doesn't mention|doesn't state|not explicitly"
                    + "|no specific|never mentions|never states|omits the specific"
                    + "|unclear from|without specifying"
                    + "|kh\\u00f4ng n\\u00eau r\\u00f5|kh\\u00f4ng \\u0111\\u1ec1 c\\u1eadp"
                    + "|kh\\u00f4ng ch\\u1ec9 r\\u00f5|kh\\u00f4ng n\\u00f3i r\\u00f5"
                    + "|ch\\u01b0a r\\u00f5|kh\\u00f4ng r\\u00f5 t\\u1eeb"
                    + "|kh\\u00f4ng ghi r\\u00f5|thi\\u1ebfu th\\u00f4ng tin c\\u1ee5 th\\u1ec3"
                    + ")(?!\\p{L})");

    private static final Set<String> EMPTY_MISSING_MARKERS = Set.of(
            "", "none", "null", "n/a", "na", "no", "nothing", "not applicable", "nil", "none missing",
            "kh\u00f4ng", "kh\u00f4ng c\u00f3", "khong", "khong co");

    private static final Set<String> BOOLEAN_OR_NONE_ANSWERS = Set.of(
            "yes", "no", "true", "false", "none", "zero", "unassigned",
            "c\u00f3", "kh\u00f4ng", "co", "khong", "\u0111\u00fang", "sai", "dung", "ch\u01b0a g\u00e1n");

    private static final List<String> LOOSE_ABSTENTION_PHRASES = List.of(
            "don't have information about that",
            "do not have information about that",
            "not in this project's data",
            "not in the project's data",
            "not provided in the project data",
            "cannot be determined from the project data",
            "can't be determined from the project data",
            "no information about that",
            "not stated in the provided data",
            "not mentioned in the project data",
            "does not contain information about",
            "doesn't contain information about",
            "kh\u00f4ng c\u00f3 th\u00f4ng tin v\u1ec1 \u0111i\u1ec1u \u0111\u00f3",
            "kh\u00f4ng c\u00f3 trong d\u1eef li\u1ec7u c\u1ee7a d\u1ef1 \u00e1n",
            "kh\u00f4ng c\u00f3 trong d\u1eef li\u1ec7u d\u1ef1 \u00e1n",
            "kh\u00f4ng \u0111\u01b0\u1ee3c cung c\u1ea5p trong d\u1eef li\u1ec7u d\u1ef1 \u00e1n",
            "kh\u00f4ng th\u1ec3 x\u00e1c \u0111\u1ecbnh t\u1eeb d\u1eef li\u1ec7u d\u1ef1 \u00e1n",
            "kh\u00f4ng \u0111\u01b0\u1ee3c n\u00eau trong d\u1eef li\u1ec7u",
            "d\u1eef li\u1ec7u d\u1ef1 \u00e1n kh\u00f4ng c\u00f3 th\u00f4ng tin",
            "kh\u00f4ng c\u00f3 \u0111\u1ee7 th\u00f4ng tin trong d\u1eef li\u1ec7u d\u1ef1 \u00e1n");

    private static final String NO_INFO_EN_LOWER = ProjectQueryPrompts.NO_INFORMATION.toLowerCase(Locale.ROOT);
    private static final String NO_INFO_VI_LOWER = ProjectQueryPrompts.NO_INFORMATION_VI.toLowerCase(Locale.ROOT);

    private static final Set<String> STOPWORDS = Set.of(
            "the", "and", "for", "with", "from", "that", "this", "are", "was", "were",
            "have", "has", "had", "not", "but", "into", "about", "been", "being", "their",
            "there", "they", "them", "will", "would", "could", "should", "can", "may",
            "in", "on", "to", "of", "at", "by", "or", "is", "be", "an", "as", "it",
            "c\u1ee7a", "l\u00e0", "c\u00f3", "v\u00e0", "c\u00e1c", "cho", "v\u1edbi", "trong", "n\u00e0y",
            "\u0111\u00f3", "nh\u1eefng", "m\u1ed9t", "\u0111\u01b0\u1ee3c", "b\u1edfi", "t\u1eeb", "t\u1edbi",
            "\u0111\u1ebfn", "\u0111\u1ec3", "nh\u01b0", "th\u00ec", "m\u00e0");

    private ProjectQueryValidator() {
    }

    record ValidationResult(boolean valid, GroundedQaResponse normalized, String abstentionReason,
            List<String> codes, List<String> errors) {

        static ValidationResult ok(GroundedQaResponse normalized) {
            return new ValidationResult(true, normalized, null, List.of(), List.of());
        }

        static ValidationResult abstained(GroundedQaResponse normalized, String reason) {
            return new ValidationResult(true, normalized, reason, List.of(), List.of());
        }

        static ValidationResult failed(List<String> codes, List<String> errors) {
            return new ValidationResult(false, null, null, List.copyOf(codes), List.copyOf(errors));
        }
    }

    static ValidationResult validate(GroundedQaResponse candidate, Set<String> validIds, Set<String> ctxTokens,
            LanguageDetector.Language language, boolean strict, boolean firstAttempt) {
        if (candidate == null || candidate.answerable() == null) {
            return ValidationResult.failed(
                    List.of("missing_answerable"),
                    List.of("missing_answerable: Required boolean field 'answerable' is missing or null."));
        }

        String quote = cleanField(candidate.evidence_quote());
        String scratchpad = cleanField(candidate.reasoning_scratchpad());
        String missingElement = cleanField(candidate.missing_element());
        boolean answerable = Boolean.TRUE.equals(candidate.answerable());
        String rawAnswer = PromptDefense.stripEchoedDatamarkers(
                cleanField(candidate.final_answer())).strip();

        boolean missingFlagged = strict && hasMissingElement(missingElement);
        boolean looseAbstention = isLooseAbstention(rawAnswer);
        if (!answerable || missingFlagged || looseAbstention) {
            String reason = !answerable ? "unanswerable"
                    : (missingFlagged ? "missing_element" : "loose_abstention");
            GroundedQaResponse normalized = new GroundedQaResponse(
                    List.of(), "", scratchpad, missingFlagged ? missingElement : "",
                    false, ProjectQueryPrompts.noInformation(language));
            return ValidationResult.abstained(normalized, reason);
        }

        List<String> codes = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        if (rawAnswer.isEmpty()) {
            codes.add("empty_answer");
            errors.add("empty_answer: final_answer must be non-empty when answerable is true.");
        } else if (rawAnswer.length() > ProjectQueryService.MAX_ANSWER_CHARS) {
            codes.add("answer_too_long");
            errors.add("answer_too_long: final_answer must not exceed "
                    + ProjectQueryService.MAX_ANSWER_CHARS + " characters.");
        }

        List<String> cleanedCited = new ArrayList<>();
        if (candidate.citedTaskIds() != null) {
            for (String cid : candidate.citedTaskIds()) {
                if (cid != null) {
                    String trimmed = cid.strip();
                    if (!trimmed.isEmpty()) {
                        cleanedCited.add(trimmed);
                    }
                }
            }
        }
        Set<String> verifiedSet = new LinkedHashSet<>();
        for (String cid : cleanedCited) {
            if (validIds.contains(cid)) {
                verifiedSet.add(cid);
            }
        }
        List<String> verifiedCited = List.copyOf(verifiedSet);

        if (!cleanedCited.isEmpty() && verifiedCited.isEmpty()) {
            codes.add("invalid_citations");
            errors.add("invalid_citations: None of the citedTaskIds match the current snapshot's valid entry IDs.");
        }

        boolean isSummaryArithmetic = verifiedCited.contains(ProjectSnapshotBuilder.SUMMARY_ID)
                && containsDigit(rawAnswer);

        if (strict && firstAttempt) {
            if (verifiedCited.isEmpty() && !validIds.isEmpty() && cleanedCited.isEmpty()) {
                codes.add("missing_citations");
                errors.add("missing_citations: Provide at least one valid entry ID (\"S0\" or \"T*\") in citedTaskIds.");
            }
            if (!isSummaryArithmetic && quote.isEmpty()) {
                codes.add("missing_evidence_quote");
                errors.add("missing_evidence_quote: Provide a brief verbatim evidence_quote from the snapshot.");
            } else if (!isSummaryArithmetic && !quote.isEmpty()) {
                Set<String> eqTokens = tokenizeContent(PromptDefense.stripEchoedDatamarkers(quote));
                if (eqTokens.size() >= MIN_QUOTE_TOKENS_FOR_OVERLAP && !ctxTokens.isEmpty()) {
                    double overlap = (double) intersectionSize(eqTokens, ctxTokens) / eqTokens.size();
                    if (overlap < MIN_QUOTE_TOKEN_OVERLAP) {
                        codes.add("ungrounded_evidence_quote");
                        errors.add("ungrounded_evidence_quote: evidence_quote must be copied from the provided "
                                + "project snapshot data.");
                    }
                }
            }
            if (!rawAnswer.isEmpty() && !containsDigit(rawAnswer) && !ctxTokens.isEmpty()) {
                Set<String> ansTokens = tokenizeContent(rawAnswer);
                String normalizedAns = stripTrailingPunctuation(
                        Normalizer.normalize(rawAnswer, Normalizer.Form.NFC).toLowerCase(Locale.ROOT));
                if (ansTokens.size() >= 1 && ansTokens.size() <= MAX_SHORT_ENTITY_TOKENS
                        && !BOOLEAN_OR_NONE_ANSWERS.contains(normalizedAns)
                        && intersectionSize(ansTokens, ctxTokens) == 0) {
                    codes.add("zero_overlap_entity");
                    errors.add("zero_overlap_entity: Short final_answer shares no terms with the project snapshot; "
                            + "cite the exact value or abstain if unavailable.");
                }
            }
        }

        if (!codes.isEmpty()) {
            return ValidationResult.failed(codes, errors);
        }

        GroundedQaResponse normalized = new GroundedQaResponse(
                verifiedCited, quote, scratchpad, strict ? "" : missingElement, true, rawAnswer);
        return ValidationResult.ok(normalized);
    }

    /**
     * Returns the first matching Pass-2 NLI fragility trigger name ({@code "scratchpad_caveat"},
     * {@code "ellipsis_truncation"}, or {@code "missing_question_year"}), or {@code null} when none match.
     */
    static String detectNliTrigger(String question, GroundedQaResponse response,
            Map<String, String> citedEntrySummaries, String snapshotJson) {
        String scratchpad = Normalizer.normalize(
                Objects.requireNonNullElse(response.reasoning_scratchpad(), ""), Normalizer.Form.NFC);
        if (!scratchpad.isEmpty() && SCRATCHPAD_CAVEAT.matcher(scratchpad).find()) {
            return "scratchpad_caveat";
        }
        if (containsEllipsis(response.evidence_quote())) {
            return "ellipsis_truncation";
        }
        if (response.citedTaskIds() != null && citedEntrySummaries != null) {
            for (String cid : response.citedTaskIds()) {
                if (!ProjectSnapshotBuilder.SUMMARY_ID.equals(cid)
                        && containsEllipsis(citedEntrySummaries.get(cid))) {
                    return "ellipsis_truncation";
                }
            }
        }
        if (question != null && !question.isEmpty()) {
            Set<String> questionYears = extractYears(question);
            if (!questionYears.isEmpty()) {
                Set<String> snapshotYears = extractYears(snapshotJson);
                for (String year : questionYears) {
                    if (!snapshotYears.contains(year)) {
                        return "missing_question_year";
                    }
                }
            }
        }
        return null;
    }

    static Set<String> tokenizeContent(String text) {
        if (text == null || text.isEmpty()) {
            return Set.of();
        }
        String stripped = PromptDefense.stripEchoedDatamarkers(text);
        String nfc = Normalizer.normalize(stripped, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        Set<String> tokens = new HashSet<>();
        Matcher matcher = CONTENT_TOKEN.matcher(nfc);
        while (matcher.find()) {
            String token = matcher.group();
            if (token.length() >= 2 && !STOPWORDS.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    static boolean hasMissingElement(String missingElement) {
        if (missingElement == null) {
            return false;
        }
        String normalized = stripTrailingPunctuation(
                Normalizer.normalize(missingElement, Normalizer.Form.NFC).strip().toLowerCase(Locale.ROOT));
        return !EMPTY_MISSING_MARKERS.contains(normalized);
    }

    static boolean isLooseAbstention(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        String normalized = Normalizer.normalize(answer, Normalizer.Form.NFC).strip().toLowerCase(Locale.ROOT);
        if (normalized.equals(NO_INFO_EN_LOWER) || normalized.equals(NO_INFO_VI_LOWER)) {
            return true;
        }
        for (String phrase : LOOSE_ABSTENTION_PHRASES) {
            if (normalized.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    static boolean isExactNoInformation(String answer) {
        return ProjectQueryPrompts.NO_INFORMATION.equals(answer)
                || ProjectQueryPrompts.NO_INFORMATION_VI.equals(answer);
    }

    private static String cleanField(String value) {
        return PromptDefense.stripInvisibleAndControl(Objects.requireNonNullElse(value, "")).strip();
    }

    private static boolean containsEllipsis(String text) {
        return text != null && (text.contains("...") || text.indexOf('\u2026') >= 0);
    }

    private static boolean containsDigit(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (Character.isDigit(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> extractYears(String text) {
        if (text == null || text.isEmpty()) {
            return Set.of();
        }
        Set<String> years = new HashSet<>();
        Matcher matcher = YEAR_PATTERN.matcher(text);
        while (matcher.find()) {
            years.add(matcher.group());
        }
        return years;
    }

    private static int intersectionSize(Set<String> a, Set<String> b) {
        int count = 0;
        for (String token : a) {
            if (b.contains(token)) {
                count++;
            }
        }
        return count;
    }

    private static String stripTrailingPunctuation(String text) {
        int end = text.length();
        while (end > 0) {
            char c = text.charAt(end - 1);
            if (c == '.' || c == '!' || c == '?' || c == ';' || c == ':' || Character.isWhitespace(c)) {
                end--;
            } else {
                break;
            }
        }
        return end == text.length() ? text : text.substring(0, end);
    }
}
