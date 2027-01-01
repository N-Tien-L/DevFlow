package io.devflow.ai.internal.fix;

import java.util.List;
import org.springframework.lang.Nullable;

/**
 * The raw JSON answer about a failed run with evidence (ci-failure-levels D3). {@link CiDiagnosisCheck} limits it and
 * decides what of it may stay. {@code evidence} and {@code places} are IDs of facts, never text from the log.
 */
record CiDiagnosisDraft(String level, String cause, List<String> evidence, List<String> places,
        List<Hypothesis> hypotheses, List<String> steps, @Nullable String command, @Nullable String verify,
        List<String> missing) {

    record Hypothesis(String text, List<String> evidence, String check) {
    }
}
