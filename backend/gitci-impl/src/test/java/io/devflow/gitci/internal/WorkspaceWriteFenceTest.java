package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent.Decision;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** T-064 Pattern C write fence contract tests. */
class WorkspaceWriteFenceTest {

    private final List<WorkspaceWriteAccessRequestedEvent> published = new ArrayList<>();

    private WorkspaceWriteFence fence(Consumer<WorkspaceWriteAccessRequestedEvent> listener) {
        return new WorkspaceWriteFence(event -> {
            WorkspaceWriteAccessRequestedEvent request = (WorkspaceWriteAccessRequestedEvent) event;
            published.add(request);
            listener.accept(request);
        });
    }

    private WorkspaceWriteFence fence() {
        return fence(request -> { });
    }

    @Test
    void grantsOnlyOnSingleGrantedDecision() {
        UUID workspaceId = UUID.randomUUID();
        WorkspaceWriteFence fence = fence(request -> request.recordDecision(true));

        fence.require(workspaceId);

        assertThat(published).hasSize(1);
        assertThat(published.getFirst().workspaceId()).isEqualTo(workspaceId);
        assertThat(published.getFirst().decision()).isEqualTo(Decision.GRANTED);
        assertThat(published.getFirst().isGranted()).isTrue();
    }

    @Test
    void deniesWhenAuthRecordsDenied() {
        UUID workspaceId = UUID.randomUUID();
        WorkspaceWriteFence fence = fence(request -> request.recordDecision(false));

        assertThatThrownBy(() -> fence.require(workspaceId))
                .isInstanceOf(WorkspaceWriteDeniedException.class)
                .hasMessage("Workspace write access is unavailable.");
        assertThat(published).hasSize(1);
        assertThat(published.getFirst().decision()).isEqualTo(Decision.DENIED);
    }

    @Test
    void deniesWhenNoListenerResolvesRequest() {
        UUID workspaceId = UUID.randomUUID();
        WorkspaceWriteFence fence = fence();

        assertThatThrownBy(() -> fence.require(workspaceId))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(published).hasSize(1);
        assertThat(published.getFirst().decision()).isEqualTo(Decision.PENDING);
    }

    @Test
    void deniesWhenMultipleListenersProduceAmbiguousDecision() {
        UUID workspaceId = UUID.randomUUID();
        WorkspaceWriteFence fence = fence(request -> {
            request.recordDecision(true);
            request.recordDecision(true);
        });

        assertThatThrownBy(() -> fence.require(workspaceId))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(published).hasSize(1);
        assertThat(published.getFirst().decision()).isEqualTo(Decision.AMBIGUOUS);
        assertThat(published.getFirst().responseCount()).isEqualTo(2);
    }

    @Test
    void deniesNullWorkspaceWithoutPublishingRequest() {
        WorkspaceWriteFence fence = fence();

        assertThatThrownBy(() -> fence.require(null))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(published).isEmpty();
    }

    @Test
    void fencesMultipleWorkspacesInDeterministicDeduplicatedOrder() {
        UUID first = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID second = UUID.fromString("00000000-0000-4000-8000-000000000002");
        WorkspaceWriteFence fence = fence(request -> request.recordDecision(true));

        fence.requireAll(List.of(second, first, second, first));

        assertThat(published).extracting(WorkspaceWriteAccessRequestedEvent::workspaceId)
                .containsExactly(first, second);
        assertThat(published).allMatch(WorkspaceWriteAccessRequestedEvent::isGranted);
    }

    @Test
    void legacyCompatibilityFenceGrantsNormalWrites() {
        WorkspaceWriteFence fence = WorkspaceWriteFence.legacyBackwardCompatible();

        fence.require(UUID.randomUUID());
        fence.requireAll(List.of(UUID.randomUUID(), UUID.randomUUID()));
    }
}
