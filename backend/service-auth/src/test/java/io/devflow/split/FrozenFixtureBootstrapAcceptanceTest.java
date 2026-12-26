package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureParticipantManifest;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.fixture.FixtureRunResult;
import io.devflow.split.contract.fixture.FixtureRunStatus;
import io.devflow.split.contract.fixture.ProtectedFixtureRunner;
import java.util.ServiceLoader;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * FROZEN ACCEPTANCE TEST (T-085 D3 — Task 4.3).
 * Locked by SHA-256 manifest before Wave 1 dispatch. DO NOT MODIFY.
 */
class FrozenFixtureBootstrapAcceptanceTest {

    private static ProtectedFixtureRunner loadRunner() {
        return ServiceLoader.load(ProtectedFixtureRunner.class)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "ProtectedFixtureRunner SPI provider must be registered in service-auth"));
    }

    @Test
    void givenProductionOrUnknownEnvironment_whenRunningBootstrap_thenRefusesBeforeAnyWrite() {
        // Given
        ProtectedFixtureRunner runner = loadRunner();
        FixtureRunRequest prodReq = new FixtureRunRequest(
                FixtureEnvironment.PRODUCTION, "prod-primary", Set.of("prod-primary"),
                "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-tien", null);
        FixtureRunRequest unknownReq = new FixtureRunRequest(
                FixtureEnvironment.UNKNOWN, "unknown-env", Set.of("unknown-env"),
                "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-tien", null);

        // When
        FixtureRunResult prodResult = runner.runAuthBootstrap(prodReq);
        FixtureRunResult unknownResult = runner.runAuthBootstrap(unknownReq);

        // Then
        assertEquals(FixtureRunStatus.REFUSED_PRODUCTION_TARGET, prodResult.status());
        assertNull(prodResult.manifest());
        assertEquals(0, prodResult.businessEventsEmitted());
        assertEquals(0, prodResult.outboundEmailsSent());

        assertEquals(FixtureRunStatus.REFUSED_PRODUCTION_TARGET, unknownResult.status());
        assertNull(unknownResult.manifest());
    }

    @Test
    void givenUnlistedTargetOrNonCliOrSuppressionFlag_whenRunningBootstrap_thenRefuses() {
        // Given
        ProtectedFixtureRunner runner = loadRunner();

        // When
        FixtureRunResult unlisted = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "other-db", Set.of("devflow-local-demo"),
                "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-tien", null));
        FixtureRunResult viaHttp = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "devflow-local-demo", Set.of("devflow-local-demo"),
                "v1", FixtureInvocationMode.HTTP_REQUEST, false, "op-tien", null));
        FixtureRunResult withSuppressionFlag = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "devflow-local-demo", Set.of("devflow-local-demo"),
                "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, true, "op-tien", null));

        // Then
        assertEquals(FixtureRunStatus.REFUSED_UNLISTED_TARGET, unlisted.status());
        assertEquals(FixtureRunStatus.REFUSED_INVALID_INVOCATION, viaHttp.status());
        assertEquals(FixtureRunStatus.REFUSED_CLIENT_SUPPRESSION_FLAG, withSuppressionFlag.status());
    }

    @Test
    void givenAllowlistedIsolatedTarget_whenRunningBootstrapTwice_thenIdempotentWithTwoMembersOutsiderAndPreboundIds() {
        // Given
        ProtectedFixtureRunner runner = loadRunner();
        FixtureRunRequest request = new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "devflow-local-demo", Set.of("devflow-local-demo"),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-tien", null);

        // When
        FixtureRunResult first = runner.runAuthBootstrap(request);
        FixtureRunResult second = runner.runAuthBootstrap(request);

        // Then
        assertEquals(FixtureRunStatus.COMPLETED, first.status());
        assertEquals(FixtureRunStatus.COMPLETED, second.status());
        assertEquals(0, first.businessEventsEmitted());
        assertEquals(0, first.outboundEmailsSent());
        assertEquals(0, second.businessEventsEmitted());
        assertEquals(0, second.outboundEmailsSent());

        FixtureParticipantManifest m1 = first.manifest();
        FixtureParticipantManifest m2 = second.manifest();
        assertNotNull(m1);
        assertNotNull(m2);
        assertNotNull(m1.workspaceAId());
        assertNotNull(m1.workspaceBId());
        assertNotEquals(m1.workspaceAId(), m1.workspaceBId());
        assertNotNull(m1.ownerUserId());
        assertNotNull(m1.memberUserId());
        assertNotNull(m1.outsiderUserId());
        assertNotEquals(m1.ownerUserId(), m1.memberUserId());
        assertNotEquals(m1.ownerUserId(), m1.outsiderUserId());
        assertNotEquals(m1.memberUserId(), m1.outsiderUserId());

        assertTrue(m1.signupClosed(), "Public signup must stay closed during and after bootstrap");
        assertEquals(0, m1.seededMfaFactorCount(), "Never seed MFA factors");
        assertEquals(0, m1.seededRefreshTokenCount(), "Never seed refresh tokens");
        assertEquals(0, m1.seededSessionFamilyCount(), "Never seed live session families");
        assertTrue(m1.preboundGitHubIds().containsKey(m1.ownerUserId()));
        assertTrue(m1.preboundGitHubIds().containsKey(m1.memberUserId()));

        // Safe repeat yields identical stable IDs and idempotency keys
        assertEquals(m1.workspaceAId(), m2.workspaceAId());
        assertEquals(m1.workspaceBId(), m2.workspaceBId());
        assertEquals(m1.ownerUserId(), m2.ownerUserId());
        assertEquals(m1.memberUserId(), m2.memberUserId());
        assertEquals(m1.outsiderUserId(), m2.outsiderUserId());
        assertEquals(m1.idempotencyKeys(), m2.idempotencyKeys());
    }

    @Test
    void givenInterruptedRunAndConflictingOwner_whenResumingOrDrifting_thenRecoversCleanlyAndRefusesConflict() {
        // Given
        ProtectedFixtureRunner runner = loadRunner();
        String target = "devflow-interrupt-demo";

        // When — interrupted after first local commit, then cleanly resumed
        FixtureRunResult interrupted = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-tien", "workspace-a"));
        FixtureRunResult resumed = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-tien", null));
        FixtureRunResult ownerConflict = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target),
                "d3-v2-conflict", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-other", null));

        // Then
        assertEquals(FixtureRunStatus.INTERRUPTED_PARTIAL_COMMIT, interrupted.status());
        assertEquals(FixtureRunStatus.COMPLETED, resumed.status());
        assertNotNull(resumed.manifest());
        assertEquals(FixtureRunStatus.REFUSED_OWNER_CONFLICT, ownerConflict.status());
    }
}
