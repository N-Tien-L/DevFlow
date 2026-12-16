package io.devflow.ai.api;

/**
 * How sure the AI assistant is that a {@link SuggestedFix} would resolve the failure. Display-only: it never
 * changes behaviour and is not a trust signal (PRODUCT_SPEC.md Section 5.2a; T-060 D3).
 */
public enum SuggestedFixConfidence {
    LOW,
    MEDIUM,
    HIGH
}
