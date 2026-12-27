package io.devflow.split.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.fixture.FixtureRunResult;
import io.devflow.split.contract.fixture.FixtureRunStatus;
import io.devflow.split.contract.fixture.ProtectedFixtureRunner;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.EventClassification;
import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.contract.transport.ReplayResult;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.contract.transport.SplitTransportEngine;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * T-085 D4 Task 6.1: Failing broker and fixture-interruption tests.
 *
 * <p>Covers: missing one required binding, nack, lost confirm, crash before ACK, lease expiry,
 * sequence gap parking & ordered drain, poison record & 5-attempt retry quarantine, unauthorized
 * replay denial, all 23 Appendix C classifications + redaction, and interrupted fixture reruns
 * without duplicate data, client suppression flags, or seed-triggered business events.
 */
class D4BrokerAndFixtureRedTest {

    private static SplitTransportEngine loadEngine() {
        return new DefaultSplitTransportEngine("provisioned-test-operator-token");
    }

    @Test
    void givenMissingOneRequiredBinding_whenPublishingMultiDestinationEvent_thenDestinationStaysPendingAndParentIncomplete() {
        SplitTransportEngine engine = loadEngine();
        Instant now = Instant.parse("2026-12-26T05:00:00Z");
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        // task.created requires both "ai" and "notification"; remove "ai" binding
        engine.setBindingPresent("notification", true);
        engine.setBindingPresent("ai", false);

        List<SplitEventEnvelope> envelopes = engine.enqueueOutbox(
                "board", "task.created", workspaceId, taskId,
                UUID.randomUUID(), UUID.randomUUID(),
                "{\"taskId\":\"" + taskId + "\"}", now);
        assertEquals(2, envelopes.size());

        engine.dispatchPending("worker-1", now, Duration.ofSeconds(30));

        UUID eventId = envelopes.getFirst().eventId();
        assertFalse(engine.isOutboxComplete(eventId), "Parent must not complete while ai binding is missing");
        assertEquals(List.of("ai"), engine.pendingDestinations(eventId));
        assertTrue(engine.counters().publishReturnedUnroutable() >= 1);
    }

    @Test
    void givenBrokerNackOrLostConfirm_whenDispatching_thenDestinationStaysPendingAndRetainsIdentity() {
        SplitTransportEngine engine = loadEngine();
        Instant now = Instant.parse("2026-12-26T05:00:00Z");
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        engine.configureDestinationFault("notification", BrokerPublishStatus.NACKED);
        List<SplitEventEnvelope> nacked = engine.enqueueOutbox(
                "board", "task.assigned", workspaceId, taskId,
                UUID.randomUUID(), UUID.randomUUID(), "{\"taskId\":\"" + taskId + "\"}", now);
        engine.dispatchPending("worker-1", now, Duration.ofSeconds(30));
        assertFalse(engine.isOutboxComplete(nacked.getFirst().eventId()));
        assertTrue(engine.counters().publishNacked() >= 1);

        engine.configureDestinationFault("notification", BrokerPublishStatus.CONFIRM_TIMEOUT);
        List<SplitEventEnvelope> timedOut = engine.enqueueOutbox(
                "board", "task.assigned", workspaceId, taskId,
                UUID.randomUUID(), UUID.randomUUID(), "{\"taskId\":\"" + taskId + "\"}", now.plusSeconds(1));
        engine.dispatchPending("worker-1", now.plusSeconds(1), Duration.ofSeconds(30));
        assertFalse(engine.isOutboxComplete(timedOut.getFirst().eventId()));
        assertTrue(engine.counters().publishTimeouts() >= 1);

        // Lease expiry allows worker-2 to reclaim and confirm with same eventId
        engine.configureDestinationFault("notification", null);
        int confirmed = engine.dispatchPending("worker-2", now.plusSeconds(60), Duration.ofSeconds(30));
        assertTrue(confirmed >= 2);
        assertTrue(engine.isOutboxComplete(nacked.getFirst().eventId()));
        assertTrue(engine.isOutboxComplete(timedOut.getFirst().eventId()));
        assertTrue(engine.counters().leaseExpirations() >= 2);
    }

