package io.devflow.auth.internal.support;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Micrometer counters for auth business events (exported via /actuator/prometheus).
 * Falls back to an in-memory registry when no exporter is configured (module slice tests).
 */
@Component
public class AuthMetrics {

    private final MeterRegistry registry;

    public AuthMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this.registry = registryProvider.getIfAvailable(SimpleMeterRegistry::new);
    }

    /**
     * GitHub sign-in. Mobile intents include mobile_authorize, mobile_login, mobile_link, mobile_reauth (whose
     * callback outcome is {@code authorized}), mobile_exchange and mobile_complete.
     * {@code intent}: login | link | reauth | unlink | mfa_enrollment; {@code outcome}: signed_in | created |
     * linked | reauthenticated | link_required | email_unverified | email_domain_rejected | state_invalid |
     * cancelled | provider_unavailable | identity_in_use | already_linked | reauthentication_failed |
     * handoff_invalid | unlinked | last_sign_in_method
     */
    public void oauth(String intent, String outcome) {
        registry.counter("devflow.auth.oauth", "intent", intent, "outcome", outcome).increment();
    }

    /** Bounded outcomes for sign-in challenge issuance and verification. */
    public void mfaSignIn(String outcome) {
        registry.counter("devflow.auth.mfa.sign_in", "outcome", outcome).increment();
    }

    /** Committed settings operations: enrollment_started, activated or codes_replaced. */
    public void mfaSettings(String operation) {
        registry.counter("devflow.auth.mfa.settings", "operation", operation).increment();
    }

    /** Redacted seed protection failures with a fixed reason set. */
    public void mfaSeedProtectionFailure(String reason) {
        registry.counter("devflow.auth.mfa.seed_protection.failure", "reason", reason).increment();
    }

    /** {@code result}: success | invalid_current | password_not_set */
    public void passwordChanged(String result) {
        registry.counter("devflow.auth.password_changed", "result", result).increment();
    }

    /** Duration of the GitHub calls of one OAuth callback (code exchange plus profile reads). */
    public void githubOAuthLatency(long nanos) {
        registry.timer("devflow.auth.oauth.github.latency").record(nanos, java.util.concurrent.TimeUnit.NANOSECONDS);
    }

    /** {@code outcome}: created | existing_pending | existing_active | budget_skipped | race */
    public void registration(String outcome) {
        registry.counter("devflow.auth.registration", "outcome", outcome).increment();
    }

    /** {@code outcome}: rotated | grace | reuse_detected | rejected */
    public void refresh(String outcome) {
        registry.counter("devflow.auth.refresh", "outcome", outcome).increment();
    }

    /** {@code result}: success | invalid | expired */
    public void verification(String result) {
        registry.counter("devflow.auth.email_verification", "result", result).increment();
    }

    /** {@code result}: sent | skipped */
    public void resendVerification(String result) {
        registry.counter("devflow.auth.verification_resend", "result", result).increment();
    }

    /** {@code result}: sent | failed | rejected */
    public void verificationEmail(String result) {
        registry.counter("devflow.auth.verification_email", "result", result).increment();
    }

    /** {@code result}: sent | failed | rejected */
    public void existingAccountEmail(String result) {
        registry.counter("devflow.auth.existing_account_email", "result", result).increment();
    }

    /** {@code reason}: unverified */
    public void loginBlocked(String reason) {
        registry.counter("devflow.auth.login_blocked", "reason", reason).increment();
    }

    /**
     * {@code check}: turnstile | disposable_email | mx;
     * {@code result}: passed | rejected | missing | unavailable | unknown
     */
    public void antiAbuse(String check, String result) {
        registry.counter("devflow.auth.anti_abuse", "check", check, "result", result).increment();
    }

    /** {@code result}: success | limit_reached */
    public void workspaceCreated(String result) {
        registry.counter("devflow.auth.workspace_created", "result", result).increment();
    }

    /** {@code result}: created | already_pending | limit_reached | forbidden */
    public void workspaceInvitation(String result) {
        registry.counter("devflow.auth.workspace_invitation", "result", result).increment();
    }

    /** Board gave split Auth no usable answer about the default board of a workspace. */
    public void defaultBoardUnavailable() {
        registry.counter("devflow.auth.default_board.unavailable").increment();
    }

    /** Board gave split Auth no usable answer about its rows of the combined audit log. */
    public void auditSourceUnavailable() {
        registry.counter("devflow.auth.audit_source.unavailable").increment();
    }

    /** {@code result}: success | already_member | invalid | expired | email_mismatch */
    public void workspaceInvitationAccept(String result) {
        registry.counter("devflow.auth.workspace_invitation_accept", "result", result).increment();
    }

    /** {@code result}: success | not_found */
    public void workspaceInvitationRevoke(String result) {
        registry.counter("devflow.auth.workspace_invitation_revoke", "result", result).increment();
    }

    /** {@code result}: sent | failed | rejected */
    public void workspaceInvitationEmail(String result) {
        registry.counter("devflow.auth.workspace_invitation_email", "result", result).increment();
    }

    /** {@code result}: success | limit_reached */
    public void personalAccessTokenCreated(String result) {
        registry.counter("devflow.auth.pat_created", "result", result).increment();
    }

    /** {@code result}: success | not_found */
    public void personalAccessTokenRevoked(String result) {
        registry.counter("devflow.auth.pat_revoked", "result", result).increment();
    }

    /** {@code result}: success | malformed | invalid | revoked | expired | inactive_user | rate_limited */
    public void personalAccessTokenAuth(String result) {
        registry.counter("devflow.auth.pat_auth", "result", result).increment();
    }

    /** {@code result}: requested | skipped | success | invalid | expired */
    public void passwordReset(String result) {
        registry.counter("devflow.auth.password_reset", "result", result).increment();
    }

    /** {@code kind}: reset_link | password_changed; {@code result}: sent | failed | rejected */
    public void passwordResetEmail(String kind, String result) {
        registry.counter("devflow.auth.password_reset_email", "kind", kind, "result", result).increment();
    }

    /** {@code result}: success | reauthentication_failed | ownership_transfer_required */
    public void accountDeleted(String result) {
        registry.counter("devflow.auth.account_deleted", "result", result).increment();
    }

    /** {@code result}: success | forbidden | invalid_target */
    public void workspaceOwnershipTransferred(String result) {
        registry.counter("devflow.auth.workspace_ownership_transferred", "result", result).increment();
    }

    /** {@code action}: role_changed | removed; {@code result}: success | forbidden | invalid_target | owner */
    public void workspaceMemberManaged(String action, String result) {
        registry.counter("devflow.auth.workspace_member_managed", "action", action, "result", result).increment();
    }

    public void sessionRevoked(String mode) {
        registry.counter("devflow.auth.session_revoked", "mode", mode).increment();
    }

    public void purged(String kind, int count) {
        registry.counter("devflow.auth.purged", "kind", kind).increment(count);
    }

    public void cleanupFailed(String kind) {
        registry.counter("devflow.auth.cleanup_failures", "kind", kind).increment();
    }
}
