package io.devflow.ai.internal.analysis;

import io.devflow.common.event.CiAnalysisFinishedEvent;

/** Called inside the transaction that ends a run: the monolith publishes, the split writes its outbox. */
@FunctionalInterface
public interface CiAnalysisEvents {
    void finished(CiAnalysisFinishedEvent event);
}
