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
import io.devflow.split.Management;
import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteDisposition;
import io.devflow.split.contract.route.RouteEntry;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.ServiceOwner;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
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

        @PostMapping("/api/v1/auth/register")
        String register() {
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

        String body = mvc.perform(post("/api/v1/auth/register")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").exists())
                .andExpect(jsonPath("$.title").value("Route closed"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value(RouteDecision.CODE_ROUTE_CLOSED))
                .andExpect(jsonPath("$.detail").isString())
                .andReturn().getResponse().getContentAsString();

        assertNoLeaks(body, "register", "Exception", "at io.devflow", "AUTH");
        assertEquals(0, controller.invocations.get());
    }

    @Test
    void deniesOptionalRouteByDefaultAndAllowsWhenExplicitlyEnabled() throws Exception {
        ProbeController controller = new ProbeController();
        String path = "/api/v1/ai/tasks/" + SAMPLE_ID + "/summary";

        MockMvc closedMvc = buildMockMvc(new DefaultRestrictedRoutePolicy(), controller);
        closedMvc.perform(post(path).header("Authorization", "Bearer valid-token"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(RouteDecision.CODE_ROUTE_CLOSED))
                .andExpect(jsonPath("$.status").value(404));
        assertEquals(0, controller.invocations.get());

        RouteEntry optionalSummary = new RouteEntry(
                ServiceOwner.AI, "POST", "/api/v1/ai/tasks/{taskId}/summary", RouteDisposition.OPTIONAL);
        DefaultRestrictedRoutePolicy enabledPolicy =
                new DefaultRestrictedRoutePolicy(AppendixDRouteMatrix.ENTRIES, Set.of(optionalSummary));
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
        MockHttpServletRequest closedOwn = new MockHttpServletRequest("POST", "/api/v1/auth/register");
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

    private static void assertNoLeaks(String body, String... forbiddenFragments) {
        for (String fragment : forbiddenFragments) {
            assertFalse(body.contains(fragment), "Response leaked forbidden text '" + fragment + "': " + body);
        }
    }
}
