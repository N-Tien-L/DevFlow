package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectFilter;
import java.util.List;
import java.util.UUID;

/** What the rules made of a question. */
sealed interface Interpretation {

    /** @param changed fields that a follow-up replaced, added or dropped */
    record Filtered(ProjectFilter filter, List<String> changed) implements Interpretation {
    }

    record Changes() implements Interpretation {
    }

    /**
     * Whether an active sprint will finish. There may be no active sprint.
     *
     * @param sprints the active sprints the question may mean, empty when it named none
     */
    record Judgement(List<UUID> sprints) implements Interpretation {
    }

    record Choose(List<ProjectAnswer.Option> options) implements Interpretation {
    }

    record Missing(ProjectAnswer.Missing what) implements Interpretation {
    }

    /**
     * @param rest the words no rule could use, may be empty
     * @param why  what was wrong with the model's reading, {@code NONE} for the rules
     */
    record Unknown(String rest, Why why) implements Interpretation {
        Unknown(String rest) {
            this(rest, Why.NONE);
        }
    }

    /** Why the model's reading of a question could not be used. A small fixed set, so it is safe as a metric tag. */
    enum Why { NONE, OFF_TOPIC, UNKNOWN_VALUE, CONTRADICTORY, MALFORMED }
}
