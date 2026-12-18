package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent.Decision;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** T-064 Pattern C write fence contract tests for the AI module. */
class AiWorkspaceWriteFenceTest {

    private final List<WorkspaceWriteAccessRequestedEvent> published = new ArrayList<>();

    private AiWorkspaceWriteFence fence(Consumer<WorkspaceWriteAccessRequestedEvent> listener) {
        return new AiWorkspaceWriteFence(event -> {
            WorkspaceWriteAccessRequestedEvent request = (WorkspaceWriteAccessRequestedEvent) event;
            published.add(request);
            listener.accept(request);
        });
    }

    private AiWorkspaceWriteFence fence() {
        return fence(request -> { });
    }

    @Test
    void grantsOnlyOnSingleGrantedDecision() {
        UUID workspaceId = UUID.randomUUID();
        AiWorkspaceWriteFence fence = fence(request -> request.recordDecision(true));

        fence.require(workspaceId);

        assertThat(published).hasSize(1);
        assertThat(published.getFirst().workspaceId()).isEqualTo(workspaceId);
        assertThat(published.getFirst().decision()).isEqualTo(Decision.GRANTED);
        assertThat(published.getFirst().isGranted()).isTrue();
    }

    @Test
    void deniesWhenAuthRecordsDenied() {
        UUID workspaceId = UUID.randomUUID();
        AiWorkspaceWriteFence fence = fence(request -> request.recordDecision(false));

        assertThatThrownBy(() -> fence.require(workspaceId))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class)
                .hasMessage("Workspace write access is unavailable.");
        assertThat(published).hasSize(1);
        assertThat(published.getFirst().decision()).isEqualTo(Decision.DENIED);
    }

    @Test
    void deniesWhenNoListenerResolvesRequest() {
        UUID workspaceId = UUID.randomUUID();
        AiWorkspaceWriteFence fence = fence();

        assertThatThrownBy(() -> fence.require(workspaceId))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);
        assertThat(published).hasSize(1);
        assertThat(published.getFirst().decision()).isEqualTo(Decision.PENDING);
    }

    @Test
    void deniesWhenMultipleListenersProduceAmbiguousDecision() {
        UUID workspaceId = UUID.randomUUID();
        AiWorkspaceWriteFence fence = fence(request -> {
            request.recordDecision(true);
            request.recordDecision(true);
        });

        assertThatThrownBy(() -> fence.require(workspaceId))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);
        assertThat(published).hasSize(1);
        assertThat(published.getFirst().decision()).isEqualTo(Decision.AMBIGUOUS);
        assertThat(published.getFirst().responseCount()).isEqualTo(2);
    }

    @Test
    void deniesNullWorkspaceWithoutPublishingRequest() {
        AiWorkspaceWriteFence fence = fence();

        assertThatThrownBy(() -> fence.require(null))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);
        assertThat(published).isEmpty();
    }
}
