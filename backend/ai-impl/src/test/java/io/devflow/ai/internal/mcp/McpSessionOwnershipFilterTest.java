package io.devflow.ai.internal.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class McpSessionOwnershipFilterTest {

    private static final String SESSION = "0f8fad5b-d9cb-469f-a165-70867728950e";

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final McpSessionRegistry registry = new McpSessionRegistry(100, 3, Duration.ofHours(1), meters);
    private final McpSessionOwnershipFilter filter = new McpSessionOwnershipFilter("/sse", "/mcp/message", registry);
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void authenticateAlice() {
        authenticate(alice);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void bindsTheSessionBeforeTheEndpointEventLeavesAndForgetsItWhenTheStreamCompletes() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/sse");
        request.setAsyncSupported(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean boundBeforeWrite = new AtomicBoolean();
        FilterChain sdk = (req, res) -> {
            req.startAsync();
            var out = res.getOutputStream();
            out.write("id:".getBytes(StandardCharsets.UTF_8));
            boundBeforeWrite.set(registry.ownerOf(SESSION).isEmpty());
            out.write((SESSION + "\nevent:endpoint\ndata:/mcp/message?sessionId=" + SESSION + "\n\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.flush();
        };

        filter.doFilter(request, response, sdk);

        assertThat(boundBeforeWrite).isTrue();
        assertThat(response.getContentAsString()).contains("data:/mcp/message?sessionId=" + SESSION);
        assertThat(registry.ownerOf(SESSION)).contains(alice);
        assertThat(meters.get(McpSessionRegistry.SESSIONS_GAUGE).gauge().value()).isEqualTo(1);

        ((MockAsyncContext) request.getAsyncContext()).complete();

        assertThat(registry.ownerOf(SESSION)).isEmpty();
        assertThat(registry.size()).isZero();
    }

    @Test
    void foreignAndUnknownSessionsGetTheSameRejectionAndNeverReachTheSdk() throws Exception {
        registry.register(SESSION, alice);
        authenticate(bob);

        MockHttpServletResponse foreign = post(SESSION);
        MockHttpServletResponse unknown = post(UUID.randomUUID().toString());

        assertThat(List.of(foreign.getStatus(), unknown.getStatus())).containsOnly(404);
        assertThat(foreign.getContentAsString()).isEqualTo(unknown.getContentAsString())
                .doesNotContain(SESSION).doesNotContain("Exception");
        assertThat(foreign.getHeader("X-Reached-Sdk")).isNull();
    }

    @Test
    void whereTokensAreKnownTheSessionBelongsToTheOneThatOpenedIt() throws Exception {
        UUID token = UUID.randomUUID();
        registry.register(SESSION, alice, token);

        authenticate(caller(alice, token));
        assertThat(post(SESSION).getHeader("X-Reached-Sdk")).isEqualTo("yes");
        for (AuthenticatedActor other : List.<AuthenticatedActor>of(caller(alice, UUID.randomUUID()), () -> alice,
                caller(bob, token))) {
            authenticate(other);
            MockHttpServletResponse refused = post(SESSION);
            assertThat(refused.getStatus()).isEqualTo(404);
            assertThat(refused.getHeader("X-Reached-Sdk")).isNull();
        }
    }

    @Test
    void anOpenedStreamNamesItsSessionAndItsToken() throws Exception {
        UUID token = UUID.randomUUID();
        authenticate(caller(alice, token));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/sse");
        request.setAsyncSupported(true);

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            req.startAsync();
            res.getOutputStream().write(("data:/mcp/message?sessionId=" + SESSION + "\n\n")
                    .getBytes(StandardCharsets.UTF_8));
        });

        assertThat(request.getAttribute(McpSessionOwnershipFilter.SESSION_ID)).isEqualTo(SESSION);
        assertThat(registry.isBound(SESSION)).isTrue();
        assertThat(registry.isOwnedBy(SESSION, alice, token)).isTrue();
        assertThat(registry.isOwnedBy(SESSION, alice, null)).isFalse();
    }

    @Test
    void percentEncodedPathsCannotSkipTheOwnerCheck() throws Exception {
        registry.register(SESSION, alice);
        authenticate(bob);

        for (String uri : List.of("/mcp/%6Dessage", "/%6Dcp/message", "/mcp/messag%65")) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
            request.setParameter("sessionId", SESSION);
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response,
                    (req, res) -> ((MockHttpServletResponse) res).setHeader("X-Reached-Sdk", "yes"));

            assertThat(response.getStatus()).as(uri).isEqualTo(404);
            assertThat(response.getHeader("X-Reached-Sdk")).as(uri).isNull();
        }
    }

    @Test
    void ownerMessagesReachTheSdk() throws Exception {
        registry.register(SESSION, alice);

        MockHttpServletResponse response = post(SESSION);

        assertThat(response.getHeader("X-Reached-Sdk")).isEqualTo("yes");
    }

    @Test
    void otherPathsAreNotFiltered() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/ai/health");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setHeader("X-Next", "yes"));

        assertThat(response.getHeader("X-Next")).isEqualTo("yes");
    }

    private MockHttpServletResponse post(String sessionId) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp/message");
        request.setParameter("sessionId", sessionId);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setHeader("X-Reached-Sdk", "yes"));
        return response;
    }

    private static McpCaller caller(UUID userId, UUID tokenId) {
        return new McpCaller() {
            @Override public UUID userId() { return userId; }
            @Override public UUID tokenId() { return tokenId; }
        };
    }

    private static void authenticate(UUID userId) {
        authenticate(() -> userId);
    }

    private static void authenticate(AuthenticatedActor actor) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of()));
    }
}
