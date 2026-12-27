package io.devflow.auth.internal.oauth;

import io.devflow.auth.api.MobileOAuthAuthorizeRequest;
import io.devflow.auth.api.SignInMethodsResponse;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.OAuthIntent;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.UserIdentityEntity;
import io.devflow.auth.internal.entity.VerificationTokenType;
import io.devflow.auth.internal.repository.VerificationTokenRepository;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.exception.ConflictException;
import io.devflow.auth.internal.exception.InvalidTokenException;
import io.devflow.auth.internal.repository.PersonalAccessTokenRepository;
import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.SessionRevocationService;
import io.devflow.auth.internal.security.StompSessionCloser;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.support.AuthMetrics;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The signed-in user's own GitHub link (T-049): starting LINK and REAUTH flows, unlinking and listing sign-in
 * methods. Every operation acts on the principal's user id only; no path names a user or an identity.
 */
@Service
public class GitHubIdentityService {

    public static final String NOT_LINKED = "GITHUB_NOT_LINKED";
    public static final String LAST_SIGN_IN_METHOD = "LAST_SIGN_IN_METHOD";
    public static final String PASSWORD_REAUTH_REQUIRED = "PASSWORD_REAUTH_REQUIRED";

    private static final Logger log = LoggerFactory.getLogger(GitHubIdentityService.class);

    private final UserRepository userRepository;
    private final UserIdentityRepository identityRepository;
    private final OAuthFlowService flowService;
    private final ObjectProvider<SessionRevocationService> sessionRevocationService;
    private final ObjectProvider<StompSessionCloser> stompSessionCloser;
    private final AuthMetrics metrics;
    private final PersonalAccessTokenRepository accessTokenRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final VerificationTokenRepository tokenRepository;
    private final Clock clock;

    public GitHubIdentityService(UserRepository userRepository, UserIdentityRepository identityRepository,
                                 OAuthFlowService flowService, ObjectProvider<SessionRevocationService> sessionRevocationService,
                                 ObjectProvider<StompSessionCloser> stompSessionCloser, AuthMetrics metrics,
                                 PersonalAccessTokenRepository accessTokenRepository,
                                 RefreshTokenRepository refreshTokenRepository,
                                 VerificationTokenRepository tokenRepository, Clock clock) {
        this.userRepository = userRepository;
        this.identityRepository = identityRepository;
        this.flowService = flowService;
        this.sessionRevocationService = sessionRevocationService;
        this.stompSessionCloser = stompSessionCloser;
        this.metrics = metrics;
        this.accessTokenRepository = accessTokenRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.tokenRepository = tokenRepository;
        this.clock = clock;
    }

    /** @throws ConflictException {@code GITHUB_ALREADY_LINKED} */
    @Transactional
    public OAuthFlowService.StartedFlow startLink(UserPrincipal session) {
        requireNamedSession(session);
        return flowService.startForSession(OAuthIntent.LINK, requireLinkable(session.getId()), session);
    }

    /** Native mobile LINK or REAUTH (M-022): the same preconditions as the web flows, bound to PKCE, no cookie. */
    @Transactional
    public OAuthFlowService.StartedFlow startMobile(UserPrincipal session, MobileOAuthAuthorizeRequest request) {
        UUID userId = session.getId();
        requireNamedSession(session);
        return switch (request.intent()) {
            case LINK -> flowService.startMobile(request, OAuthIntent.LINK, requireLinkable(userId), session);
            case REAUTH -> flowService.startMobile(request, OAuthIntent.REAUTH,
                    requireReauthenticable(userId), session);
            case LOGIN -> throw new IllegalArgumentException("LOGIN flows have no signed-in user");
        };
    }

    /** An access token from before sessions had IDs cannot say which session must still be live at the end. */
    private static void requireNamedSession(UserPrincipal session) {
        if (session.getSessionId() == null) {
            throw new ConflictException("SESSION_REFRESH_REQUIRED",
                    "Refresh your sign-in before linking or confirming a GitHub account.");
        }
    }

    private UserEntity requireLinkable(UUID userId) {
        UserEntity user = loadUser(userId);
        if (identityRepository.findByUserIdAndProvider(userId, IdentityProvider.GITHUB).isPresent()) {
            metrics.oauth("link", "already_linked");
            throw new ConflictException(OAuthFailure.ALREADY_LINKED, "A GitHub account is already linked.");
        }
        return user;
    }

