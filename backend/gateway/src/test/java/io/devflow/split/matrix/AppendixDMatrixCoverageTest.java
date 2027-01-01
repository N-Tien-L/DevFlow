package io.devflow.split.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteDisposition;
import io.devflow.split.contract.route.RouteEntry;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.ServiceOwner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Exhaustive Appendix D matrix and routing-bypass coverage for T-085 D3 task 4.1.
 *
 * <p>Catalog parity is self-contained and verifies design.md Appendix D against the frozen
 * {@link AppendixDRouteMatrix}. The remaining tests exercise the discovered
 * {@link RestrictedRoutePolicy} SPI across every matrix row and every bypass edge case.
 */
class AppendixDMatrixCoverageTest {

    private static final String DESIGN_DOC_RELATIVE =
            "openspec/changes/archive/2026-12-31-t-085-five-service-migration/design.md";

    private static final UUID SAMPLE_ID =
            UUID.fromString("00000000-0000-4000-8000-000000000085");

    private static final String WORKSPACE_PREFIX = "/api/v1/workspaces/{workspaceId}";

    private static final Map<String, ServiceOwner> WORKSPACE_ROUTE_OWNERS = Map.ofEntries(
            Map.entry("DELETE /api/v1/workspaces/{workspaceId}", ServiceOwner.AUTH),
            Map.entry("GET /api/v1/workspaces/{workspaceId}/settings", ServiceOwner.AUTH),
            Map.entry("PATCH /api/v1/workspaces/{workspaceId}", ServiceOwner.AUTH),
            Map.entry("GET /api/v1/workspaces/{workspaceId}/boards", ServiceOwner.BOARD),
            Map.entry("GET /api/v1/workspaces/{workspaceId}/tasks/search", ServiceOwner.BOARD),
            Map.entry("POST /api/v1/workspaces/{workspaceId}/boards/from-draft", ServiceOwner.BOARD),
            Map.entry("DELETE /api/v1/workspaces/{workspaceId}/webhooks/{webhookId}", ServiceOwner.NOTIFICATION),
            Map.entry("GET /api/v1/workspaces/{workspaceId}/webhooks", ServiceOwner.NOTIFICATION),
            Map.entry("POST /api/v1/workspaces/{workspaceId}/webhooks", ServiceOwner.NOTIFICATION),
            Map.entry("POST /api/v1/workspaces/{workspaceId}/webhooks/{webhookId}/test",
                    ServiceOwner.NOTIFICATION),
            Map.entry("PUT /api/v1/workspaces/{workspaceId}/webhooks/{webhookId}", ServiceOwner.NOTIFICATION)
    );

