package io.devflow.ai.api;

import java.util.List;
import java.util.UUID;

/** The analysis states of several failed runs of one workspace. A run that AI knows nothing about is left out. */
public record CiAnalysisStates(List<Item> items) {

    public record Item(UUID pipelineId, String state, String reason, String summaryMarkdown) {}
}
