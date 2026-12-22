package io.devflow.ai.internal.ci;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Validates CI summary output from the LLM (T-031, T-080). Enforces exactly 3 non-empty markdown
 * bullet points (normalizing {@code "* "} to {@code "- "}) and a content word limit excluding
 * leading bullet markers (default 100 words).
 *
 * <p>Validation error messages name only failed rules and counts, never answer text, so they are
 * safe to log and embed in repair prompts.
 */
@Component
public class CiSummaryValidator {

    public static final int DEFAULT_MAX_WORDS = 100;
    private static final int REQUIRED_BULLETS = 3;

    private final int maxWords;

    /** Result of validating a candidate summary, with structured error codes for repair prompts. */
    public record ValidationResult(String normalized, List<String> errors) {
        public ValidationResult {
            errors = errors != null ? List.copyOf(errors) : List.of();
        }

        public boolean valid() {
            return errors.isEmpty() && normalized != null;
        }
    }

    @Autowired
    public CiSummaryValidator(AiProperties properties) {
        this(properties != null ? properties.getCiSummary().getMaxSummaryWords() : DEFAULT_MAX_WORDS);
    }

    public CiSummaryValidator(int maxWords) {
        this.maxWords = maxWords > 0 ? maxWords : DEFAULT_MAX_WORDS;
    }

    /**
     * Validates and normalizes the raw output.
     *
     * @return normalized 3-bullet markdown summary
     * @throws AiMalformedOutputException if output does not conform to rules
     */
    public String validate(String rawOutput) {
        ValidationResult result = validateWithDetails(rawOutput);
        if (!result.valid()) {
            throw new AiMalformedOutputException(String.join("; ", result.errors()));
        }
        return result.normalized();
    }

    /**
     * Validates and returns either the normalized 3-bullet summary or the exact list of actionable
     * validator error messages.
     */
    public ValidationResult validateWithDetails(String rawOutput) {
        if (!StringUtils.hasText(rawOutput)) {
            return new ValidationResult(null, List.of("empty_output: CI summary answer is blank"));
        }

        List<String> bullets = new ArrayList<>();
        int emptyBullets = 0;
        for (String rawLine : rawOutput.lines().toList()) {
            String stripped = rawLine.strip();
            if ("-".equals(stripped) || "*".equals(stripped)) {
                emptyBullets++;
            } else if (stripped.startsWith("- ") || stripped.startsWith("* ")) {
                String body = stripped.substring(2).strip();
                if (body.isEmpty()) {
                    emptyBullets++;
                } else {
                    bullets.add("- " + body);
                }
            }
        }

        List<String> errors = new ArrayList<>();
        if (emptyBullets > 0) {
            errors.add("empty_bullet: CI summary contains " + emptyBullets + " empty bullet point(s)");
        }
        if (bullets.size() != REQUIRED_BULLETS) {
            errors.add("bullet_count_mismatch: CI summary must contain exactly " + REQUIRED_BULLETS
                    + " bullet points, found " + bullets.size());
        }

        String normalized = String.join("\n", bullets);
        int words = countWords(normalized);
        if (words > maxWords) {
            errors.add("word_limit_exceeded: CI summary exceeds word limit of " + maxWords
                    + " words (actual: " + words + ")");
        }

        return errors.isEmpty() ? new ValidationResult(normalized, List.of()) : new ValidationResult(null, errors);
    }

    /**
     * Counts content words in {@code text}, stripping any leading {@code "- "} or {@code "* "}
     * markdown bullet marker on each line so the bullet markers do not count toward the word limit.
     */
    public static int countWords(String text) {
        if (!StringUtils.hasText(text)) {
            return 0;
        }
        int total = 0;
        for (String line : text.lines().toList()) {
            String stripped = line.strip();
            if (stripped.startsWith("- ") || stripped.startsWith("* ")) {
                stripped = stripped.substring(2).strip();
            } else if ("-".equals(stripped) || "*".equals(stripped)) {
                stripped = "";
            }
            if (!stripped.isEmpty()) {
                total += stripped.split("\\s+").length;
            }
        }
        return total;
    }
}
