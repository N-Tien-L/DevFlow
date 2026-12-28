package io.devflow.split.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Exhaustive negative and recovery guard matrix for the protected offline fixture runner
 * (T-085 D3 task 4.1, design.md section 6).
 */
class FixtureGuardMatrixTest {

    private static ProtectedFixtureRunner loadRunner() {
        return ServiceLoader.load(ProtectedFixtureRunner.class)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "ProtectedFixtureRunner SPI provider must be registered in service-auth"));
    }

    @ParameterizedTest(name = "refuses {0} before writes")
    @EnumSource(value = FixtureEnvironment.class, names = {"PRODUCTION", "UNKNOWN"})
    void givenProductionOrUnknownEnvironment_whenRunningBootstrap_thenRefusedBeforeAnyWrite(
            FixtureEnvironment environment) {
        ProtectedFixtureRunner runner = loadRunner();
        String target = "matrix-prod-target-" + environment.name().toLowerCase(Locale.ROOT);

        FixtureRunResult result = runner.runAuthBootstrap(new FixtureRunRequest(
                environment, target, Set.of(target), "matrix-v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null));

        assertRefusedCleanly(result, FixtureRunStatus.REFUSED_PRODUCTION_TARGET);
    }

    @ParameterizedTest(name = "unlisted target in {0}")
    @MethodSource("allowedEnvironments")
    void givenUnlistedTarget_whenRunningBootstrapInAllowedEnvironment_thenRefusedUnlisted(
            FixtureEnvironment environment) {
        ProtectedFixtureRunner runner = loadRunner();
        String suffix = environment.name().toLowerCase(Locale.ROOT);
        String listed = "matrix-allowed-" + suffix;
        String target = "matrix-unlisted-" + suffix;

        FixtureRunResult result = runner.runAuthBootstrap(new FixtureRunRequest(
                environment, target, Set.of(listed), "matrix-v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null));

        assertRefusedCleanly(result, FixtureRunStatus.REFUSED_UNLISTED_TARGET);
    }

    @Test
    void givenEmptyAllowlistOrBlankTarget_whenRunningBootstrap_thenRefusedUnlisted() {
        ProtectedFixtureRunner runner = loadRunner();
        List<FixtureRunRequest> requests = List.of(
                new FixtureRunRequest(FixtureEnvironment.LOCAL_ISOLATED,
                        "matrix-target-a", Set.of(), "matrix-v1",
                        FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null),
                new FixtureRunRequest(FixtureEnvironment.STAGING_ISOLATED,
                        "   ", Set.of("matrix-target-a"), "matrix-v1",
                        FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null),
                new FixtureRunRequest(FixtureEnvironment.RESTRICTED_DEMO,
                        null, Set.of("matrix-target-a"), "matrix-v1",
                        FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null));

        for (FixtureRunRequest request : requests) {
            FixtureRunResult result = runner.runAuthBootstrap(request);
            assertRefusedCleanly(result, FixtureRunStatus.REFUSED_UNLISTED_TARGET);
        }
    }

    @ParameterizedTest(name = "{0} rejected via {1}")
    @MethodSource("invalidInvocationScenarios")
    void givenNonCliInvocationMode_whenRunningBootstrap_thenRefusedInvalidInvocation(
            FixtureEnvironment environment, FixtureInvocationMode mode) {
        ProtectedFixtureRunner runner = loadRunner();
        String suffix = environment.name().toLowerCase(Locale.ROOT)
                + "-" + mode.name().toLowerCase(Locale.ROOT);
        String target = "matrix-invalid-mode-" + suffix;

        FixtureRunResult result = runner.runAuthBootstrap(new FixtureRunRequest(
                environment, target, Set.of(target), "matrix-v1",
                mode, false, "op-matrix", null));

        assertRefusedCleanly(result, FixtureRunStatus.REFUSED_INVALID_INVOCATION);
    }

    @ParameterizedTest(name = "suppression flag in {0}")
    @MethodSource("allowedEnvironments")
    void givenClientSuppressionFlag_whenRunningBootstrap_thenRefused(FixtureEnvironment environment) {
        ProtectedFixtureRunner runner = loadRunner();
        String suffix = environment.name().toLowerCase(Locale.ROOT);
        String target = "matrix-suppression-" + suffix;

        FixtureRunResult result = runner.runAuthBootstrap(new FixtureRunRequest(
                environment, target, Set.of(target), "matrix-v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, true, "op-matrix", null));

        assertRefusedCleanly(result, FixtureRunStatus.REFUSED_CLIENT_SUPPRESSION_FLAG);
    }

    @ParameterizedTest(name = "idempotent bootstrap in {0}")
    @MethodSource("allowedEnvironments")
    void givenAllowlistedIsolatedTarget_whenRunningBootstrapTwice_thenIdempotentManifestWithNoEffects(
            FixtureEnvironment environment) {
        ProtectedFixtureRunner runner = loadRunner();
        String suffix = environment.name().toLowerCase(Locale.ROOT);
        String target = "matrix-happy-" + suffix;
        FixtureRunRequest request = new FixtureRunRequest(
                environment, target, Set.of(target), "matrix-v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null);

        FixtureRunResult first = runner.runAuthBootstrap(request);
        FixtureRunResult second = runner.runAuthBootstrap(request);

        assertCompletedCleanly(first);
        assertCompletedCleanly(second);
        assertManifest(first.manifest());
        assertEquals(first.manifest(), second.manifest(),
                "Idempotent rerun must return identical stable IDs and idempotency keys");
    }

    @Test
    void givenInterruptedSeedPartialCommit_whenResuming_thenCompletesAndStaysIdempotent() {
        ProtectedFixtureRunner runner = loadRunner();
        String target = "matrix-interrupt-demo";
        FixtureRunRequest interruptedRequest = new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target), "matrix-v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", "workspace-a");
        FixtureRunRequest resumeRequest = new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target), "matrix-v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null);

        FixtureRunResult interrupted = runner.runAuthBootstrap(interruptedRequest);
        assertEquals(FixtureRunStatus.INTERRUPTED_PARTIAL_COMMIT, interrupted.status());
        assertNotNull(interrupted.reason());
        assertFalse(interrupted.reason().isBlank());
        assertEquals(0, interrupted.businessEventsEmitted());
        assertEquals(0, interrupted.outboundEmailsSent());

        FixtureRunResult resumed = runner.runAuthBootstrap(resumeRequest);
        assertCompletedCleanly(resumed);
        assertManifest(resumed.manifest());

        FixtureRunResult rerun = runner.runAuthBootstrap(resumeRequest);
        assertCompletedCleanly(rerun);
        assertManifest(rerun.manifest());
        assertEquals(resumed.manifest(), rerun.manifest(),
                "Clean resume must converge to the same stable manifest without duplicating effects");
    }

    @Test
    void givenCompletedTarget_whenOwnerOrFixtureVersionDrifts_thenRefusedWithoutOverwriting() {
        ProtectedFixtureRunner runner = loadRunner();
        String target = "matrix-conflict-demo";
        FixtureRunRequest baseline = new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target), "matrix-v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null);

        FixtureRunResult baselineResult = runner.runAuthBootstrap(baseline);
        assertCompletedCleanly(baselineResult);
        assertManifest(baselineResult.manifest());

        FixtureRunResult conflictingOwner = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target), "matrix-v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-intruder", null));
        assertRefusedCleanly(conflictingOwner, FixtureRunStatus.REFUSED_OWNER_CONFLICT);

        FixtureRunResult versionDrift = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target), "matrix-v2-drift",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-matrix", null));
        assertRefusedCleanly(versionDrift, FixtureRunStatus.REFUSED_OWNER_CONFLICT);

        FixtureRunResult combinedDrift = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target), "matrix-v2-conflict",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-other", null));
        assertRefusedCleanly(combinedDrift, FixtureRunStatus.REFUSED_OWNER_CONFLICT);

        FixtureRunResult afterRefusals = runner.runAuthBootstrap(baseline);
        assertCompletedCleanly(afterRefusals);
        assertManifest(afterRefusals.manifest());
        assertEquals(baselineResult.manifest(), afterRefusals.manifest(),
                "Refused conflict/drift must not overwrite the existing fixture ownership");
    }

    static Stream<FixtureEnvironment> allowedEnvironments() {
        return Stream.of(
                        FixtureEnvironment.LOCAL_ISOLATED,
                        FixtureEnvironment.STAGING_ISOLATED,
                        FixtureEnvironment.RESTRICTED_DEMO)
                .peek(environment -> assertTrue(environment.isAllowedForFixtures(),
                        "Expected allowed fixture environment: " + environment));
    }

    static Stream<Arguments> invalidInvocationScenarios() {
        List<Arguments> scenarios = new ArrayList<>();
        for (FixtureEnvironment environment : allowedEnvironments().toList()) {
            for (FixtureInvocationMode mode : List.of(
                    FixtureInvocationMode.HTTP_REQUEST,
                    FixtureInvocationMode.BROKER_MESSAGE)) {
                scenarios.add(Arguments.of(environment, mode));
            }
        }
        return scenarios.stream();
    }

    private static void assertCompletedCleanly(FixtureRunResult result) {
        assertEquals(FixtureRunStatus.COMPLETED, result.status());
        assertEquals(0, result.businessEventsEmitted());
        assertEquals(0, result.outboundEmailsSent());
        assertNotNull(result.reason());
    }

    private static void assertRefusedCleanly(FixtureRunResult result, FixtureRunStatus expectedStatus) {
        assertEquals(expectedStatus, result.status());
        assertNotNull(result.reason());
        assertFalse(result.reason().isBlank(), "Refusal must include a stable reason");
        assertNull(result.manifest(), "Refused runs must not emit or write a manifest");
        assertEquals(0, result.businessEventsEmitted());
        assertEquals(0, result.outboundEmailsSent());
    }

    private static void assertManifest(FixtureParticipantManifest manifest) {
        assertNotNull(manifest);
        assertNotNull(manifest.workspaceAId());
        assertNotNull(manifest.workspaceBId());
        assertNotEquals(manifest.workspaceAId(), manifest.workspaceBId());
        assertNotNull(manifest.ownerUserId());
        assertNotNull(manifest.memberUserId());
        assertNotNull(manifest.outsiderUserId());
        assertNotEquals(manifest.ownerUserId(), manifest.memberUserId());
        assertNotEquals(manifest.ownerUserId(), manifest.outsiderUserId());
        assertNotEquals(manifest.memberUserId(), manifest.outsiderUserId());
        assertTrue(manifest.signupClosed(), "Public signup must stay closed after bootstrap");
        assertEquals(0, manifest.seededMfaFactorCount(), "Never seed MFA factors");
        assertEquals(0, manifest.seededRefreshTokenCount(), "Never seed refresh tokens");
        assertEquals(0, manifest.seededSessionFamilyCount(), "Never seed live session families");
        assertTrue(manifest.preboundGitHubIds().containsKey(manifest.ownerUserId()));
        assertTrue(manifest.preboundGitHubIds().containsKey(manifest.memberUserId()));
        assertNotNull(manifest.idempotencyKeys());
        assertFalse(manifest.idempotencyKeys().isEmpty(),
                "Protected bootstrap must record idempotency keys per step");
    }
}
