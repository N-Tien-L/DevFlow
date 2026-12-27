package io.devflow.auth.internal.oauth;

import io.devflow.auth.api.MobileOAuthCompletionResponse;
import io.devflow.auth.api.MobileOAuthIntent;
import io.devflow.auth.internal.BrowserSessionService;
import io.devflow.auth.internal.entity.OAuthIntent;
import io.devflow.auth.internal.entity.OAuthMobileCompletionEntity;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.repository.OAuthMobileCompletionRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Second half of mobile LINK and REAUTH (M-022). The web flow proves that the browser finishing the callback is the
 * one that started it with a cookie; a native app has none. The callback therefore only parks the GitHub identity
 * under a single-use code delivered to the app's deep link, and nothing changes until the same live session returns
 * that code with the PKCE verifier. A leaked authorize URL opened by somebody else ends with an unusable code.
 */
@Service
public class MobileOAuthCompletionService {

    private static final int MAX_CODE_LENGTH = 128;

    private final OAuthMobileCompletionRepository completions;
    private final UserRepository userRepository;
    private final GitHubSignInService signInService;
    private final BrowserSessionService sessions;
    private final OAuthFlowService flows;
    private final VerificationTokenGenerator generator;
    private final GitHubOAuthProperties properties;
    private final MobileOAuthProperties mobileProperties;
    private final AuthMetrics metrics;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public MobileOAuthCompletionService(OAuthMobileCompletionRepository completions, UserRepository userRepository,
                                        GitHubSignInService signInService, BrowserSessionService sessions,
                                        OAuthFlowService flows, VerificationTokenGenerator generator,
                                        GitHubOAuthProperties properties, MobileOAuthProperties mobileProperties,
                                        AuthMetrics metrics, Clock clock,
                                        PlatformTransactionManager transactionManager) {
        this.completions = completions;
        this.userRepository = userRepository;
        this.signInService = signInService;
        this.sessions = sessions;
        this.flows = flows;
        this.generator = generator;
        this.properties = properties;
        this.mobileProperties = mobileProperties;
        this.metrics = metrics;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** Parks the proven identity and returns the raw single-use code for the app's deep link. */
    @Transactional
    public String park(OAuthFlowService.ConsumedFlow flow, GitHubProfile profile) {
        String raw = generator.generateRawToken();
        completions.save(new OAuthMobileCompletionEntity(
                userRepository.findById(flow.userId()).orElseThrow(OAuthFailure::stateInvalid),
                flow.intent(), hash(raw, flow.bindingHash()), profile.id(), profile.login(),
                profile.avatarUrl(), profile.verifiedEmails(), clock.instant().plus(properties.getHandoffTtl())));
        return raw;
    }

    /**
     * Applies a parked LINK or REAUTH once, for the session that started it and only while that session is live.
     * A refused link also spends the code.
     *
     * @throws AuthProblemException 400 {@code OAUTH_HANDOFF_INVALID} or {@code GITHUB_EMAIL_UNVERIFIED},
     *                              401 {@code SESSION_INACTIVE}, 403 {@code REAUTHENTICATION_FAILED},
     *                              409 {@code GITHUB_IDENTITY_IN_USE} or {@code GITHUB_ALREADY_LINKED}
     */
    public MobileOAuthCompletionResponse complete(UserPrincipal session, String code, String codeVerifier) {
        Parked parked = transaction.execute(status -> spend(session, code, codeVerifier));
        if (parked == null) {
            metrics.oauth("mobile_complete", "handoff_invalid");
            throw new AuthProblemException(HttpStatus.BAD_REQUEST, "OAUTH_HANDOFF_INVALID",
                    "This GitHub confirmation is invalid or has expired. Please try again.");
        }
        String intentTag = parked.intent() == OAuthIntent.LINK ? "mobile_link" : "mobile_reauth";
        try {
            MobileOAuthCompletionResponse response;
            if (parked.intent() == OAuthIntent.LINK) {
                link(session, parked.profile());
                response = new MobileOAuthCompletionResponse(MobileOAuthIntent.LINK, null, null);
                metrics.oauth(intentTag, "linked");
            } else {
                String grant = whileLive(session.getId(), session.getTokenVersion(), session.getSessionId(),
                        () -> signInService.reauthenticate(session.getId(), parked.profile()));
                response = new MobileOAuthCompletionResponse(MobileOAuthIntent.REAUTH, grant,
                        properties.getReauthTtl().toSeconds());
                metrics.oauth(intentTag, "reauthenticated");
            }
            return response;
        } catch (OAuthFailure failure) {
            metrics.oauth(intentTag, failure.getOutcome());
            throw problem(failure);
        }
    }

    private void link(UserPrincipal session, GitHubProfile profile) {
        try {
            whileLive(session.getId(), session.getTokenVersion(), session.getSessionId(), () -> {
                signInService.link(session.getId(), profile, mobileProperties.isLinkRequiresAccountEmail());
                return null;
            });
        } catch (DataIntegrityViolationException race) {
            throw new OAuthFailure(OAuthFailure.IDENTITY_IN_USE, "identity_in_use");
        }
    }

    /** Holds the account lock from the check to the commit, so a revocation comes either before or after both. */
    <T> T whileLive(UUID user, int tokenVersion, UUID sessionId, Supplier<T> action) {
        return transaction.execute(status -> {
            sessions.requireLiveSession(user, tokenVersion, sessionId);
            return action.get();
        });
    }

    private Parked spend(UserPrincipal session, String code, String codeVerifier) {
        if (code == null || code.isBlank() || code.length() > MAX_CODE_LENGTH) {
            return null;
        }
        Instant now = clock.instant();
        return completions.findLive(
                        hash(code, flows.sessionBinding(OAuthFlowService.challenge(codeVerifier), session)),
                        session.getId(), now)
                .map(found -> {
                    Parked parked = new Parked(found.getIntent(), new GitHubProfile(found.getProviderUserId(),
                            found.getProviderLogin(), null, found.getAvatarUrl(), found.getVerifiedEmails(), null));
                    return completions.spend(found.getId()) == 1 ? parked : null;
                })
                .orElse(null);
    }

    private String hash(String raw, String binding) {
        return generator.hash(raw + "." + binding);
    }

    private static AuthProblemException problem(OAuthFailure failure) {
        return switch (failure.getCode()) {
            case OAuthFailure.IDENTITY_IN_USE -> new AuthProblemException(HttpStatus.CONFLICT, failure.getCode(),
                    "This GitHub account is already linked to another DevFlow account.");
            case OAuthFailure.ALREADY_LINKED -> new AuthProblemException(HttpStatus.CONFLICT, failure.getCode(),
                    "A GitHub account is already linked.");
            case OAuthFailure.REAUTHENTICATION_FAILED -> new AuthProblemException(HttpStatus.FORBIDDEN,
                    failure.getCode(), "Sign in with the GitHub account linked to this DevFlow account.");
            default -> new AuthProblemException(HttpStatus.BAD_REQUEST, failure.getCode(),
                    "GitHub confirmation failed. Please try again.");
        };
    }

    private record Parked(OAuthIntent intent, GitHubProfile profile) {
    }
}
