package io.devflow.ai.internal.qa;

/**
 * Structured verdict from conditional Pass-2 NLI verification (T-082). Boxed {@link Boolean}
 * allows failing open when a non-native response omits {@code supported} or returns {@code null}.
 */
record NliVerificationResponse(Boolean supported, String reason) {
}
