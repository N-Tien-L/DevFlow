package io.devflow.split.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.split.Management;
import io.devflow.split.SplitRuntimeEndpoints;
import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteDisposition;
import io.devflow.split.contract.route.RouteEntry;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.ServiceOwner;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Filter, RFC 7807 ProblemDetail, MockMvc, management wiring, and CI guard tests for
 * {@link DefaultRestrictedRoutePolicy} and {@link RestrictedRouteEnforcementFilter}.
 */
class RestrictedRouteEnforcementFilterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID SAMPLE_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @RestController
    static class ProbeController {
        final AtomicInteger invocations = new AtomicInteger();

        @GetMapping("/api/v1/auth/me")
        String me() {
            invocations.incrementAndGet();
            return "ok";
        }

        @DeleteMapping("/api/v1/auth/me")
        String deleteAccount() {
            invocations.incrementAndGet();
            return "should-never-run";
        }

        @DeleteMapping("/api/v1/tasks/{taskId}")
        String deleteTask(@PathVariable String taskId) {
            invocations.incrementAndGet();
            return "deleted";
        }

        @PostMapping("/api/v1/ai/tasks/{taskId}/summary")
        String aiSummary(@PathVariable String taskId) {
            invocations.incrementAndGet();
            return "summary";
        }

        @GetMapping("/dashboard")
        String spaFallback() {
            invocations.incrementAndGet();
            return "<html>spa</html>";
        }
    }

    private static MockMvc buildMockMvc(RestrictedRoutePolicy policy, ProbeController controller) {
        return MockMvcBuilders.standaloneSetup(controller)
                .addFilters(new RestrictedRouteEnforcementFilter(policy))
                .build();
    }

    @Test
    void allowsAuthorizedRequiredRouteAndInvokesController() throws Exception {
        ProbeController controller = new ProbeController();
        MockMvc mvc = buildMockMvc(new DefaultRestrictedRoutePolicy(), controller);

        mvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer valid-session-token"))
                .andExpect(status().isOk())
                .andExpect(content().string("ok"));

        assertEquals(1, controller.invocations.get());
    }

    @Test
    void deniesClosedRouteWithRfc7807AndZeroHandlerInvocation() throws Exception {
        ProbeController controller = new ProbeController();
        MockMvc mvc = buildMockMvc(new DefaultRestrictedRoutePolicy(), controller);

        String body = mvc.perform(delete("/api/v1/auth/me")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").exists())
                .andExpect(jsonPath("$.title").value("Route closed"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value(RouteDecision.CODE_ROUTE_CLOSED))
                .andExpect(jsonPath("$.detail").isString())
                .andReturn().getResponse().getContentAsString();

        assertNoLeaks(body, "deleteAccount", "Exception", "at io.devflow", "AUTH");
        assertEquals(0, controller.invocations.get());
    }

    @Test
    void deniesOptionalRouteByDefaultAndAllowsWhenExplicitlyEnabled() throws Exception {
        ProbeController controller = new ProbeController();
        String path = "/api/v1/ai/tasks/" + SAMPLE_ID + "/summary";

        MockMvc closedMvc = buildMockMvc(
                new DefaultRestrictedRoutePolicy(OptionalSummaryCatalog.ENTRIES, Set.of()), controller);
        closedMvc.perform(post(path).header("Authorization", "Bearer valid-token"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(RouteDecision.CODE_ROUTE_CLOSED))
                .andExpect(jsonPath("$.status").value(404));
        assertEquals(0, controller.invocations.get());

        RouteEntry optionalSummary = new RouteEntry(
                ServiceOwner.AI, "POST", "/api/v1/ai/tasks/{taskId}/summary", RouteDisposition.OPTIONAL);
        DefaultRestrictedRoutePolicy enabledPolicy =
                new DefaultRestrictedRoutePolicy(OptionalSummaryCatalog.ENTRIES, Set.of(optionalSummary));
        MockMvc enabledMvc = buildMockMvc(enabledPolicy, controller);
        enabledMvc.perform(post(path).header("Authorization", "Bearer valid-token"))
                .andExpect(status().isOk())
                .andExpect(content().string("summary"));
        assertEquals(1, controller.invocations.get());
    }

    @Test
    void deniesUnknownAndSpaPathsWithoutHtmlFallback() throws Exception {
        ProbeController controller = new ProbeController();
        MockMvc mvc = buildMockMvc(new DefaultRestrictedRoutePolicy(), controller);

        for (String path : List.of("/api/v1/nonexistent", "/dashboard", "/")) {
            String body = mvc.perform(get(path).header("Authorization", "Bearer valid-token"))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value(RouteDecision.CODE_ROUTE_NOT_FOUND))
                    .andExpect(jsonPath("$.status").value(404))
                    .andReturn().getResponse().getContentAsString();
            assertNoLeaks(body, "<html", "spa", "nonexistent", "Exception");
        }
        assertEquals(0, controller.invocations.get());
    }

    @Test
    void deniesForgedIdentityHeaderCaseInsensitivelyWithoutEchoingValue() throws Exception {
        ProbeController controller = new ProbeController();
        MockMvc mvc = buildMockMvc(new DefaultRestrictedRoutePolicy(), controller);
        String forgedId = UUID.randomUUID().toString();

        String body = mvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer valid-token")
                        .header("x-devflow-actor-id", forgedId))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(RouteDecision.CODE_FORGED_IDENTITY_HEADER))
                .andExpect(jsonPath("$.status").value(403))
                .andReturn().getResponse().getContentAsString();

        assertNoLeaks(body, forgedId, "x-devflow-actor-id", "Exception");
        assertEquals(0, controller.invocations.get());
    }

    @Test
    void deniesMethodOverrideHeaderAndPercentEncodedQueryParam() throws Exception {
        ProbeController controller = new ProbeController();
        MockMvc mvc = buildMockMvc(new DefaultRestrictedRoutePolicy(), controller);

        mvc.perform(delete("/api/v1/tasks/" + SAMPLE_ID)
                        .header("Authorization", "Bearer valid-token")
                        .header("x-http-method-override", "GET"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(RouteDecision.CODE_METHOD_OVERRIDE_FORBIDDEN));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tasks/me");
        request.setQueryString("foo=bar&%5fmethod=DELETE");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger chainCalls = new AtomicInteger();
        MockFilterChain chain = new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                chainCalls.incrementAndGet();
            }
        };
        new RestrictedRouteEnforcementFilter(new DefaultRestrictedRoutePolicy())
                .doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON_VALUE, response.getContentType().split(";")[0]);
        JsonNode json = MAPPER.readTree(response.getContentAsString());
        assertEquals(RouteDecision.CODE_METHOD_OVERRIDE_FORBIDDEN, json.get("code").asText());
        assertEquals(0, chainCalls.get());
        assertEquals(0, controller.invocations.get());
    }

    @Test
    void deniesAmbiguousRawUriAndTrailingSlashBeforeNormalization() throws Exception {
        RestrictedRouteEnforcementFilter filter =
                new RestrictedRouteEnforcementFilter(new DefaultRestrictedRoutePolicy());
        List<String> bypassUris = List.of(
                "/api/v1/boards/%2fhealth",
                "/api/v1/tasks/%2e%2e/auth/me",
                "/api/v1/tasks/me;jsessionid=abc",
                "/api/v1/tasks/me/",
                "/api/v1/tasks/me%00",
                "/api/v1/tasks\\me");

        for (String uri : bypassUris) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicInteger chainCalls = new AtomicInteger();
            filter.doFilter(request, response, new MockFilterChain() {
                @Override
                public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                    chainCalls.incrementAndGet();
                }
            });
            assertEquals(403, response.getStatus(), "Expected 403 for " + uri);
            assertEquals(0, chainCalls.get(), "Downstream chain must not run for " + uri);
            JsonNode json = MAPPER.readTree(response.getContentAsString());
            assertEquals(RouteDecision.CODE_AMBIGUOUS_REQUEST_PATH, json.get("code").asText(), uri);
            assertNoLeaks(response.getContentAsString(), "jsessionid", "Exception", uri);
        }
    }

    @Test
    void handsOnlyTheTwoMcpRequestsToTheMcpTransport() throws Exception {
        AtomicInteger streams = new AtomicInteger();
        var policy = new DefaultRestrictedRoutePolicy();
        var open = new RestrictedRouteEnforcementFilter(policy, false, null, 8081, null, null,
                (request, response) -> streams.incrementAndGet());
        assertEquals(200, mcpStatus(open, new MockHttpServletRequest("GET", "/sse")));
        assertEquals(200, mcpStatus(open, new MockHttpServletRequest("POST", "/mcp/message")));
        assertEquals(2, streams.get());

        var forged = new MockHttpServletRequest("GET", "/sse");
        forged.addHeader("X-DevFlow-Actor-Id", UUID.randomUUID().toString());
        var signed = new MockHttpServletRequest("GET", "/sse");
        signed.addHeader("X-Split-Scopes", "mcp");
        var overridden = new MockHttpServletRequest("POST", "/mcp/message");
        overridden.addHeader("X-HTTP-Method-Override", "GET");
        for (var refused : List.of(forged, signed, overridden, new MockHttpServletRequest("GET", "/mcp/%6Dessage"),
                new MockHttpServletRequest("GET", "/sse/"))) {
            assertEquals(403, mcpStatus(open, refused), refused.getRequestURI());
        }
        for (var unknown : List.of(new MockHttpServletRequest("GET", "/sse/x"), new MockHttpServletRequest("GET", "/mcp"),
                new MockHttpServletRequest("POST", "/mcp/other"))) {
            assertEquals(404, mcpStatus(open, unknown), unknown.getRequestURI());
        }
        assertTrue(mcpStatus(open, new MockHttpServletRequest("POST", "/sse")) >= 400);
        assertTrue(mcpStatus(open, new MockHttpServletRequest("GET", "/mcp/message")) >= 400);
        assertEquals(2, streams.get(), "no refused request reaches the transport");

        // A gateway without the transport, and every owner but AI, does not have the two paths.
        for (var closed : List.of(new RestrictedRouteEnforcementFilter(policy),
                new RestrictedRouteEnforcementFilter(policy, true, ServiceOwner.BOARD, 8081))) {
            assertTrue(mcpStatus(closed, new MockHttpServletRequest("GET", "/sse")) >= 400);
            assertTrue(mcpStatus(closed, new MockHttpServletRequest("POST", "/mcp/message")) >= 400);
        }
    }

    private static int mcpStatus(RestrictedRouteEnforcementFilter filter, MockHttpServletRequest request) throws Exception {
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                throw new AssertionError("The chain must not run");
            }
        });
        return response.getStatus();
    }

    @Test
    void permitsHealthOnlyOnManagementPortAndDeniesOnPublicPort() throws Exception {
        RestrictedRouteEnforcementFilter filter =
                new RestrictedRouteEnforcementFilter(new DefaultRestrictedRoutePolicy(), false, null, 8081);

        for (String healthPath : List.of("/actuator/health", "/actuator/health/readiness")) {
            MockHttpServletRequest mgmtReq = new MockHttpServletRequest("GET", healthPath);
            mgmtReq.setLocalPort(8081);
            MockHttpServletResponse mgmtRes = new MockHttpServletResponse();
            AtomicInteger mgmtCalls = new AtomicInteger();
            filter.doFilter(mgmtReq, mgmtRes, new MockFilterChain() {
                @Override
                public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                    mgmtCalls.incrementAndGet();
                }
            });
            assertEquals(1, mgmtCalls.get(), "Management port health must pass: " + healthPath);

            MockHttpServletRequest publicReq = new MockHttpServletRequest("GET", healthPath);
            publicReq.setLocalPort(8080);
            MockHttpServletResponse publicRes = new MockHttpServletResponse();
            AtomicInteger publicCalls = new AtomicInteger();
            filter.doFilter(publicReq, publicRes, new MockFilterChain() {
                @Override
                public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                    publicCalls.incrementAndGet();
                }
            });
            assertEquals(0, publicCalls.get(), "Public port health must be denied: " + healthPath);
            assertEquals(404, publicRes.getStatus());
            assertEquals(RouteDecision.CODE_ROUTE_NOT_FOUND,
                    MAPPER.readTree(publicRes.getContentAsString()).get("code").asText());
        }
    }

    /** The chat call exists only between the gateway and AI. The handler verifies who signed it. */
    @Test
    void opensThePrivateChatCallOnTheAiOwnerOnly() throws Exception {
        String path = "/internal/ai/chat/" + SAMPLE_ID;
        record Attempt(boolean direct, ServiceOwner owner, String method, String path) {}
        var allowed = new Attempt(true, ServiceOwner.AI, "POST", path);
        for (var attempt : List.of(allowed, new Attempt(false, null, "POST", path),
                new Attempt(true, ServiceOwner.AUTH, "POST", path), new Attempt(true, ServiceOwner.AI, "GET", path),
                new Attempt(true, ServiceOwner.AI, "POST", path + "/x"),
                new Attempt(true, ServiceOwner.AI, "POST", "/internal/ai/chat/1"))) {
            var filter = new RestrictedRouteEnforcementFilter(
                    new DefaultRestrictedRoutePolicy(), attempt.direct(), attempt.owner(), 8081);
            var chain = new MockFilterChain();
            var response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest(attempt.method(), attempt.path()), response, chain);
            assertEquals(attempt == allowed, chain.getRequest() != null, attempt.toString());
            if (attempt != allowed) assertEquals(404, response.getStatus(), attempt.toString());
        }
    }

    @Test
    void enforcesDirectOwnerIsolationAndReturns403ForClosedOwnRoute() throws Exception {
        RestrictedRouteEnforcementFilter authFilter = new RestrictedRouteEnforcementFilter(
                new DefaultRestrictedRoutePolicy(), true, ServiceOwner.AUTH, 8081);

        // Wrong owner route (owned by BOARD) -> 404 ROUTE_NOT_FOUND
        MockHttpServletRequest wrongOwner = new MockHttpServletRequest("GET", "/api/v1/tasks/me");
        MockHttpServletResponse wrongResp = new MockHttpServletResponse();
        AtomicInteger wrongCalls = new AtomicInteger();
        authFilter.doFilter(wrongOwner, wrongResp, new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                wrongCalls.incrementAndGet();
            }
        });
        assertEquals(404, wrongResp.getStatus());
        assertEquals(RouteDecision.CODE_ROUTE_NOT_FOUND,
                MAPPER.readTree(wrongResp.getContentAsString()).get("code").asText());
        assertEquals(0, wrongCalls.get());

        // Closed route owned by AUTH -> 403 ROUTE_CLOSED
        MockHttpServletRequest closedOwn = new MockHttpServletRequest("DELETE", "/api/v1/auth/me");
        MockHttpServletResponse closedResp = new MockHttpServletResponse();
        authFilter.doFilter(closedOwn, closedResp, new MockFilterChain());
        assertEquals(403, closedResp.getStatus());
        assertEquals(RouteDecision.CODE_ROUTE_CLOSED,
                MAPPER.readTree(closedResp.getContentAsString()).get("code").asText());

        // Required route owned by AUTH -> allowed
        MockHttpServletRequest allowedOwn = new MockHttpServletRequest("GET", "/api/v1/auth/me");
        MockHttpServletResponse allowedResp = new MockHttpServletResponse();
        AtomicInteger allowedCalls = new AtomicInteger();
        authFilter.doFilter(allowedOwn, allowedResp, new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                allowedCalls.incrementAndGet();
            }
        });
        assertEquals(1, allowedCalls.get());
    }

    @Test
    void detectsUnclassifiedMappingsAndAcceptsKnownOwnerMappings() {
        RestrictedRoutePolicy policy = ServiceLoader.load(RestrictedRoutePolicy.class).findFirst().orElseThrow();

        assertTrue(policy.findUnclassifiedMappings(
                ServiceOwner.AUTH, AppendixDRouteMatrix.byOwner(ServiceOwner.AUTH)).isEmpty());

        List<RouteEntry> rogue = List.of(
                new RouteEntry(ServiceOwner.BOARD, "POST", "/api/v1/boards/rogue", RouteDisposition.REQUIRED),
                new RouteEntry(ServiceOwner.AUTH, "GET", "/api/v1/auth/me", RouteDisposition.REQUIRED),
                new RouteEntry(ServiceOwner.BOARD, "DELETE", "/api/v1/tasks/me", RouteDisposition.REQUIRED));
        List<String> unclassified = policy.findUnclassifiedMappings(ServiceOwner.BOARD, rogue);
        assertEquals(3, unclassified.size());
    }

    @Test
    void rejectsAllPercentEncodedPathSegmentsToPreventMvcRoutingMismatch() {
        RestrictedRoutePolicy policy = new DefaultRestrictedRoutePolicy();
        RouteDecision encodedHealth = policy.evaluate(RouteMatchRequest.gatewayRest(
                "GET", "/api/v1/boards/%68ealth"));
        RouteDecision encodedEmoji = policy.evaluate(RouteMatchRequest.gatewayRest(
                "DELETE",
                "/api/v1/tasks/" + SAMPLE_ID + "/comments/" + SAMPLE_ID + "/reactions/%F0%9F%91%8D"));

        assertFalse(encodedHealth.allowed());
        assertEquals(RouteDecisionReason.DENIED_AMBIGUOUS_ENCODING, encodedHealth.reason());
        assertFalse(encodedEmoji.allowed());
        assertEquals(RouteDecisionReason.DENIED_AMBIGUOUS_ENCODING, encodedEmoji.reason());
    }

    @Test
    @SuppressWarnings("unchecked")
    void managementRegistersRouteFilterAtHighestPrecedence() {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.getBeanFactory().registerSingleton("ready", (java.util.function.BooleanSupplier) () -> true);
            ctx.getBeanFactory().registerSingleton("onShutdown", (Runnable) () -> {});
            ctx.register(Management.class);
            ctx.refresh();

            RestrictedRoutePolicy policy = ctx.getBean(RestrictedRoutePolicy.class);
            assertNotNull(policy);
            assertEquals(AppendixDRouteMatrix.EXPECTED_TOTAL, policy.catalog().size());

            FilterRegistrationBean<RestrictedRouteEnforcementFilter> bean =
                    ctx.getBean("restrictedRouteEnforcementFilter", FilterRegistrationBean.class);
            assertEquals(Ordered.HIGHEST_PRECEDENCE, bean.getOrder());
            assertTrue(bean.getUrlPatterns().contains("/*"));
        }
    }

    @Test
    void discoversRuntimeMappingsAndUsesRealGatewayFilterForForwarding() throws Exception {
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var received = new AtomicReference<List<String>>();
        upstream.createContext("/api/v1/auth/me", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                received.set(List.of(exchange.getRequestMethod(), exchange.getRequestURI().getRawQuery(),
                        headers.getFirst("Authorization"), headers.getFirst("Content-Type"),
                        headers.getFirst("X-DevFlow-Correlation-Id"),
                        String.valueOf(headers.getFirst("X-DevFlow-Untrusted")),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                byte[] response = "{\"updated\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        upstream.start();
        try (var gateway = runGateway("--devflow.split.auth-url=http://127.0.0.1:" + upstream.getAddress().getPort())) {
            var mappings = gateway.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            var handlers = mappings.getHandlerMethods().entrySet().stream()
                    .filter(mapping -> mapping.getValue().getBeanType() == SplitRuntimeEndpoints.class).toList();
            assertFalse(handlers.isEmpty());
            var websocket = new AtomicInteger();
            for (var mapping : handlers) {
                var info = mapping.getKey();
                assertFalse(info.getMethodsCondition().getMethods().isEmpty(), info.toString());
                for (var method : info.getMethodsCondition().getMethods()) {
                    for (String path : info.getPatternValues()) {
                        if ("/ws".equals(path)) {
                            assertEquals("GET", method.name());
                            websocket.incrementAndGet();
                            continue;
                        }
                        assertEquals(1, AppendixDRouteMatrix.ENTRIES.stream().filter(entry ->
                                entry.method().equals(method.name()) && entry.pathTemplate().equals(path)
                                        && entry.disposition() == RouteDisposition.REQUIRED).count(), info.toString());
                    }
                }
            }
            assertEquals(1, websocket.get());

            try (HttpClient client = HttpClient.newHttpClient()) {
                var uri = URI.create("http://127.0.0.1:" + gateway.getWebServer().getPort() + "/api/v1/auth/me");
                var patch = HttpRequest.newBuilder(URI.create(uri + "?return=profile%20data"))
                        .header("Authorization", "Bearer test")
                        .header("Content-Type", "application/json")
                        .header("X-DevFlow-Correlation-Id", "correlation-1")
                        .header("X-DevFlow-Untrusted", "must not reach owner")
                        .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"name\":\"DevFlow\"}"))
                        .build();
                var response = client.send(patch, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode());
                assertEquals("application/json", response.headers().firstValue("Content-Type").orElseThrow());
                assertEquals("{\"updated\":true}", response.body());
                assertEquals(List.of("PATCH", "return=profile%20data", "Bearer test", "application/json",
                        "correlation-1", "null", "{\"name\":\"DevFlow\"}"), received.get());

                var closed = client.send(HttpRequest.newBuilder(uri.resolve("/api/v1/auth/health?workspaceId=test"))
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(404, closed.statusCode());
                assertEquals("ROUTE_CLOSED", MAPPER.readTree(closed.body()).path("code").asText());
            }
        } finally {
            upstream.stop(0);
        }
    }

    @Test
    void upgradesOnlyApprovedOriginsAndAuthenticatesTheStompConnectFrameLive() throws Exception {
        var auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var authCalls = new AtomicInteger();
        var sessionStatus = new AtomicInteger(200);
        String claims = "{\"exp\":" + Instant.now().plusSeconds(300).getEpochSecond() + "}";
        String bearer = "Bearer e30." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(claims.getBytes(StandardCharsets.US_ASCII)) + ".test";
        UUID actor = UUID.randomUUID();
        auth.createContext("/internal/auth/session", exchange -> {
            try (exchange) {
                authCalls.incrementAndGet();
                int status = bearer.equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        ? sessionStatus.get() : 401;
                if (status == 200) {
                    byte[] decision = new ObjectMapper().writeValueAsBytes(Map.of("actorUserId", actor.toString(),
                            "expiresAt", Instant.now().plusSeconds(2).toString()));
                    exchange.sendResponseHeaders(status, decision.length);
                    exchange.getResponseBody().write(decision);
                } else {
                    exchange.sendResponseHeaders(status, -1);
                }
            }
        });
        auth.start();
        try (var gateway = runGateway("--devflow.split.auth-url=http://127.0.0.1:" + auth.getAddress().getPort(),
                     "--DEVFLOW_ALLOWED_ORIGINS=https://approved.devflow.test");
             var client = HttpClient.newHttpClient()) {
            var uri = URI.create("ws://127.0.0.1:" + gateway.getWebServer().getPort() + "/ws");
            for (String origin : List.of("https://evil.example", "null", "", "https://app.devflow.local")) {
                try {
                    stompConnect(client, uri, origin, bearer);
                    throw new AssertionError("Unexpected upgrade for Origin " + origin);
                } catch (ExecutionException denied) {
                    var handshake = (WebSocketHandshakeException) denied.getCause();
                    assertEquals(403, handshake.getResponse().statusCode());
                }
            }
            assertTrue(stompConnect(client, uri, null, null).contains("status:401"));
            assertTrue(stompConnect(client, uri, null, "Bearer dfp_example").contains("status:401"));
            assertEquals(0, authCalls.get());
            assertTrue(stompConnect(client, uri, null, "Bearer forged").contains("status:401"));
            assertTrue(stompConnect(client, uri, "https://approved.devflow.test", bearer)
                    .startsWith("CONNECTED\n"));
            sessionStatus.set(401);
            assertTrue(stompConnect(client, uri, null, bearer).contains("status:401"));
            assertEquals(3, authCalls.get());
        } finally {
            auth.stop(0);
        }
    }

    private static String stompConnect(HttpClient client, URI uri, String origin, String authorization) throws Exception {
        var builder = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(3)).subprotocols("v12.stomp");
        if (origin != null) {
            builder.header("Origin", origin);
        }
        var reply = new CompletableFuture<String>();
        var socket = builder.buildAsync(uri, new WebSocket.Listener() {
            @Override
            public java.util.concurrent.CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
                reply.complete(text.toString());
                return null;
            }
        }).get(5, TimeUnit.SECONDS);
        try {
            String bearer = authorization == null ? "" : "Authorization:" + authorization + "\n";
            socket.sendText("CONNECT\naccept-version:1.2\nhost:devflow\n" + bearer + "\n\0", true)
                    .get(5, TimeUnit.SECONDS);
            return reply.get(5, TimeUnit.SECONDS);
        } finally {
            socket.abort();
        }
    }

    private static ServletWebServerApplicationContext runGateway(String... properties) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("server.port", "0", "management.server.port", "-1",
                "spring.main.banner-mode", "off"));
        app.addInitializers(context -> {
            context.getBeanFactory().registerSingleton("ready", (BooleanSupplier) () -> true);
            context.getBeanFactory().registerSingleton("onShutdown", (Runnable) () -> {});
        });
        return (ServletWebServerApplicationContext) app.run(properties);
    }

    private static void assertNoLeaks(String body, String... forbiddenFragments) {
        for (String fragment : forbiddenFragments) {
            assertFalse(body.contains(fragment), "Response leaked forbidden text '" + fragment + "': " + body);
        }
    }
}
