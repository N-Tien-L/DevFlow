package io.devflow.ai.api;

/** Which redesigned AI features are on, so that the client shows the matching screens. */
public record AiFeatures(boolean projectAsk, boolean taskHelp, boolean planning, boolean riskLabels) {
}
