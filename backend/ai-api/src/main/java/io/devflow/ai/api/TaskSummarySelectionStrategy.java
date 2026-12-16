package io.devflow.ai.api;

/** How comments were chosen when assembling the card summary prompt. */
public enum TaskSummarySelectionStrategy {
    /** All valid comments fit within the count and prompt character budgets. */
    ALL,
    /** Comments exceeded the count or character budget; the newest comments that fit were selected. */
    NEWEST_FIRST
}
