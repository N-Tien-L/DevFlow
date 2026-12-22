package io.devflow.ai.internal.fix;

import java.util.List;
import org.springframework.lang.Nullable;

/**
 * The raw JSON answer the model is asked for when suggesting a remediation (T-060 D3).
 *
 * <p>Deliberately unvalidated: every cap is enforced by {@link SuggestedFixValidator}, which rejects the whole answer
 * instead of truncating it, and names only the failed rule so nothing from the model is logged.
 *
 * @param summary    short likely cause
 * @param steps      ordered remediation steps
 * @param diff       optional unified diff; never applied or executed by DevFlow
 * @param confidence {@code LOW}, {@code MEDIUM} or {@code HIGH}
 * @param caveats    optional caveats
 */
record SuggestedFixDraft(String summary, List<String> steps, @Nullable String diff, String confidence,
        @Nullable List<String> caveats) {
}
