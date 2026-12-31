package io.devflow.ai.internal.llm;

/** The AI capability issuing an LLM call; a bounded set so it is safe as a metric tag. */
public enum AiFeature {

    PROJECT_QA("qa"),
    TASK_BREAKDOWN("breakdown"),
    CI_SUMMARY("ci_summary"),
    CHAT("chat"),
    SUGGESTED_FIX("suggested_fix"),
    AI_CHECKLIST("ai_checklist"),
    TASK_SUMMARY("task_summary"),
    BOARD_DRAFT("board_draft"),
    PROJECT_FILTER("project_filter"),
    PROJECT_EXPLANATION("project_explanation");

    private final String tag;

    AiFeature(String tag) {
        this.tag = tag;
    }

    public String tag() {
        return tag;
    }
}
