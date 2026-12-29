package io.devflow.ai.api;

import java.time.Instant;

/**
 * Privacy-safe Git and CI summary projected into {@link TaskSummaryProposal} by the AI module from {@code gitci-api}.
 * Lives in {@code ai-api} so {@code ai-api} depends only on {@code :common}.
 */
public record TaskSummaryGitContext(
        int commitCount,
        String latestCommitShortSha,
        String latestCommitMessagePreview,
        Instant latestCommitAt,
        int prCount,
        int openPrCount,
        Integer primaryPrNumber,
        String primaryPrTitle,
        String primaryPrStatus,
        String ciStatus,
        String ciConclusion,
        boolean ciStaleForLatestCommit) {
}
