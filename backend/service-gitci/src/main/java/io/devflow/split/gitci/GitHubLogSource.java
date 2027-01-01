package io.devflow.split.gitci;

import io.devflow.gitci.internal.GitHubActionsLogs;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Downloads from GitHub for the repositories that have a token. Every other repository keeps the local files. */
public final class GitHubLogSource implements GitCiLogFetchAndOutboxWorker.GitCiLogFetcher {
    private final GitHubActionsLogs github;
    private final GitCiLogFetchAndOutboxWorker.GitCiLogFetcher localFiles;

    public GitHubLogSource(GitHubActionsLogs github, GitCiLogFetchAndOutboxWorker.GitCiLogFetcher localFiles) {
        this.github = github;
        this.localFiles = localFiles;
    }

    @Override
    public String fetchRawLog(UUID repositoryId, String remoteRepoId, String providerRunId, int runAttempt,
            String commitSha) throws Exception {
        return localFiles.fetchRawLog(repositoryId, remoteRepoId, providerRunId, runAttempt, commitSha);
    }

    @Override
    public GitHubActionsLogs.Log fetch(GitHubActionsLogs.Run run, List<String> secrets, BooleanSupplier live) throws Exception {
        return github.covers(run.repositoryId(), run.remoteRepoId())
                ? github.download(run, secrets, live) : localFiles.fetch(run, secrets, live);
    }
}
