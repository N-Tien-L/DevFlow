package io.devflow.ai.internal.support;

import io.devflow.gitci.api.CiFailureInfo;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Stands in for the Git &amp; CI module's {@link GitCiApi} in ai-impl slice tests: linked failed attempts per
 * {@code (workspaceId, taskId)} from memory, plus a way to make reads fail and a counter so tests can prove the
 * membership check runs before any GitCI interaction.
 */
@Component
public class TestGitCiDirectory implements GitCiApi {

    private final Map<String, TaskFailedCiAttempt> latest = new ConcurrentHashMap<>();
    private final Map<String, TaskFailedCiAttempt> linked = new ConcurrentHashMap<>();
    private final AtomicInteger reads = new AtomicInteger();
    private volatile RuntimeException failure;

    public void setLatestFailedAttempt(UUID workspaceId, UUID taskId, TaskFailedCiAttempt attempt) {
        latest.put(key(workspaceId, taskId), attempt);
    }

    public void setLinkedFailedAttempt(UUID workspaceId, UUID taskId, String pipelineId,
            TaskFailedCiAttempt attempt) {
        linked.put(key(workspaceId, taskId) + "/" + pipelineId, attempt);
    }

    public void clear() {
        latest.clear();
        linked.clear();
        failure = null;
        reads.set(0);
    }

    /** Every attempt read throws, so tests can prove a dependency failure fails closed. */
    public void failReads(RuntimeException cause) {
        this.failure = cause;
    }

    public int reads() {
        return reads.get();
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
    @Deprecated
    public Optional<CiFailureInfo> findFailure(String pipelineId) {
        throw new UnsupportedOperationException("CI log reads require the typed, workspace-scoped event");
    }

    private static String key(UUID workspaceId, UUID taskId) {
        return workspaceId + "/" + taskId;
    }
}
