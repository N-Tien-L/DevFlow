package io.devflow.ai.internal.ask;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * What the model reads out of a question. Names stay names here: only code knows the people, sprints and labels.
 *
 * @param intent LIST, CHANGES, SPRINT_OUTLOOK or OTHER
 * @param person a name, {@code me} or {@code none}
 * @param sprint a name, {@code current} or {@code none}
 */
@JsonIgnoreProperties(ignoreUnknown = true)
record AskedFilter(String intent, String person, String status, String priority, String due, String sprint, String code,
        Boolean blocked, Boolean completedLast7Days, String label, String text) {
}
