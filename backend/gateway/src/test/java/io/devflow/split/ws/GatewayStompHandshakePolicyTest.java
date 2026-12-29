package io.devflow.split.ws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteTransport;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Gate A transport and WSS handshake policy tests (T-085 tasks.md 5.4).
 */
class GatewayStompHandshakePolicyTest {

    private static final String SAMPLE_JWT = "Bearer eyJhbGciOiJFZERTQSJ9.eyJzdWIiOiIxIn0.sig";
    private static final String SAMPLE_PAT = "Bearer dfp_0123456789abABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-a";

    @Test
    void givenNativeClientWithoutOrigin_whenHandshakingWs_thenAllowed() {
        GatewayStompHandshakePolicy policy = new GatewayStompHandshakePolicy(
                Set.of("https://demo.devflow.example"), false);

        var decision = policy.evaluateHandshakeOrigin(false, null);

        assertTrue(decision.allowed());
        assertEquals(101, decision.httpStatus());
    }

    @Test
    void givenNullEmptyOrUnapprovedBrowserOrigin_whenHandshakingWs_thenDenied403() {
        GatewayStompHandshakePolicy policy = new GatewayStompHandshakePolicy(
                Set.of("https://demo.devflow.example"), false);

        for (String badOrigin : new String[] {null, "", "   ", "null", "NULL", "http://demo.devflow.example",
                "https://evil.example"}) {
            var decision = policy.evaluateHandshakeOrigin(true, badOrigin);
            assertFalse(decision.allowed(), "Expected 403 for origin: " + badOrigin);
            assertEquals(403, decision.httpStatus());
            assertEquals(GatewayStompHandshakePolicy.CODE_ORIGIN_FORBIDDEN, decision.problemCode());
        }

        var approved = policy.evaluateHandshakeOrigin(true, "https://demo.devflow.example");
        assertTrue(approved.allowed());
    }

    @Test
    void givenMissingStompCredentialsOrPatOnRestAndStomp_whenEvaluating_thenDenied401() {
        GatewayStompHandshakePolicy policy = new GatewayStompHandshakePolicy(
                Set.of("https://demo.devflow.example"), false);

        var missingStomp = policy.evaluateTransportCredential(RouteTransport.STOMP, "/ws", null);
        var patOnStomp = policy.evaluateTransportCredential(RouteTransport.STOMP, "/ws", SAMPLE_PAT);
        var patOnRest = policy.evaluateTransportCredential(RouteTransport.REST, "/api/v1/boards", SAMPLE_PAT);
        var jwtOnStomp = policy.evaluateTransportCredential(RouteTransport.STOMP, "/ws", SAMPLE_JWT);
        var jwtOnRest = policy.evaluateTransportCredential(RouteTransport.REST, "/api/v1/boards", SAMPLE_JWT);

        assertFalse(missingStomp.allowed());
        assertEquals(401, missingStomp.httpStatus());
        assertEquals(GatewayStompHandshakePolicy.CODE_STOMP_AUTH_REQUIRED, missingStomp.problemCode());

        assertFalse(patOnStomp.allowed());
        assertEquals(401, patOnStomp.httpStatus());
        assertEquals(RouteDecision.CODE_CREDENTIAL_TRANSPORT_MISMATCH, patOnStomp.problemCode());

        assertFalse(patOnRest.allowed());
        assertEquals(401, patOnRest.httpStatus());
        assertEquals(RouteDecision.CODE_CREDENTIAL_TRANSPORT_MISMATCH, patOnRest.problemCode());

        assertTrue(jwtOnStomp.allowed());
        assertEquals(CredentialKind.ACCESS_JWT, jwtOnStomp.expectedCredentialKind());
        assertTrue(jwtOnRest.allowed());
        assertEquals(CredentialKind.ACCESS_JWT, jwtOnRest.expectedCredentialKind());
    }

    @Test
    void givenMcpTransport_whenDefaultClosedOrEnabledProfile_thenEnforcesClosedDefaultAndPatOnly() {
        GatewayStompHandshakePolicy closedPolicy = new GatewayStompHandshakePolicy(
                Set.of("https://demo.devflow.example"), false);
        var closedMcp = closedPolicy.evaluateTransportCredential(RouteTransport.MCP, "/sse", SAMPLE_PAT);
        assertFalse(closedMcp.allowed());
        assertEquals(404, closedMcp.httpStatus());
        assertEquals(RouteDecisionReason.DENIED_OPTIONAL_CLOSED, closedMcp.reason());

        GatewayStompHandshakePolicy enabledPolicy = new GatewayStompHandshakePolicy(
                Set.of("https://demo.devflow.example"), true);
        var jwtOnSse = enabledPolicy.evaluateTransportCredential(RouteTransport.MCP, "/sse", SAMPLE_JWT);
        var jwtOnMcpMessage = enabledPolicy.evaluateTransportCredential(
                RouteTransport.MCP, "/mcp/message", SAMPLE_JWT);
        var patOnSse = enabledPolicy.evaluateTransportCredential(RouteTransport.MCP, "/sse", SAMPLE_PAT);
        var patOnMcpMessage = enabledPolicy.evaluateTransportCredential(
                RouteTransport.MCP, "/mcp/message", SAMPLE_PAT);

        assertFalse(jwtOnSse.allowed());
        assertEquals(401, jwtOnSse.httpStatus());
        assertFalse(jwtOnMcpMessage.allowed());
        assertEquals(401, jwtOnMcpMessage.httpStatus());

        assertTrue(patOnSse.allowed());
        assertEquals(CredentialKind.PERSONAL_ACCESS_TOKEN, patOnSse.expectedCredentialKind());
        assertTrue(patOnMcpMessage.allowed());
        assertEquals(CredentialKind.PERSONAL_ACCESS_TOKEN, patOnMcpMessage.expectedCredentialKind());
    }
}
