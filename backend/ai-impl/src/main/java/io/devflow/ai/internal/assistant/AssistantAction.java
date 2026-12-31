package io.devflow.ai.internal.assistant;

/** The actions of the assistant. Each instruction lives here, so that a client can only name one. */
enum AssistantAction {

    CREATE_CHECKLIST("CHECKLIST", null),
    EXPLAIN_MORE("TEXT", "Explain the CI failure of this task in more detail than the summary: what the error means, "
            + "why it likely happens and how to confirm it."),
    DRAFT_FIX("FIX", "Draft the record of how this failure was solved, for the team to reuse. sign: the short error "
            + "text by which the failure is recognized. cause: why it happened. summary: what was done or has to be "
            + "done to solve it. reference: a commit, pull request or file named in the data, or null. Use only what "
            + "the data and the conversation say."),
    SUMMARIZE_CHANGES("TEXT", "Summarize the changes linked to this task: commits, pull request and CI results."),
    SUMMARIZE_TASK("TEXT", null),
    WHAT_BLOCKS("TEXT", "Say what still blocks this task from being done, based on its status, comments and CI. "
            + "If the data shows nothing that blocks it, say so."),
    DRAFT_COMMENT("COMMENT", "Draft a short update comment on this task for teammates, in the voice of its "
            + "developer. Claim nothing that the data does not show.");

    private final String kind;
    private final String instruction;

    AssistantAction(String kind, String instruction) {
        this.kind = kind;
        this.instruction = instruction;
    }

    String kind() {
        return kind;
    }

    /** Null for the two actions that other AI features answer. */
    String instruction() {
        return instruction;
    }
}
