package io.devflow.common.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.common.event.WorkspaceErasureRequestedEvent.Participant;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent.Decision;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WorkspaceLifecycleEventsTest {

    @Test
    void writeAccessEventStartsPendingAndFailsClosedOnDuplicateDecision() {
        WorkspaceWriteAccessRequestedEvent event = new WorkspaceWriteAccessRequestedEvent(UUID.randomUUID());
        assertEquals(EventTypes.WORKSPACE_WRITE_ACCESS_REQUESTED, event.eventType());
        assertEquals(Decision.PENDING, event.decision());
        assertFalse(event.isGranted());

        event.recordDecision(true);
        assertEquals(Decision.GRANTED, event.decision());
        assertTrue(event.isGranted());
        assertEquals(1, event.responseCount());

        // Second listener breaks single-owner invariant -> AMBIGUOUS (fail closed).
        event.recordDecision(true);
        assertEquals(Decision.AMBIGUOUS, event.decision());
        assertFalse(event.isGranted());
        assertEquals(2, event.responseCount());
    }

    @Test
    void writeAccessEventDeniedIsNotGranted() {
        WorkspaceWriteAccessRequestedEvent event = new WorkspaceWriteAccessRequestedEvent(UUID.randomUUID());
        event.recordDecision(false);
        assertEquals(Decision.DENIED, event.decision());
        assertFalse(event.isGranted());
    }

    @Test
    void erasureEventRequiresAllFourParticipantsExactlyOnce() {
        Instant now = Instant.parse("2026-12-16T00:00:00Z");
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(UUID.randomUUID(), now);
        assertEquals(EventTypes.WORKSPACE_ERASURE_REQUESTED, event.eventType());
        assertFalse(event.isComplete());
        assertEquals(Set.of(Participant.values()), event.missingParticipants());

        event.acknowledge(Participant.BOARD);
        event.acknowledge(Participant.GITCI);
        event.acknowledge(Participant.AI);
        assertFalse(event.isComplete());
        assertEquals(Set.of(Participant.NOTIFICATION), event.missingParticipants());

        event.acknowledge(Participant.NOTIFICATION);
        assertTrue(event.isComplete());
        assertTrue(event.missingParticipants().isEmpty());
        assertTrue(event.duplicatedParticipants().isEmpty());

        // Duplicate acknowledgement marks event incomplete (fail closed).
        event.acknowledge(Participant.BOARD);
        assertFalse(event.isComplete());
        assertEquals(Set.of(Participant.BOARD), event.duplicatedParticipants());
    }
}
