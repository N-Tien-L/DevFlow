package io.devflow.split.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.RouteTransport;
import io.devflow.split.contract.route.ServiceOwner;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InternalAuthDecisionControllerTest {
    private static final String CLIENT_CERT = "jakarta.servlet.request.X509Certificate";
    private static final Instant NOW = Instant.parse("2026-12-25T04:05:06Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final LiveInternalAuthDecisionService decisions = mock(LiveInternalAuthDecisionService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new InternalAuthDecisionController(decisions, CLOCK))
            .build();

    @Test
    void tlsPeerAndCallerHeadersAloneCannotSupplyVerifiedAssertion() throws Exception {
        mvc.perform(post(InternalAuthDecisionController.PATH).secure(true)
                        .requestAttr(CLIENT_CERT, certificateChain())
                        .header(SplitAuthHeaders.HEADER_CALLER_SERVICE, "gateway")
                        .header(SplitAuthHeaders.HEADER_ACTOR_ASSERTION, "unverified"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("DENY_UNAUTHORIZED_CALLER"));
        verifyNoInteractions(decisions);
    }

    @Test
    void verifiedAssertionWithoutTlsPeerCannotReachAuth() throws Exception {
        mvc.perform(post(InternalAuthDecisionController.PATH).secure(true)
                        .requestAttr(InternalAuthDecisionController.VERIFIED_REQUEST_ATTRIBUTE, request()))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(decisions);
    }

    @Test
    void authenticatedPrivateRequestUsesVerifiedFieldsAndReturnsNoStore() throws Exception {
        AuthDecisionRequest request = request();
        UUID actor = UUID.randomUUID();
        when(decisions.evaluate(request)).thenReturn(AuthDecisionResponse.allow(actor, UUID.randomUUID(), 1,
                null, request.callerService(), request.assertionId(), NOW, NOW.plusSeconds(2)));
        mvc.perform(post(InternalAuthDecisionController.PATH).secure(true)
                        .requestAttr(CLIENT_CERT, certificateChain())
                        .requestAttr(InternalAuthDecisionController.VERIFIED_REQUEST_ATTRIBUTE, request)
                        .header("X-DevFlow-Actor-Id", UUID.randomUUID()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.actorUserId").value(actor.toString()))
                .andExpect(jsonPath("$.boundAssertionId").value(request.assertionId().toString()));
        verify(decisions).evaluate(request);
    }

    @Test
    void workspaceDeletionIsClosedAtBothGatewayAndAuthOwner() {
        var policy = new DefaultRestrictedRoutePolicy();
        String path = "/api/v1/workspaces/" + UUID.randomUUID();
        RouteDecision gateway = policy.evaluate(RouteMatchRequest.gatewayRest("DELETE", path, null, Map.of()));
        RouteDecision owner = policy.evaluate(RouteMatchRequest.directToOwner(ServiceOwner.AUTH, "DELETE", path, Map.of()));

        assertThat(gateway.allowed()).isFalse();
        assertThat(gateway.httpStatus()).isEqualTo(404);
        assertThat(owner.allowed()).isFalse();
        assertThat(owner.problemCode()).isEqualTo(RouteDecision.CODE_ROUTE_CLOSED);
    }

    private static AuthDecisionRequest request() {
        return new AuthDecisionRequest("gateway", InternalCallerOperation.AUTH_VERIFY_SESSION, RouteTransport.REST,
                CredentialKind.ACCESS_JWT, "token", null, "test", UUID.randomUUID(), NOW, NOW.plusSeconds(2), false);
    }

    private static X509Certificate[] certificateChain() {
        return new X509Certificate[] {mock(X509Certificate.class)};
    }
}
