package io.devflow.gitci.api;

import java.util.List;

/**
 * Pull requests and CI of every task that has a linked commit or pull request.
 *
 * @param complete false when the workspace has more linked tasks than one answer holds
 */
public record ProjectGitFacts(boolean complete, List<TaskGitSummary> tasks) {
}