    /**
     * GitHub re-authentication exists only for accounts without a password (design D3, Risks): an account with a
     * password re-authenticates with it, so a stolen session plus a live GitHub session cannot replace it.
     *
     * @throws AuthProblemException 404 {@code GITHUB_NOT_LINKED}
     * @throws ConflictException    {@code PASSWORD_REAUTH_REQUIRED}
     */
    @Transactional
    public OAuthFlowService.StartedFlow startReauth(UserPrincipal session) {
        requireNamedSession(session);
        return flowService.startForSession(OAuthIntent.REAUTH, requireReauthenticable(session.getId()), session);
    }

    private UserEntity requireReauthenticable(UUID userId) {
        UserEntity user = loadUser(userId);
        if (identityRepository.findByUserIdAndProvider(userId, IdentityProvider.GITHUB).isEmpty()) {
            throw notLinked();
        }
        if (user.getPasswordHash() != null) {
            throw new ConflictException(PASSWORD_REAUTH_REQUIRED, "Confirm with your password instead.");
        }
        return user;
    }

    /**
     * Removes the caller's GitHub link while a password remains, revokes every token issued before (JWTs through
     * the token version, personal access tokens explicitly, as a password reset does) and closes the caller's
     * realtime sessions after commit.
     *
     * @throws AuthProblemException 404 {@code GITHUB_NOT_LINKED}
     * @throws ConflictException    {@code LAST_SIGN_IN_METHOD}
     */
    @Transactional
    public void unlink(UUID userId) {
        UserEntity user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new InvalidTokenException("This account no longer exists."));
        UserIdentityEntity identity = identityRepository.findByUserIdAndProvider(userId, IdentityProvider.GITHUB)
                .orElseThrow(GitHubIdentityService::notLinked);
        if (user.getPasswordHash() == null) {
            metrics.oauth("unlink", "last_sign_in_method");
            throw new ConflictException(LAST_SIGN_IN_METHOD,
                    "Set a password with \"Forgot password\" before unlinking GitHub, your only sign-in method.");
        }
        identityRepository.deleteIdentity(identity.getId());
        // deleteIdentity clears the persistence context: reload, bump the version and flush it now, so it does not
        // depend on the next modifying query flushing before it clears the context again.
        userRepository.findById(userId).ifPresent(reloaded -> {
            reloaded.revokeSessions();
            userRepository.saveAndFlush(reloaded);
        });
        // A PAT minted through a GitHub session that is being cut off must not outlive it.
        Instant now = clock.instant();
        refreshTokenRepository.revokeAllForUser(userId, now);
        accessTokenRepository.revokeAllForUser(userId, now);
        // A GitHub sign-in finished just before the unlink must not still be exchangeable for fresh JWTs.
        tokenRepository.invalidateActiveTokens(userId, VerificationTokenType.OAUTH_HANDOFF, now);
        tokenRepository.invalidateActiveTokens(userId, VerificationTokenType.OAUTH_MOBILE_HANDOFF, now);
        signOutAfterCommit(userId);
    }

    @Transactional(readOnly = true)
    public SignInMethodsResponse signInMethods(UUID userId) {
        UserEntity user = loadUser(userId);
        SignInMethodsResponse.GitHubIdentity github = identityRepository
                .findByUserIdAndProvider(userId, IdentityProvider.GITHUB)
                .map(identity -> new SignInMethodsResponse.GitHubIdentity(identity.getProviderLogin(),
                        identity.getLinkedAt()))
                .orElse(null);
        return new SignInMethodsResponse(user.getPasswordHash() != null, github);
    }

    private UserEntity loadUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new InvalidTokenException("This account no longer exists."));
    }

    private static AuthProblemException notLinked() {
        return new AuthProblemException(HttpStatus.NOT_FOUND, NOT_LINKED, "No GitHub account is linked.");
    }

    private void signOutAfterCommit(UUID userId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                metrics.oauth("unlink", "unlinked");
                log.info("User {} unlinked their GitHub account", userId);
                sessionRevocationService.ifAvailable(cache -> cache.evict(userId));
                // Off this thread: the transaction releases its connection only after this callback returns.
                stompSessionCloser.ifAvailable(sockets -> sockets.closeSessions(userId, "GitHub unlink"));
            }
        });
    }
}
