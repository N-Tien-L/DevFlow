package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectFilter;
import java.util.List;

/** What the rules made of a question. */
sealed interface Interpretation {

    /** @param changed fields that a follow-up replaced, added or dropped */
    record Filtered(ProjectFilter filter, List<String> changed) implements Interpretation {
    }

    record Changes() implements Interpretation {
    }

    /** Whether the active sprint will finish. There may be no active sprint. */
    record Judgement() implements Interpretation {
    }

    record Choose(List<ProjectAnswer.Option> options) implements Interpretation {
    }

    record Missing(ProjectAnswer.Missing what) implements Interpretation {
    }

    /** @param rest the words no rule could use, may be empty */
    record Unknown(String rest) implements Interpretation {
    }
}
