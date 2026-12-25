package io.devflow.split.contract.auth;

import java.util.UUID;

/**
 * Frozen private Auth verification and decision SPI (design.md §2, §5).
 *
 * <p>Every JWT action checks live account state, {@code token_version}, and owned {@code sid}
 * against active {@code refresh_tokens} family liveness (with rotation grace), with no 30-second
 * positive cache. Required Auth/Redis check failures fail closed with HTTP 503.
 */
public interface InternalAuthDecisionService {

    /** Evaluates caller, transport, credential, live session/revocation state, and optional workspace scope. */
    AuthDecisionResponse evaluate(AuthDecisionRequest request);

    /**
     * Checks whether an OAuth provider identity is explicitly prebound for demo sign-in
     * (never auto-links by email, activates, replaces, or creates users in restricted mode).
     */
    boolean isPreboundOAuthIdentityAllowed(long githubUserId, String githubEmail);

    /** Immediately revokes one session family; subsequent checks must reject with zero positive-cache lag. */
    void revokeSessionFamily(UUID userId, UUID sessionId);

    /** Immediately revokes all sessions for a user (password change / account revocation). */
    void revokeAllUserSessions(UUID userId);
}
