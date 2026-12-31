package io.devflow.ai.api;

import java.time.Instant;
import java.util.List;

/**
 * The summary of a task that everybody who can see the task shares.
 *
 * @param state      NONE, READY or GENERATING. GENERATING can come with the older text, which stays readable
 * @param stale      the task changed after this text was made
 * @param overview   {@code null} without a text, as {@code createdAt} is
 */
public record SavedTaskSummary(State state, boolean stale, String overview, List<String> decisions,
        List<String> openQuestions, List<String> nextActions, Instant createdAt) {

    public enum State { NONE, READY, GENERATING }

    /** @param language of the text, part of its identity */
    public record Request(
            @jakarta.validation.constraints.NotNull
            @jakarta.validation.constraints.Pattern(regexp = "en|vi", message = "language must be en or vi")
            String language) {
    }
}