    private static RestrictedRoutePolicy loadPolicy() {
        return ServiceLoader.load(RestrictedRoutePolicy.class)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "RestrictedRoutePolicy SPI provider must be registered for gateway and services"));
    }

    @Test
    void givenDesignAppendixD_whenInspectingFrozenMatrixCatalog_thenExactCountsOwnersAndNoDuplicates() {
        List<RouteEntry> parsed = parseDesignAppendixD();
        List<RouteEntry> frozen = AppendixDRouteMatrix.ENTRIES;

        assertEquals(AppendixDRouteMatrix.EXPECTED_TOTAL, parsed.size(),
                "Appendix D must contain exactly 217 route rows");
        assertEquals(AppendixDRouteMatrix.EXPECTED_TOTAL, frozen.size(),
                "AppendixDRouteMatrix must contain exactly 217 route entries");
        assertEquals(new HashSet<>(parsed), new HashSet<>(frozen),
                "Appendix D rows and AppendixDRouteMatrix entries must be identical");

        assertDispositionCount(parsed, RouteDisposition.REQUIRED, AppendixDRouteMatrix.EXPECTED_REQUIRED);
        assertDispositionCount(parsed, RouteDisposition.OPTIONAL, AppendixDRouteMatrix.EXPECTED_OPTIONAL);
        assertDispositionCount(parsed, RouteDisposition.CLOSED, AppendixDRouteMatrix.EXPECTED_CLOSED);

        Map<ServiceOwner, Long> parsedByOwner = parsed.stream()
                .collect(Collectors.groupingBy(
                        RouteEntry::owner,
                        () -> new EnumMap<>(ServiceOwner.class),
                        Collectors.counting()));
        Map<ServiceOwner, Long> expectedByOwner = new EnumMap<>(ServiceOwner.class);
        expectedByOwner.put(ServiceOwner.AI, 21L);
        expectedByOwner.put(ServiceOwner.AUTH, 52L);
        expectedByOwner.put(ServiceOwner.BOARD, 100L);
        expectedByOwner.put(ServiceOwner.GITCI, 24L);
        expectedByOwner.put(ServiceOwner.NOTIFICATION, 20L);
        assertEquals(expectedByOwner, parsedByOwner, "Per-owner route counts must match Appendix D");

        for (ServiceOwner owner : ServiceOwner.values()) {
            assertEquals(expectedByOwner.get(owner).intValue(),
                    AppendixDRouteMatrix.byOwner(owner).size(),
                    "Frozen byOwner count for " + owner);
        }
        for (RouteDisposition disposition : RouteDisposition.values()) {
            long expected = switch (disposition) {
                case REQUIRED -> AppendixDRouteMatrix.EXPECTED_REQUIRED;
                case OPTIONAL -> AppendixDRouteMatrix.EXPECTED_OPTIONAL;
                case CLOSED -> AppendixDRouteMatrix.EXPECTED_CLOSED;
            };
            assertEquals(expected, AppendixDRouteMatrix.byDisposition(disposition).size(),
                    "Frozen byDisposition count for " + disposition);
        }

        assertEquals(AppendixDRouteMatrix.EXPECTED_TOTAL,
                parsed.stream().map(AppendixDMatrixCoverageTest::methodPathKey).distinct().count(),
                "Appendix D must contain zero duplicate (method, path) pairs");
        assertEquals(AppendixDRouteMatrix.EXPECTED_TOTAL,
                frozen.stream().map(AppendixDMatrixCoverageTest::methodPathKey).distinct().count(),
                "AppendixDRouteMatrix must contain zero duplicate (method, path) pairs");

        List<RouteEntry> parsedWorkspaceRoutes = workspaceEntries(parsed);
        assertEquals(11, parsedWorkspaceRoutes.size(), "Appendix D workspace route count");
        assertEquals(3L, parsedWorkspaceRoutes.stream().filter(e -> e.owner() == ServiceOwner.AUTH).count());
        assertEquals(3L, parsedWorkspaceRoutes.stream().filter(e -> e.owner() == ServiceOwner.BOARD).count());
        assertEquals(5L, parsedWorkspaceRoutes.stream()
                .filter(e -> e.owner() == ServiceOwner.NOTIFICATION).count());
        assertEquals(0L, parsedWorkspaceRoutes.stream()
                .filter(e -> e.owner() == ServiceOwner.AI || e.owner() == ServiceOwner.GITCI).count());
        assertEquals(new HashSet<>(workspaceEntries(frozen)), new HashSet<>(parsedWorkspaceRoutes),
                "Frozen workspace routes must match Appendix D");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("allAppendixDRows")
    void givenEveryAppendixDRow_whenEvaluatedAtGateway_thenDispositionAndMatchedEntryAreExact(RouteEntry entry) {
        RestrictedRoutePolicy policy = loadPolicy();

        RouteDecision decision = policy.evaluate(
                RouteMatchRequest.gatewayRest(entry.method(), materialize(entry.pathTemplate())));

        assertDecisionMatchesEntry(decision, entry);
    }

    @Test
    void givenLiteralAndVariableSiblingPaths_whenEvaluating_thenLiteralPrecedenceWins() {
        RestrictedRoutePolicy policy = loadPolicy();

        RouteDecision tasksMe = policy.evaluate(RouteMatchRequest.gatewayRest("GET", "/api/v1/tasks/me"));
        assertAllowedRequired(tasksMe, "GET /api/v1/tasks/me");
        assertEquals("/api/v1/tasks/me", tasksMe.matchedEntry().pathTemplate());
        assertEquals(ServiceOwner.BOARD, tasksMe.matchedEntry().owner());

        RouteDecision taskById = policy.evaluate(
                RouteMatchRequest.gatewayRest("GET", "/api/v1/tasks/" + SAMPLE_ID));
        assertAllowedRequired(taskById, "GET /api/v1/tasks/{taskId}");
        assertEquals("/api/v1/tasks/{taskId}", taskById.matchedEntry().pathTemplate());
        assertEquals(ServiceOwner.BOARD, taskById.matchedEntry().owner());

        RouteDecision boardsHealth = policy.evaluate(RouteMatchRequest.gatewayRest("GET", "/api/v1/boards/health"));
        assertDeniedWithoutSpa(boardsHealth, "GET /api/v1/boards/health");
        assertEquals(RouteDecisionReason.DENIED_CLOSED_ROUTE, boardsHealth.reason());
        assertNotNull(boardsHealth.matchedEntry());
        assertEquals("/api/v1/boards/health", boardsHealth.matchedEntry().pathTemplate());
        assertEquals(ServiceOwner.BOARD, boardsHealth.matchedEntry().owner());

        RouteDecision boardById = policy.evaluate(
                RouteMatchRequest.gatewayRest("GET", "/api/v1/boards/" + SAMPLE_ID));
        assertAllowedRequired(boardById, "GET /api/v1/boards/{boardId}");
        assertEquals("/api/v1/boards/{boardId}", boardById.matchedEntry().pathTemplate());
        assertEquals(ServiceOwner.BOARD, boardById.matchedEntry().owner());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("methodOverrideScenarios")
    void givenMethodOverrideAttempt_whenEvaluating_thenRejectedWithoutSpaFallback(
            String description, String method, String path, String queryString, Map<String, String> headers) {
        RestrictedRoutePolicy policy = loadPolicy();

        RouteDecision decision = policy.evaluate(
                RouteMatchRequest.gatewayRest(method, path, queryString, headers));

        assertDeniedWithoutSpa(decision, description);
        assertEquals(RouteDecisionReason.DENIED_METHOD_OVERRIDE, decision.reason(), description);
        assertEquals(RouteDecision.CODE_METHOD_OVERRIDE_FORBIDDEN, decision.problemCode(), description);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("closedEndpointUnsupportedVerbScenarios")
    void givenHeadTraceOrOptionsOnClosedEndpoint_whenEvaluating_thenDeniedWithoutSpaFallback(
            String verb, String path) {
        RestrictedRoutePolicy policy = loadPolicy();

        RouteDecision decision = policy.evaluate(RouteMatchRequest.gatewayRest(verb, path));

        assertDeniedWithoutSpa(decision, verb + " " + path);
        assertTrue(decision.reason() == RouteDecisionReason.DENIED_CLOSED_ROUTE
                        || decision.reason() == RouteDecisionReason.DENIED_UNCLASSIFIED_ROUTE,
                "Expected closed or unclassified denial for " + verb + " " + path
                        + " but was " + decision.reason());
    }

    @ParameterizedTest(name = "ambiguous path {0}")
    @MethodSource("ambiguousEncodingScenarios")
    void givenAmbiguousEncodedConcretePath_whenEvaluating_thenRejectedAsAmbiguous(
            String token, String path) {
        RestrictedRoutePolicy policy = loadPolicy();

        RouteDecision decision = policy.evaluate(RouteMatchRequest.gatewayRest("GET", path));

        assertDeniedWithoutSpa(decision, "ambiguous " + token + " path " + path);
        assertEquals(RouteDecisionReason.DENIED_AMBIGUOUS_ENCODING, decision.reason(),
                "ambiguous " + token + " path " + path);
        assertEquals(RouteDecision.CODE_AMBIGUOUS_REQUEST_PATH, decision.problemCode(),
                "ambiguous " + token + " path " + path);
    }

    @ParameterizedTest(name = "trailing slash {0}")
    @MethodSource("trailingSlashPaths")
    void givenTrailingSlashConfusionOnConcretePath_whenEvaluating_thenRejectedWithoutSpaFallback(String path) {
        RestrictedRoutePolicy policy = loadPolicy();

        RouteDecision decision = policy.evaluate(RouteMatchRequest.gatewayRest("GET", path));

        assertDeniedWithoutSpa(decision, "trailing slash " + path);
        assertTrue(EnumSet.of(
                        RouteDecisionReason.DENIED_AMBIGUOUS_ENCODING,
                        RouteDecisionReason.DENIED_UNCLASSIFIED_ROUTE,
                        RouteDecisionReason.DENIED_CLOSED_ROUTE)
                .contains(decision.reason()),
                "Unexpected trailing-slash denial reason for " + path + ": " + decision.reason());
    }

    @Test
    void givenWorkspaceRouteMatrix_whenEvaluatingCatalog_thenExactlyElevenRoutesSplitByExactOwner() {
        RestrictedRoutePolicy policy = loadPolicy();
        List<RouteEntry> entries = workspaceEntries(AppendixDRouteMatrix.ENTRIES);

        assertEquals(11, entries.size());
        assertEquals(3L, entries.stream().filter(e -> e.owner() == ServiceOwner.AUTH).count());
        assertEquals(3L, entries.stream().filter(e -> e.owner() == ServiceOwner.BOARD).count());
        assertEquals(5L, entries.stream().filter(e -> e.owner() == ServiceOwner.NOTIFICATION).count());
        assertTrue(entries.stream().noneMatch(
                e -> e.owner() == ServiceOwner.AI || e.owner() == ServiceOwner.GITCI));

        Set<RouteEntry> catalog = policy.catalog();
        assertTrue(catalog.containsAll(entries), "Policy catalog must expose every workspace route");
        assertEquals(11, workspaceEntries(new ArrayList<>(catalog)).size(),
                "Policy catalog must not invent or drop workspace routes");
    }

    @ParameterizedTest(name = "workspace {0}")
    @MethodSource("workspaceRouteScenarios")
    void givenWorkspaceRoute_whenEvaluatingThroughGateway_thenExactOwnerAndDispositionWithoutWildcardBleed(
            RouteEntry entry, ServiceOwner expectedOwner) {
        RestrictedRoutePolicy policy = loadPolicy();

        assertNotNull(expectedOwner, "Missing workspace owner expectation for " + entry);
        assertEquals(expectedOwner, entry.owner(), "Workspace owner expectation drift for " + entry);
        assertEquals(WORKSPACE_ROUTE_OWNERS.get(methodPathKey(entry)), entry.owner());

        RouteDecision decision = policy.evaluate(
                RouteMatchRequest.gatewayRest(entry.method(), materialize(entry.pathTemplate())));

        assertDecisionMatchesEntry(decision, entry);
        assertEquals(expectedOwner, decision.matchedEntry().owner());
    }

    @Test
    void givenUnclassifiedWorkspaceSubpath_whenEvaluating_thenNoWildcardProxyAndNoSpaFallback() {
        RestrictedRoutePolicy policy = loadPolicy();
        String workspace = SAMPLE_ID.toString();
        List<String[]> requests = List.of(
                new String[] {"GET", "/api/v1/workspaces/" + workspace + "/unknown"},
                new String[] {"GET", "/api/v1/workspaces/" + workspace + "/boards/" + SAMPLE_ID + "/extra"},
                new String[] {"GET", "/api/v1/workspaces/" + workspace + "/webhooks/extra"},
                new String[] {"POST", "/api/v1/workspaces/" + workspace + "/settings"},
                new String[] {"DELETE", "/api/v1/workspaces/" + workspace + "/settings"},
                new String[] {"GET", "/api/v1/workspaces/" + workspace + "/boards/from-draft"},
                new String[] {"GET", "/api/v1/workspaces/" + workspace + "/tasks/search/extra"}
        );

        for (String[] request : requests) {
            RouteDecision decision = policy.evaluate(RouteMatchRequest.gatewayRest(request[0], request[1]));
            String label = request[0] + " " + request[1];
            assertDeniedWithoutSpa(decision, label);
            assertEquals(RouteDecisionReason.DENIED_UNCLASSIFIED_ROUTE, decision.reason(), label);
        }
    }

    @ParameterizedTest(name = "direct-owner {0}")
    @MethodSource("allAppendixDRows")
    void givenEveryAppendixDRow_whenDirectlyCallingOwner_thenWrongOwnerAndOwnDispositionAreEnforced(
            RouteEntry entry) {
        RestrictedRoutePolicy policy = loadPolicy();
        String path = materialize(entry.pathTemplate());

        for (ServiceOwner wrongOwner : ServiceOwner.values()) {
            if (wrongOwner == entry.owner()) {
                continue;
            }
            RouteDecision mismatch = policy.evaluate(RouteMatchRequest.directToOwner(
                    wrongOwner, entry.method(), path, Map.of()));
            String label = "direct call to " + wrongOwner + " for "
                    + entry.owner() + " " + entry.method() + " " + entry.pathTemplate();
            assertDeniedWithoutSpa(mismatch, label);
            assertEquals(RouteDecisionReason.DENIED_DIRECT_OWNER_MISMATCH, mismatch.reason(), label);
        }

        RouteDecision ownOwner = policy.evaluate(RouteMatchRequest.directToOwner(
                entry.owner(), entry.method(), path, Map.of()));
        assertDecisionMatchesEntry(ownOwner, entry);
    }

    @ParameterizedTest(name = "forged header {0}")
    @MethodSource("untrustedIdentityHeaders")
    void givenUntrustedIdentityHeader_whenGatewayOrDirectOwnerEvaluates_thenRejectedAsForgedInternalHeader(
            String header) {
        RestrictedRoutePolicy policy = loadPolicy();
        Map<String, String> forgedHeaders = Map.of(header, SAMPLE_ID.toString());

        RouteDecision gateway = policy.evaluate(RouteMatchRequest.gatewayRest(
                "GET", "/api/v1/auth/me", "", forgedHeaders));
        assertDeniedWithoutSpa(gateway, "gateway forged header " + header);
        assertEquals(RouteDecisionReason.DENIED_FORGED_INTERNAL_HEADER, gateway.reason(), header);
        assertEquals(RouteDecision.CODE_FORGED_IDENTITY_HEADER, gateway.problemCode(), header);

        RouteDecision direct = policy.evaluate(RouteMatchRequest.directToOwner(
                ServiceOwner.AUTH, "GET", "/api/v1/auth/me", forgedHeaders));
        assertDeniedWithoutSpa(direct, "direct forged header " + header);
        assertEquals(RouteDecisionReason.DENIED_FORGED_INTERNAL_HEADER, direct.reason(), header);
        assertEquals(RouteDecision.CODE_FORGED_IDENTITY_HEADER, direct.problemCode(), header);
    }

    static Stream<Arguments> allAppendixDRows() {
        return AppendixDRouteMatrix.ENTRIES.stream().map(Arguments::of);
    }

    static Stream<Arguments> workspaceRouteScenarios() {
        return workspaceEntries(AppendixDRouteMatrix.ENTRIES).stream()
                .map(entry -> Arguments.of(entry, WORKSPACE_ROUTE_OWNERS.get(methodPathKey(entry))));
    }

    static Stream<Arguments> methodOverrideScenarios() {
        List<Arguments> scenarios = new ArrayList<>();
        for (String header : RestrictedRoutePolicy.FORBIDDEN_METHOD_OVERRIDE_HEADERS) {
            scenarios.add(Arguments.of(header + " on allowed route",
                    "GET", "/api/v1/auth/me", "", Map.of(header, "DELETE")));
            scenarios.add(Arguments.of(header + " on closed route",
                    "DELETE", "/api/v1/auth/me", "", Map.of(header, "GET")));
        }
        for (String parameter : RestrictedRoutePolicy.FORBIDDEN_METHOD_OVERRIDE_QUERY_PARAMS) {
            scenarios.add(Arguments.of(parameter + " query on allowed route",
                    "GET", "/api/v1/tasks/me", parameter + "=DELETE", Map.of()));
            scenarios.add(Arguments.of(parameter + " query on closed route",
                    "DELETE", "/api/v1/auth/me", parameter + "=GET", Map.of()));
            scenarios.add(Arguments.of(parameter + " query mixed with other params",
                    "PATCH", "/api/v1/tasks/" + SAMPLE_ID, "foo=bar&" + parameter + "=PUT", Map.of()));
        }
        return scenarios.stream();
    }

    static Stream<Arguments> closedEndpointUnsupportedVerbScenarios() {
        List<String> closedPaths = List.of(
                "/api/v1/auth/health",
                "/api/v1/boards/health",
                "/api/v1/notifications/health",
                "/api/v1/gitci/health");
        List<String> verbs = List.of("HEAD", "TRACE", "OPTIONS");
        List<Arguments> scenarios = new ArrayList<>();
        for (String verb : verbs) {
            for (String path : closedPaths) {
                scenarios.add(Arguments.of(verb, path));
            }
        }
        return scenarios.stream();
    }

    static Stream<Arguments> ambiguousEncodingScenarios() {
        return Stream.of(
                Arguments.of("%2f", "/api/v1/boards/%2fhealth"),
                Arguments.of("%2F", "/api/v1/tasks/..%2Fme"),
                Arguments.of("%2e", "/api/v1/tasks/%2e%2e/auth/me"),
                Arguments.of("%2E", "/api/v1/boards/%2E%2E/health"),
                Arguments.of("..", "/api/v1/tasks/../auth/me"),
                Arguments.of("//", "/api/v1/boards//health"),
                Arguments.of(";", "/api/v1/tasks/me;jsessionid=abc"),
                Arguments.of("; closed", "/api/v1/auth/health;v=1"),
                Arguments.of("%00", "/api/v1/tasks/me%00"),
                Arguments.of("\\", "/api/v1/tasks\\me"),
                Arguments.of("nested ..", "/api/v1/workspaces/" + SAMPLE_ID + "/../settings")
        );
    }

    static Stream<String> trailingSlashPaths() {
        return Stream.of(
                "/api/v1/tasks/me/",
                "/api/v1/boards/health/",
                "/api/v1/auth/me/",
                "/api/v1/notifications/health/",
                "/api/v1/gitci/health/",
                "/api/v1/workspaces/" + SAMPLE_ID + "/settings/"
        );
    }

    static Stream<String> untrustedIdentityHeaders() {
        return RestrictedRoutePolicy.UNTRUSTED_IDENTITY_HEADERS.stream();
    }

    private static String materialize(String pathTemplate) {
        String[] segments = pathTemplate.substring(1).split("/", -1);
        for (int i = 0; i < segments.length; i++) {
            if (RouteEntry.isVariableSegment(segments[i])) {
                String variableName = segments[i].substring(1, segments[i].length() - 1);
                segments[i] = UUID.nameUUIDFromBytes(
                        ("devflow-matrix-" + variableName).getBytes(StandardCharsets.UTF_8)).toString();
            }
        }
        return "/" + String.join("/", segments);
    }

    private static void assertDecisionMatchesEntry(RouteDecision decision, RouteEntry entry) {
        String label = entry.owner() + " " + entry.method() + " " + entry.pathTemplate();
        assertEquals(entry, decision.matchedEntry(), label);
        switch (entry.disposition()) {
            case REQUIRED -> {
                assertTrue(decision.allowed(), label);
                assertFalse(decision.allowSpaFallback(), label);
                assertEquals(200, decision.httpStatus(), label);
                assertNull(decision.problemCode(), label);
                assertEquals(RouteDecisionReason.ALLOWED_REQUIRED, decision.reason(), label);
            }
            case OPTIONAL -> {
                assertDeniedWithoutSpa(decision, label);
                assertEquals(RouteDecisionReason.DENIED_OPTIONAL_CLOSED, decision.reason(), label);
            }
            case CLOSED -> {
                assertDeniedWithoutSpa(decision, label);
                assertEquals(RouteDecisionReason.DENIED_CLOSED_ROUTE, decision.reason(), label);
            }
        }
    }

    private static void assertAllowedRequired(RouteDecision decision, String label) {
        assertTrue(decision.allowed(), label);
        assertFalse(decision.allowSpaFallback(), label);
        assertEquals(200, decision.httpStatus(), label);
        assertNull(decision.problemCode(), label);
        assertEquals(RouteDecisionReason.ALLOWED_REQUIRED, decision.reason(), label);
    }

    private static void assertDeniedWithoutSpa(RouteDecision decision, String label) {
        assertFalse(decision.allowed(), label);
        assertFalse(decision.allowSpaFallback(), label);
        assertTrue(decision.httpStatus() == 403 || decision.httpStatus() == 404,
                label + " expected 403/404 but was " + decision.httpStatus());
        assertNotNull(decision.problemCode(), label);
        assertFalse(decision.problemCode().isBlank(), label);
    }

    private static void assertDispositionCount(List<RouteEntry> entries,
                                               RouteDisposition disposition, int expected) {
        assertEquals(expected,
                entries.stream().filter(entry -> entry.disposition() == disposition).count(),
                "Unexpected " + disposition + " count");
    }

    private static String methodPathKey(RouteEntry entry) {
        return entry.method() + " " + entry.pathTemplate();
    }

    private static List<RouteEntry> workspaceEntries(List<RouteEntry> entries) {
        return entries.stream()
                .filter(entry -> entry.pathTemplate().startsWith(WORKSPACE_PREFIX))
                .toList();
    }

    private static List<RouteEntry> parseDesignAppendixD() {
        Path designDoc = locateDesignDoc();
        List<String> lines;
        try {
            lines = Files.readAllLines(designDoc, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new AssertionError("Unable to read " + designDoc, exception);
        }

        List<RouteEntry> entries = new ArrayList<>();
        boolean insideAppendixD = false;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.startsWith("## Appendix D.")) {
                insideAppendixD = true;
                continue;
            }
            if (!insideAppendixD) {
                continue;
            }
            if (line.startsWith("## ")) {
                break;
            }
            if (!line.startsWith("|")) {
                continue;
            }
            if (line.matches("\\|(\\s*:?-+:?\\s*\\|)+")) {
                continue;
            }
            String[] columns = line.split("\\|", -1);
            if (columns.length != 6) {
                throw new AssertionError("Malformed Appendix D row: " + rawLine);
            }
            String ownerCell = columns[1].trim();
            if (ownerCell.equalsIgnoreCase("Owner")) {
                continue;
            }
            String method = columns[2].trim();
            String pathCell = columns[3].trim();
            String dispositionCell = columns[4].trim();
            if (!pathCell.startsWith("`") || !pathCell.endsWith("`") || pathCell.length() < 3) {
                throw new AssertionError("Malformed Appendix D path cell: " + rawLine);
            }
            String path = pathCell.substring(1, pathCell.length() - 1);
            RouteDisposition disposition = switch (dispositionCell.toLowerCase(Locale.ROOT)) {
                case "required" -> RouteDisposition.REQUIRED;
                case "optional" -> RouteDisposition.OPTIONAL;
                case "closed" -> RouteDisposition.CLOSED;
                default -> throw new AssertionError("Unknown Appendix D disposition: " + rawLine);
            };
            entries.add(new RouteEntry(ServiceOwner.fromWireName(ownerCell), method, path, disposition));
        }
        return entries;
    }

    private static Path locateDesignDoc() {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null) {
            Path candidate = directory.resolve(DESIGN_DOC_RELATIVE);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            directory = directory.getParent();
        }
        throw new AssertionError("Unable to locate " + DESIGN_DOC_RELATIVE
                + " from " + Path.of("").toAbsolutePath());
    }
}
