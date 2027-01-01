package io.devflow.ai.internal.support;

import io.devflow.gitci.api.CiFailureInfo;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.ProjectGitFacts;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Stands in for the Git &amp; CI module's {@link GitCiApi} in ai-impl slice tests: linked failed attempts and task
 * Git/CI summaries per {@code (workspaceId, taskId)} from memory, plus failure injection and read counters.
 */
@Component
public class TestGitCiDirectory implements GitCiApi {

    private final Map<String, TaskFailedCiAttempt> latest = new ConcurrentHashMap<>();
    private final Map<String, TaskFailedCiAttempt> linked = new ConcurrentHashMap<>();
    private final Map<String, TaskGitSummary> gitSummaries = new ConcurrentHashMap<>();
    private final Map<UUID, ProjectGitFacts> projectGitFacts = new ConcurrentHashMap<>();
    private final AtomicInteger reads = new AtomicInteger();
    private final AtomicInteger summaryReads = new AtomicInteger();
    private final AtomicInteger projectGitReads = new AtomicInteger();
    private volatile RuntimeException failure;

    public void setLatestFailedAttempt(UUID workspaceId, UUID taskId, TaskFailedCiAttempt attempt) {
        latest.put(key(workspaceId, taskId), attempt);
    }

    public void setLinkedFailedAttempt(UUID workspaceId, UUID taskId, String pipelineId,
            TaskFailedCiAttempt attempt) {
        linked.put(key(workspaceId, taskId) + "/" + pipelineId, attempt);
    }

    public void setTaskGitSummary(UUID workspaceId, TaskGitSummary summary) {
        gitSummaries.put(key(workspaceId, summary.taskId()), summary);
    }

    public void setProjectGitFacts(UUID workspaceId, ProjectGitFacts facts) {
        projectGitFacts.put(workspaceId, facts);
    }

    public void clear() {
        latest.clear();
        linked.clear();
        gitSummaries.clear();
        projectGitFacts.clear();
        failure = null;
        reads.set(0);
        summaryReads.set(0);
        projectGitReads.set(0);
    }

    /** Every attempt or summary read throws, so tests can prove a dependency failure behaves safely. */
    public void failReads(RuntimeException cause) {
        this.failure = cause;
    }

    public int reads() {
        return reads.get();
    }

    public int summaryReads() {
        return summaryReads.get();
    }

    public int projectGitReads() {
        return projectGitReads.get();
    }

    @Override
    public ProjectGitFacts findProjectGitFacts(UUID workspaceId) {
        projectGitReads.incrementAndGet();
        RuntimeException broken = failure;
        if (broken != null) {
            throw broken;
        }
        ProjectGitFacts facts = projectGitFacts.get(workspaceId);
        return facts != null ? facts : new ProjectGitFacts(true, List.of());
    }

    @Override
    public Optional<TaskFailedCiAttempt> findLatestFailedAttemptForTask(UUID workspaceId, UUID taskId) {
        reads.incrementAndGet();
        RuntimeException broken = failure;
        if (broken != null) {
            throw broken;
        }
        return Optional.ofNullable(latest.get(key(workspaceId, taskId)));
    }

    @Override
    public Optional<TaskFailedCiAttempt> findLinkedFailedAttemptForTask(UUID workspaceId, UUID taskId,
            String pipelineId) {
        reads.incrementAndGet();
        RuntimeException broken = failure;
        if (broken != null) {
            throw broken;
        }
        if (pipelineId == null || pipelineId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(linked.get(key(workspaceId, taskId) + "/" + pipelineId));
    }

    @Override
    public TaskGitSummaryBatchResponse findTaskGitSummaries(UUID workspaceId, List<UUID> taskIds) {
        summaryReads.incrementAndGet();
        RuntimeException broken = failure;
        if (broken != null) {
            throw broken;
        }
        if (workspaceId == null || taskIds == null || taskIds.isEmpty()) {
            return new TaskGitSummaryBatchResponse(workspaceId, List.of());
        }
        if (taskIds.size() > 50) {
            throw new IllegalArgumentException("At most 50 taskIds are supported");
        }
        List<TaskGitSummary> items = new ArrayList<>();
        for (UUID taskId : taskIds) {
            TaskGitSummary summary = gitSummaries.get(key(workspaceId, taskId));
            if (summary != null) {
                items.add(summary);
            }
        }
        return new TaskGitSummaryBatchResponse(workspaceId, items);
    }

    @Override
    @Deprecated
    public Optional<CiFailureInfo> findFailure(String pipelineId) {
        throw new UnsupportedOperationException("CI log reads require the typed, workspace-scoped event");
    }

    private static String key(UUID workspaceId, UUID taskId) {
        return workspaceId + "/" + taskId;
    }
}
