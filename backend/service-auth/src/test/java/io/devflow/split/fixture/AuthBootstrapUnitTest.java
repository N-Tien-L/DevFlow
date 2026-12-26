package io.devflow.split.fixture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.fixture.FixtureRunResult;
import io.devflow.split.contract.fixture.FixtureRunStatus;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AuthBootstrapUnitTest {

    @Test
    void nonLocalFixtureRequiresDistinctConfiguredGitHubIds() {
        for (FixtureEnvironment environment : List.of(FixtureEnvironment.STAGING_ISOLATED, FixtureEnvironment.RESTRICTED_DEMO)) {
            var request = new FixtureRunRequest(environment, "unit-target", Set.of("unit-target"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "operator", null);
            assertThrows(IllegalArgumentException.class,
                    () -> AuthBootstrapPlan.forRequest(request, Map.of()));
            assertThrows(IllegalArgumentException.class,
                    () -> AuthBootstrapPlan.forRequest(request, Map.of("FIXTURE_GITHUB_OWNER_ID", "1",
                            "FIXTURE_GITHUB_MEMBER_ID", "")));
            assertThrows(IllegalArgumentException.class,
                    () -> AuthBootstrapPlan.forRequest(request, Map.of("FIXTURE_GITHUB_OWNER_ID", "1",
                            "FIXTURE_GITHUB_MEMBER_ID", "1")));
            var plan = AuthBootstrapPlan.forRequest(request, Map.of("FIXTURE_GITHUB_OWNER_ID", "123456",
                    "FIXTURE_GITHUB_MEMBER_ID", "987654"));
            assertEquals(123456L, plan.ownerGitHubId());
            assertEquals(987654L, plan.memberGitHubId());
        }
    }

    @Test
    void givenBlankVersionOrOperator_whenValidatingGuard_thenRefusedFailClosed() {
        FixtureRunRequest blankVersion = new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "unit-target", Set.of("unit-target"),
                "   ", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-unit", null);
        FixtureRunRequest blankOperator = new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "unit-target", Set.of("unit-target"),
                "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "   ", null);

        FixtureRunResult versionResult = FixtureGuard.validate(blankVersion).orElseThrow();
        FixtureRunResult operatorResult = FixtureGuard.validate(blankOperator).orElseThrow();

        assertEquals(FixtureRunStatus.REFUSED_INVALID_INVOCATION, versionResult.status());
        assertNull(versionResult.manifest());
        assertEquals(0, versionResult.businessEventsEmitted());
        assertEquals(0, versionResult.outboundEmailsSent());

        assertEquals(FixtureRunStatus.REFUSED_INVALID_INVOCATION, operatorResult.status());
        assertNull(operatorResult.manifest());
    }

    @Test
    void givenDisallowedCliArguments_whenRunningBootstrapCli_thenRefusesBeforeOpeningDatabase() throws Exception {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBuf, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBuf, true, StandardCharsets.UTF_8);

        // Intentionally bogus DB_PASSWORD_FILE to prove CLI refuses before touching DB/secrets.
        Map<String, String> env = Map.of(
                "DB_PASSWORD_FILE", "/nonexistent/secret",
                "FIXTURE_TARGET_ALLOWLIST", "prod-db,local-db");

        int prodExit = AuthBootstrapCli.run(new String[]{
                "--env", "PRODUCTION",
                "--target", "prod-db",
                "--version", "v1",
                "--operator", "op-cli"
        }, env, out, err);

        int suppressionExit = AuthBootstrapCli.run(new String[]{
                "--env", "LOCAL_ISOLATED",
                "--target", "local-db",
                "--version", "v1",
                "--operator", "op-cli",
                "--client-suppression-flag"
        }, env, out, err);

        int modeExit = AuthBootstrapCli.run(new String[]{
                "--env", "LOCAL_ISOLATED",
                "--target", "local-db",
                "--version", "v1",
                "--operator", "op-cli",
                "--invocation-mode", "HTTP_REQUEST"
        }, env, out, err);

        int cliAllowlistExit = AuthBootstrapCli.run(new String[]{
                "--env", "LOCAL_ISOLATED",
                "--target", "local-db",
                "--allowlist", "local-db",
                "--version", "v1",
                "--operator", "op-cli"
        }, env, out, err);

        assertEquals(1, prodExit);
        assertEquals(1, suppressionExit);
        assertEquals(1, modeExit);
        assertEquals(2, cliAllowlistExit);
        String stderr = errBuf.toString(StandardCharsets.UTF_8);
        assertTrue(stderr.contains("REFUSED_PRODUCTION_TARGET"));
        assertTrue(stderr.contains("REFUSED_CLIENT_SUPPRESSION_FLAG"));
        assertTrue(stderr.contains("REFUSED_INVALID_INVOCATION"));
        assertEquals("", outBuf.toString(StandardCharsets.UTF_8));
    }

    @Test
    void givenIsolatedStore_whenInterruptedResumedAndConflicted_thenPreservesCommittedState() {
        DefaultProtectedFixtureRunner runner = new DefaultProtectedFixtureRunner(new InMemoryFixtureStore());
        String target = "unit-isolated-recover";

        FixtureRunResult interrupted = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.RESTRICTED_DEMO, target, Set.of(target),
                "u-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-a", "workspace-a"));
        assertEquals(FixtureRunStatus.INTERRUPTED_PARTIAL_COMMIT, interrupted.status());
        assertNull(interrupted.manifest());

        FixtureRunResult conflictDuringPartial = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.RESTRICTED_DEMO, target, Set.of(target),
                "u-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-b", null));
        assertEquals(FixtureRunStatus.REFUSED_OWNER_CONFLICT, conflictDuringPartial.status());

        FixtureRunResult resumed = runner.runAuthBootstrap(new FixtureRunRequest(
                FixtureEnvironment.RESTRICTED_DEMO, target, Set.of(target),
                "u-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-a", null));
        assertEquals(FixtureRunStatus.COMPLETED, resumed.status());
        assertNotNull(resumed.manifest());
        assertEquals(7, resumed.manifest().idempotencyKeys().size());
        assertEquals(2, resumed.manifest().preboundGitHubIds().size());
        assertFalse(resumed.manifest().preboundGitHubIds().containsKey(resumed.manifest().outsiderUserId()));
        assertNotEquals(
                resumed.manifest().preboundGitHubIds().get(resumed.manifest().ownerUserId()),
                resumed.manifest().preboundGitHubIds().get(resumed.manifest().memberUserId()));
    }

    @Test
    void givenVersionCaseVariation_whenBuildingPlan_thenCanonicalizesIdentically() {
        FixtureRunRequest upper = new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "case-target", Set.of("case-target"),
                "D3-V1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-case", null);
        FixtureRunRequest lower = new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "case-target", Set.of("case-target"),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-case", null);

        AuthBootstrapPlan p1 = AuthBootstrapPlan.forRequest(upper);
        AuthBootstrapPlan p2 = AuthBootstrapPlan.forRequest(lower);

        assertEquals(p1.toManifest(), p2.toManifest());
        assertEquals(p1.auditClaimFields(AuthBootstrapPlan.STEP_WORKSPACE_A),
                p2.auditClaimFields(AuthBootstrapPlan.STEP_WORKSPACE_A));
        assertFalse(p1.auditClaimFields(AuthBootstrapPlan.STEP_WORKSPACE_A).contains("op-case"),
                "Audit metadata must not embed raw operator identifiers");
        assertFalse(p1.auditClaimFields(AuthBootstrapPlan.STEP_WORKSPACE_A).contains("@"),
                "Audit metadata must not embed email addresses");
    }
}
