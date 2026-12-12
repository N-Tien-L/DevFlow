package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import io.devflow.auth.api.AuthApi;
import io.devflow.common.event.EventTypes;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class GitActorResolverTest {
    private final AuthApi auth = mock(AuthApi.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final GitActorResolver resolver = new GitActorResolver(auth, metrics);
    private final UUID workspace = UUID.randomUUID(), user = UUID.randomUUID();

    private double count(String outcome) {
        var counter = metrics.find("devflow.gitci.actor_resolution").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test void linkedWorkspaceMemberIsResolved() {
        when(auth.findUserIdByGitHubId(42)).thenReturn(Optional.of(user));
        when(auth.isWorkspaceMember(user, workspace)).thenReturn(true);
        assertThat(resolver.resolve(EventTypes.GIT_PR_MERGED, 42L, workspace, new GitActorResolver.Cache())).isEqualTo(user);
        assertThat(count("resolved")).isEqualTo(1);
    }

    @Test void unlinkedSenderIsNull() {
        when(auth.findUserIdByGitHubId(42)).thenReturn(Optional.empty());
        assertThat(resolver.resolve(EventTypes.GIT_PR_OPENED, 42L, workspace, new GitActorResolver.Cache())).isNull();
        assertThat(count("unlinked")).isEqualTo(1);
    }

    @Test void linkedUserOutsideTheWorkspaceIsNull() {
        when(auth.findUserIdByGitHubId(42)).thenReturn(Optional.of(user));
        when(auth.isWorkspaceMember(user, workspace)).thenReturn(false);
        assertThat(resolver.resolve(EventTypes.GIT_PR_OPENED, 42L, workspace, new GitActorResolver.Cache())).isNull();
        assertThat(count("not_member")).isEqualTo(1);
    }

    @Test void rowWithoutASenderIsCountedAsBotAndNeverCallsAuth() {
        assertThat(resolver.resolve(EventTypes.GIT_PR_OPENED, null, workspace, new GitActorResolver.Cache())).isNull();
        assertThat(count("bot")).isEqualTo(1);
        verifyNoInteractions(auth);
    }

    @Test void lookupFailureDegradesToNullAndCountsError(CapturedOutput output) {
        when(auth.findUserIdByGitHubId(987654321L)).thenThrow(new IllegalStateException("db down for 987654321"));
        assertThat(resolver.resolve(EventTypes.GIT_PR_MERGED, 987654321L, workspace, new GitActorResolver.Cache()))
                .isNull();
        assertThat(count("error")).isEqualTo(1);
        // The GitHub sender id is never logged, not even through the exception message.
        assertThat(output.getAll()).contains("Git actor resolution failed").doesNotContain("987654321");
    }

    @Test void membershipFailureDegradesToNullAndCountsError() {
        when(auth.findUserIdByGitHubId(42)).thenReturn(Optional.of(user));
        when(auth.isWorkspaceMember(user, workspace)).thenThrow(new IllegalStateException("db down"));
        assertThat(resolver.resolve(EventTypes.GIT_PR_MERGED, 42L, workspace, new GitActorResolver.Cache())).isNull();
        assertThat(count("error")).isEqualTo(1);
    }

    @Test void commitRowsAreNotAttributedAndRecordNoMetric() {
        assertThat(resolver.resolve(EventTypes.GIT_COMMIT_LINKED, 42L, workspace, new GitActorResolver.Cache())).isNull();
        assertThat(metrics.find("devflow.gitci.actor_resolution").counters()).isEmpty();
        verifyNoInteractions(auth);
    }

    @Test void batchCacheIsKeyedBySenderAndWorkspace() {
        var otherWorkspace = UUID.randomUUID();
        when(auth.findUserIdByGitHubId(42)).thenReturn(Optional.of(user));
        when(auth.isWorkspaceMember(user, workspace)).thenReturn(true);
        when(auth.isWorkspaceMember(user, otherWorkspace)).thenReturn(false);
        var cache = new GitActorResolver.Cache();
        assertThat(resolver.resolve(EventTypes.GIT_PR_OPENED, 42L, workspace, cache)).isEqualTo(user);
        assertThat(resolver.resolve(EventTypes.GIT_PR_MERGED, 42L, workspace, cache)).isEqualTo(user);
        assertThat(resolver.resolve(EventTypes.GIT_PR_MERGED, 42L, otherWorkspace, cache)).isNull();
        verify(auth, times(2)).findUserIdByGitHubId(42);
        verify(auth, times(1)).isWorkspaceMember(user, workspace);
        assertThat(count("resolved")).isEqualTo(2);
        assertThat(count("not_member")).isEqualTo(1);
    }

    @Test void aNewBatchSeesALinkCreatedLater() {
        when(auth.findUserIdByGitHubId(42)).thenReturn(Optional.empty(), Optional.of(user));
        when(auth.isWorkspaceMember(user, workspace)).thenReturn(true);
        assertThat(resolver.resolve(EventTypes.GIT_PR_OPENED, 42L, workspace, new GitActorResolver.Cache())).isNull();
        assertThat(resolver.resolve(EventTypes.GIT_PR_OPENED, 42L, workspace, new GitActorResolver.Cache())).isEqualTo(user);
    }
}
