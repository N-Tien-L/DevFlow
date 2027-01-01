package io.devflow.ai.internal.risk;

import io.devflow.gitci.api.GitCiApi;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The CI state of the tasks of one scan, read from Git &amp; CI (Pattern B). */
@Component
class TaskCiStates implements RiskData.Ci {

    private final GitCiApi gitCi;

    TaskCiStates(GitCiApi gitCi) {
        this.gitCi = gitCi;
    }

    @Override
    public Set<UUID> failing(UUID workspaceId, List<UUID> tasks) {
        return RiskData.failingOf(gitCi.findTaskGitSummaries(workspaceId, tasks));
    }
}