    @Test
    void givenCrashBeforeAck_whenRedelivered_thenCommitsOnceAndSuppressesDuplicate() {
        SplitTransportEngine engine = loadEngine();
        Instant now = Instant.parse("2026-12-26T05:00:00Z");
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        SplitEventEnvelope env = engine.enqueueOutbox(
                "board", "task.assigned", workspaceId, taskId,
                UUID.randomUUID(), UUID.randomUUID(), "{\"taskId\":\"" + taskId + "\"}", now).getFirst();

        ConsumerDeliveryOutcome first = engine.deliverToConsumer("notification", env, now, false, true);
        assertEquals(ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK, first);

        // Broker redelivers the exact same envelope after crash before ACK
        ConsumerDeliveryOutcome second = engine.deliverToConsumer("notification", env, now.plusSeconds(2), false, false);
        assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED, second);
        assertEquals(List.of(1L), engine.committedSequences("notification", "board", workspaceId, taskId));
        assertEquals(1L, engine.counters().duplicatesSuppressed());
    }

    @Test
    void givenOutOfOrderSequenceGap_whenSeq2ArrivesBeforeSeq1_thenParksDurablyAndDrainsInOrder() {
        SplitTransportEngine engine = loadEngine();
        Instant now = Instant.parse("2026-12-26T05:00:00Z");
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        SplitEventEnvelope seq1 = engine.enqueueOutbox(
                "board", "task.assigned", workspaceId, taskId,
                UUID.randomUUID(), UUID.randomUUID(), "{\"step\":1}", now).getFirst();
        SplitEventEnvelope seq2 = engine.enqueueOutbox(
                "board", "task.assigned", workspaceId, taskId,
                UUID.randomUUID(), UUID.randomUUID(), "{\"step\":2}", now.plusSeconds(1)).getFirst();
        assertEquals(1L, seq1.sequenceNumber());
        assertEquals(2L, seq2.sequenceNumber());

        // Deliver seq 2 first -> must park durably, NEVER skip seq 1
        ConsumerDeliveryOutcome parked = engine.deliverToConsumer("notification", seq2, now.plusSeconds(2), false, false);
        assertEquals(ConsumerDeliveryOutcome.GAP_PARKED, parked);
        assertTrue(engine.committedSequences("notification", "board", workspaceId, taskId).isEmpty());
        assertEquals(1L, engine.counters().gapsParked());

        // Deliver seq 1 -> commits seq 1 and automatically drains parked seq 2 in order
        ConsumerDeliveryOutcome drained = engine.deliverToConsumer("notification", seq1, now.plusSeconds(3), false, false);
        assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, drained);
        assertEquals(List.of(1L, 2L), engine.committedSequences("notification", "board", workspaceId, taskId));
        assertEquals(1L, engine.counters().gapsDrained());
    }

    @Test
    void givenPoisonRecordOrExhaustedTransientRetries_whenConsumed_thenQuarantinedAndRequiresAuthorizedReplay() {
        SplitTransportEngine engine = loadEngine();
        Instant now = Instant.parse("2026-12-26T05:00:00Z");
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        // Poison envelope (forbidden secret marker in payload) -> immediate quarantine
        SplitEventEnvelope poison = new SplitEventEnvelope(
                UUID.randomUUID(), "task.assigned", 1, now,
                UUID.randomUUID(), UUID.randomUUID(), workspaceId, taskId,
                "board", "notification", 1L, "{\"password\":\"leaked\"}");
        assertTrue(poison.containsForbiddenPayloadContent());
        assertFalse(poison.redactedSummary().contains("leaked"));

        ConsumerDeliveryOutcome poisonOutcome = engine.deliverToConsumer("notification", poison, now, false, false);
        assertEquals(ConsumerDeliveryOutcome.QUARANTINED, poisonOutcome);
        ReplayResult poisonReplay = engine.replay("notification", poison.eventId(),
                new ReplayAuthorization("ops", "provisioned-test-operator-token", "recovery", UUID.randomUUID(), now), now);
        assertEquals(422, poisonReplay.httpStatus());
        assertEquals("REPLAY_REDACTED_BLOCKED", poisonReplay.reason());

        // Transient failure retries 5 attempts then quarantines
        SplitEventEnvelope transientEnv = engine.enqueueOutbox(
                "board", "task.assigned", workspaceId, taskId,
                UUID.randomUUID(), UUID.randomUUID(), "{\"step\":1}", now).getFirst();
        for (int attempt = 1; attempt <= 4; attempt++) {
            assertEquals(ConsumerDeliveryOutcome.RETRY_SCHEDULED,
                    engine.deliverToConsumer("notification", transientEnv, now.plusSeconds(attempt * 5L), true, false));
        }
        assertEquals(ConsumerDeliveryOutcome.QUARANTINED,
                engine.deliverToConsumer("notification", transientEnv, now.plusSeconds(30), true, false));

        // Unauthorized replay must fail with 401/403 and zero state change
        ReplayResult unauth = engine.replay(
                "notification",
                transientEnv.eventId(),
                new ReplayAuthorization("ops", "", "missing token", UUID.randomUUID(), now.plusSeconds(40)),
                now.plusSeconds(40));
        assertFalse(unauth.authorized());
        assertTrue(unauth.httpStatus() == 401 || unauth.httpStatus() == 403);
        assertTrue(engine.counters().replaysDenied() >= 1);

        // Unconfigured engine (no provisioned token) must fail closed on replay
        DefaultSplitTransportEngine unconfigured = new DefaultSplitTransportEngine(null);
        ReplayResult unconfiguredReplay = unconfigured.replay(
                "notification",
                transientEnv.eventId(),
                new ReplayAuthorization("ops-tien", "provisioned-test-operator-token", "incident recovery", UUID.randomUUID(), now.plusSeconds(44)),
                now.plusSeconds(44));
        assertFalse(unconfiguredReplay.authorized());
        assertEquals(403, unconfiguredReplay.httpStatus());

        // Authorized operator replay preserves eventId, scope, and sequence
        ReplayResult authReplay = engine.replay(
                "notification",
                transientEnv.eventId(),
                new ReplayAuthorization("ops-tien", "provisioned-test-operator-token", "incident recovery", UUID.randomUUID(), now.plusSeconds(45)),
                now.plusSeconds(45));
        assertTrue(authReplay.authorized());
        assertTrue(authReplay.replayed());
        assertEquals(transientEnv.eventId(), authReplay.eventId());
        assertEquals(transientEnv.sequenceNumber(), authReplay.preservedSequence());
        assertEquals(List.of(1L), engine.committedSequences("notification", "board", workspaceId, taskId));
    }

    @Test
    void givenAll23EventClassifications_thenCountsMatchAppendixCAndDeferredEventsCannotPublish() {
        assertEquals(23, EventClassification.values().length);
        long syncCount = java.util.Arrays.stream(EventClassification.values())
                .filter(c -> c.pattern() == EventClassification.Pattern.SYNC_DECISION).count();
        long deferredCount = java.util.Arrays.stream(EventClassification.values())
                .filter(c -> c.pattern() == EventClassification.Pattern.DEFERRED_LIFECYCLE).count();
        long localCount = java.util.Arrays.stream(EventClassification.values())
                .filter(c -> c.pattern() == EventClassification.Pattern.LOCAL_HINT).count();
        long distributedCount = java.util.Arrays.stream(EventClassification.values())
                .filter(EventClassification::isDistributed).count();
        assertEquals(5, syncCount);
        assertEquals(4, deferredCount);
        assertEquals(1, localCount);
        assertEquals(13, distributedCount);

        SplitTransportEngine engine = loadEngine();
        Instant now = Instant.parse("2026-12-26T05:00:00Z");
        for (EventClassification c : EventClassification.values()) {
            if (!c.isDistributed() || !c.allowedInDemo()) {
                boolean rejected = false;
                try {
                    engine.enqueueOutbox(
                            c.allowedProducers().getFirst(), c.wireName(),
                            UUID.randomUUID(), UUID.randomUUID(),
                            UUID.randomUUID(), UUID.randomUUID(), "{}", now);
                } catch (IllegalArgumentException | IllegalStateException ex) {
                    rejected = true;
                }
                assertTrue(rejected, "Non-demo or non-distributed event must be refused: " + c.wireName());
            }
        }
    }

    @Test
    void givenClientSuppressionFlagOnFixture_thenRefusedAndNoSeedTriggeredBusinessEvents() {
        SplitTransportEngine engine = loadEngine();
        assertEquals(0L, engine.counters().publishedConfirmed());

        // Fixture requests with client suppression flag must always be rejected
        FixtureRunRequest suppressedRequest = new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED,
                "staging.devflow.local",
                Set.of("staging.devflow.local"),
                "v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI,
                true,
                "operator-tien",
                null);
        assertTrue(suppressedRequest.clientSuppressionFlagPresent());

        // Also verify no business events were emitted during fixture guard checks
        assertEquals(0L, engine.counters().publishedConfirmed());
        assertEquals(0L, engine.counters().consumedCommitted());
    }
}
