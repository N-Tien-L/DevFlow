package io.devflow.split;

import io.devflow.split.route.OptionalSummaryCatalog;
import java.util.Set;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteDisposition;
import io.devflow.split.contract.route.RouteEntry;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.ServiceOwner;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * FROZEN ACCEPTANCE TEST (T-085 D3 — Tasks 4.1 / 4.2).
 * Locked by SHA-256 manifest before Wave 1 dispatch. DO NOT MODIFY.
 */
class FrozenRoutePolicyAcceptanceTest {

    private static RestrictedRoutePolicy loadPolicy() {
        return ServiceLoader.load(RestrictedRoutePolicy.class)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "RestrictedRoutePolicy SPI provider must be registered for gateway and services"));
    }

    @Test
    void givenAppendixDCatalog_whenInspectingPolicyCatalog_thenMatchesExact194RouteBreakdown() {
        // Given
        RestrictedRoutePolicy policy = loadPolicy();

        // When
        var catalog = policy.catalog();

        // Then
        assertEquals(AppendixDRouteMatrix.EXPECTED_TOTAL, catalog.size());
        assertEquals(AppendixDRouteMatrix.EXPECTED_REQUIRED,
                catalog.stream().filter(r -> r.disposition() == RouteDisposition.REQUIRED).count());
        assertEquals(AppendixDRouteMatrix.EXPECTED_OPTIONAL,
                catalog.stream().filter(r -> r.disposition() == RouteDisposition.OPTIONAL).count());
        assertEquals(AppendixDRouteMatrix.EXPECTED_CLOSED,
                catalog.stream().filter(r -> r.disposition() == RouteDisposition.CLOSED).count());
        assertTrue(catalog.containsAll(AppendixDRouteMatrix.ENTRIES));
    }

    @Test
    void givenLiteralAndVariableSiblingPaths_whenEvaluating_thenLiteralPrecedenceWins() {
        // Given
        RestrictedRoutePolicy policy = loadPolicy();

        // When
        RouteDecision tasksMe = policy.evaluate(RouteMatchRequest.gatewayRest("GET", "/api/v1/tasks/me"));
        RouteDecision boardsHealth = policy.evaluate(RouteMatchRequest.gatewayRest("GET", "/api/v1/boards/health"));
        RouteDecision boardById = policy.evaluate(
                RouteMatchRequest.gatewayRest("GET", "/api/v1/boards/" + UUID.randomUUID()));

        // Then
        assertTrue(tasksMe.allowed());
        assertNotNull(tasksMe.matchedEntry());
        assertEquals("/api/v1/tasks/me", tasksMe.matchedEntry().pathTemplate());
        assertEquals(RouteDecisionReason.ALLOWED_REQUIRED, tasksMe.reason());

        assertFalse(boardsHealth.allowed(), "/api/v1/boards/health is Closed and must beat /boards/{boardId}");
        assertNotNull(boardsHealth.matchedEntry());
        assertEquals("/api/v1/boards/health", boardsHealth.matchedEntry().pathTemplate());
        assertEquals(RouteDecisionReason.DENIED_CLOSED_ROUTE, boardsHealth.reason());
        assertFalse(boardsHealth.allowSpaFallback());

        assertTrue(boardById.allowed());
        assertEquals("/api/v1/boards/{boardId}", boardById.matchedEntry().pathTemplate());
    }

    @Test
    void givenOverlappingWorkspacePaths_whenEvaluating_thenSeparatesAuthBoardAndClosedNotificationOwners() {
        // Given
        RestrictedRoutePolicy policy = loadPolicy();
        String wsId = UUID.randomUUID().toString();

        // When
        RouteDecision authSettings = policy.evaluate(
                RouteMatchRequest.gatewayRest("GET", "/api/v1/workspaces/" + wsId + "/settings"));
        RouteDecision boardList = policy.evaluate(
                RouteMatchRequest.gatewayRest("GET", "/api/v1/workspaces/" + wsId + "/boards"));
        RouteDecision boardSearch = policy.evaluate(
                RouteMatchRequest.gatewayRest("GET", "/api/v1/workspaces/" + wsId + "/tasks/search"));
        RouteDecision closedWebhooks = policy.evaluate(
                RouteMatchRequest.gatewayRest("GET", "/api/v1/workspaces/" + wsId + "/webhooks"));
        RouteDecision closedWorkspaceDelete = policy.evaluate(
                RouteMatchRequest.gatewayRest("DELETE", "/api/v1/workspaces/" + wsId));

        // Then
        assertTrue(authSettings.allowed());
        assertEquals(ServiceOwner.AUTH, authSettings.matchedEntry().owner());

        assertTrue(boardList.allowed());
        assertEquals(ServiceOwner.BOARD, boardList.matchedEntry().owner());

        assertTrue(boardSearch.allowed());
        assertEquals(ServiceOwner.BOARD, boardSearch.matchedEntry().owner());

        assertFalse(closedWebhooks.allowed());
        assertEquals(ServiceOwner.NOTIFICATION, closedWebhooks.matchedEntry().owner());
        assertEquals(RouteDecisionReason.DENIED_CLOSED_ROUTE, closedWebhooks.reason());

        assertFalse(closedWorkspaceDelete.allowed());
        assertEquals(ServiceOwner.AUTH, closedWorkspaceDelete.matchedEntry().owner());
        assertEquals(RouteDecisionReason.DENIED_CLOSED_ROUTE, closedWorkspaceDelete.reason());
    }

    @Test
    void givenClosedOptionalAndUnknownRoutes_whenEvaluating_thenDefaultDenyWithoutSpaFallback() {
        // Given
        RestrictedRoutePolicy policy = loadPolicy();
        String id = UUID.randomUUID().toString();

        // When
        RouteDecision closedAccountDeletion = policy.evaluate(RouteMatchRequest.gatewayRest("DELETE", "/api/v1/auth/me"));
        RouteDecision closedTaskDelete = policy.evaluate(RouteMatchRequest.gatewayRest("DELETE", "/api/v1/tasks/" + id));
        RouteDecision optionalAiSummary = new DefaultRestrictedRoutePolicy(OptionalSummaryCatalog.ENTRIES, Set.of())
                .evaluate(RouteMatchRequest.gatewayRest("POST", "/api/v1/ai/tasks/" + id + "/summary"));
        RouteDecision unknownPath = policy.evaluate(RouteMatchRequest.gatewayRest("GET", "/api/v1/nonexistent"));
        RouteDecision wrongMethod = policy.evaluate(RouteMatchRequest.gatewayRest("DELETE", "/api/v1/tasks/me"));

        // Then
        for (RouteDecision d : List.of(closedAccountDeletion, closedTaskDelete, optionalAiSummary, unknownPath, wrongMethod)) {
            assertFalse(d.allowed());
            assertFalse(d.allowSpaFallback());
            assertTrue(d.httpStatus() == 403 || d.httpStatus() == 404);
            assertNotNull(d.problemCode());
        }
        assertEquals(RouteDecisionReason.DENIED_CLOSED_ROUTE, closedAccountDeletion.reason());
        assertEquals(RouteDecisionReason.DENIED_CLOSED_ROUTE, closedTaskDelete.reason());
        assertEquals(RouteDecisionReason.DENIED_OPTIONAL_CLOSED, optionalAiSummary.reason());
        assertEquals(RouteDecisionReason.DENIED_UNCLASSIFIED_ROUTE, unknownPath.reason());
        assertEquals(RouteDecisionReason.DENIED_UNCLASSIFIED_ROUTE, wrongMethod.reason());
    }

    @Test
    void givenAmbiguousEncodingsAndMethodOverrides_whenEvaluating_thenRejectsEveryBypassAttempt() {
        // Given
        RestrictedRoutePolicy policy = loadPolicy();
        List<String> ambiguousPaths = List.of(
                "/api/v1/tasks/%2e%2e/auth/me",
                "/api/v1/tasks/..%2fme",
                "/api/v1/boards//123",
                "/api/v1/tasks/me;jsessionid=abc",
                "/api/v1/tasks/me%00",
                "/api/v1/tasks\\me",
                "/api/v1/boards/%2fhealth"
        );

        // When / Then — ambiguous paths
        for (String path : ambiguousPaths) {
            RouteDecision decision = policy.evaluate(RouteMatchRequest.gatewayRest("GET", path));
            assertFalse(decision.allowed(), "Expected ambiguous path rejection: " + path);
            assertEquals(RouteDecisionReason.DENIED_AMBIGUOUS_ENCODING, decision.reason(), path);
            assertEquals(RouteDecision.CODE_AMBIGUOUS_REQUEST_PATH, decision.problemCode());
        }

        // When / Then — method override headers and query params
        for (String header : RestrictedRoutePolicy.FORBIDDEN_METHOD_OVERRIDE_HEADERS) {
            RouteDecision decision = policy.evaluate(RouteMatchRequest.gatewayRest(
                    "POST", "/api/v1/boards", "", Map.of(header, "DELETE")));
            assertFalse(decision.allowed(), "Expected method override header rejection: " + header);
            assertEquals(RouteDecisionReason.DENIED_METHOD_OVERRIDE, decision.reason());
        }
        RouteDecision queryOverride = policy.evaluate(RouteMatchRequest.gatewayRest(
                "POST", "/api/v1/boards", "_method=DELETE", Map.of()));
        assertFalse(queryOverride.allowed());
        assertEquals(RouteDecisionReason.DENIED_METHOD_OVERRIDE, queryOverride.reason());
    }

    @Test
    void givenForgedIdentityHeadersOrDirectOwnerBypass_whenEvaluating_thenDenied() {
        // Given
        RestrictedRoutePolicy policy = loadPolicy();

        // When
        RouteDecision forgedGatewayHeader = policy.evaluate(RouteMatchRequest.gatewayRest(
                "GET", "/api/v1/auth/me", "", Map.of("X-DevFlow-Actor-Id", UUID.randomUUID().toString())));
        RouteDecision directWrongOwner = policy.evaluate(RouteMatchRequest.directToOwner(
                ServiceOwner.AUTH, "GET", "/api/v1/tasks/me", Map.of()));
        RouteDecision directClosedOnOwner = policy.evaluate(RouteMatchRequest.directToOwner(
                ServiceOwner.AUTH, "DELETE", "/api/v1/auth/me", Map.of()));

        // Then
        assertFalse(forgedGatewayHeader.allowed());
        assertEquals(RouteDecisionReason.DENIED_FORGED_INTERNAL_HEADER, forgedGatewayHeader.reason());

        assertFalse(directWrongOwner.allowed());
        assertEquals(RouteDecisionReason.DENIED_DIRECT_OWNER_MISMATCH, directWrongOwner.reason());

        assertFalse(directClosedOnOwner.allowed());
        assertEquals(RouteDecisionReason.DENIED_CLOSED_ROUTE, directClosedOnOwner.reason());
    }

    @Test
    void givenUnclassifiedRuntimeMapping_whenCheckingCIInvariant_thenFlagsUnclassifiedRoute() {
        // Given
        RestrictedRoutePolicy policy = loadPolicy();
        RouteEntry rogueMapping = new RouteEntry(
                ServiceOwner.BOARD, "POST", "/api/v1/boards/rogue-backdoor", RouteDisposition.REQUIRED);

        // When
        List<String> unclassified = policy.findUnclassifiedMappings(ServiceOwner.BOARD, List.of(rogueMapping));

        // Then
        assertFalse(unclassified.isEmpty(), "CI route guard must reject unclassified runtime mappings");
    }
}
