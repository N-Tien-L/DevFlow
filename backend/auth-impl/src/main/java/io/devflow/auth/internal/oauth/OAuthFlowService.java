package io.devflow.auth.internal.oauth;

import io.devflow.auth.internal.entity.OAuthFlowEntity;
import io.devflow.auth.internal.entity.OAuthIntent;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.repository.OAuthFlowRepository;
import io.devflow.auth.internal.verification.VerificationProperties;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Starts and consumes GitHub authorization requests (T-049, design D2).
 *
 * <p>Starting a flow stores the SHA-256 of a random {@code state}, the PKCE verifier, the intent, the user (for LINK
 * and REAUTH) and the SHA-256 of a random browser-binding nonce that the caller puts in an HttpOnly cookie. The
 * callback is honoured only once ({@code consumed_at}), within the flow lifetime and only with the same cookie, which
 * prevents replay and login CSRF.
 */
@Service
public class OAuthFlowService {

    public static final String CALLBACK_PATH = "/api/v1/auth/oauth/github/callback";
    static final String SCOPES = "read:user user:email";
    /** 32 random bytes, base64url without padding. */
    private static final Pattern STATE = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private final OAuthFlowRepository flowRepository;
    private final VerificationTokenGenerator generator;
    private final GitHubOAuthProperties properties;
    private final VerificationProperties verificationProperties;
    private final Clock clock;

    public OAuthFlowService(OAuthFlowRepository flowRepository, VerificationTokenGenerator generator,
                            GitHubOAuthProperties properties, VerificationProperties verificationProperties,
                            Clock clock) {
        this.flowRepository = flowRepository;
        this.generator = generator;
        this.properties = properties;
        this.verificationProperties = verificationProperties;
        this.clock = clock;
    }

    /** The authorize URL to send the browser to, and the raw binding nonce for the flow cookie. */
    public record StartedFlow(String authorizationUrl, String bindingNonce) {
        @Override
        public String toString() {
            return "StartedFlow[authorizationUrl=***, bindingNonce=***]";
        }
    }

    /** A consumed flow: what the callback may do and the PKCE verifier GitHub needs for the code exchange. */
    public record ConsumedFlow(OAuthIntent intent, UUID userId, String codeVerifier, UUID familyId,
                               Integer sessionTokenVersion) {
        @Override
        public String toString() {
            return "ConsumedFlow[intent=" + intent + ", userId=" + userId + ", codeVerifier=***]";
        }
    }

    /**
     * @param user null for {@link OAuthIntent#LOGIN}, the signed-in user for LINK and REAUTH
     */
    @Transactional
    public StartedFlow start(OAuthIntent intent, UserEntity user) {
        return start(intent, user, null);
    }

    @Transactional
    public StartedFlow start(OAuthIntent intent, UserEntity user, UUID family) {
        String state = generator.generateRawToken();
        String verifier = generator.generateRawToken();
        String binding = generator.generateRawToken();
        Instant expiresAt = clock.instant().plus(properties.getFlowTtl());
        flowRepository.save(new OAuthFlowEntity(generator.hash(state), generator.hash(binding), intent, user,
                verifier, expiresAt, family));

        UriComponentsBuilder url = UriComponentsBuilder.fromUriString(properties.getAuthorizeUrl())
                .queryParam("client_id", properties.getClientId())
                .queryParam("redirect_uri", redirectUri())
                .queryParam("scope", SCOPES)
                .queryParam("state", state)
                .queryParam("code_challenge", challenge(verifier))
                .queryParam("code_challenge_method", "S256");
        if (intent != OAuthIntent.LOGIN) {
            // Shows which GitHub account is about to be linked or used to re-authenticate.
            url.queryParam("prompt", "select_account");
        }
        return new StartedFlow(url.encode().build().toUriString(), binding);
    }

    /**
     * Consumes the flow named by {@code state}, once, if it is live and the binding cookie matches.
     *
     * @throws OAuthFailure {@code OAUTH_STATE_INVALID} for a malformed, unknown, used or expired state, or a missing
     *                      or wrong binding cookie
     */
    @Transactional(noRollbackFor = OAuthFailure.class)
    public ConsumedFlow consume(String state, String bindingNonce) {
        if (state == null || !STATE.matcher(state).matches()) {
            throw OAuthFailure.stateInvalid();
        }
        OAuthFlowEntity flow = flowRepository.findByStateHash(generator.hash(state))
                .orElseThrow(OAuthFailure::stateInvalid);
        String verifier = flow.getCodeVerifier();
        OAuthIntent intent = flow.getIntent();
        UUID userId = flow.getUser() == null ? null : flow.getUser().getId();
        String bindingHash = flow.getBindingHash();

        // Consumed before the cookie check: a state seen once is spent, whoever presented it.
        if (flowRepository.consume(flow.getId(), clock.instant()) != 1) {
            throw OAuthFailure.stateInvalid();
        }
        if (bindingNonce == null || bindingNonce.length() > 128 || !MessageDigest.isEqual(
                generator.hash(bindingNonce).getBytes(StandardCharsets.US_ASCII),
                bindingHash.getBytes(StandardCharsets.US_ASCII))) {
            throw OAuthFailure.stateInvalid();
        }
        return new ConsumedFlow(intent, userId, verifier, flow.getFamilyId(), flow.getSessionTokenVersion());
    }

    /**
     * Looks up the intent of a flow without consuming it, so an early failure (e.g. a malformed code) can still be
     * redirected to the right page. Unknown state gives LOGIN.
     */
    @Transactional(readOnly = true)
    public OAuthIntent peekIntent(String state) {
        if (state == null || !STATE.matcher(state).matches()) {
            return OAuthIntent.LOGIN;
        }
        return flowRepository.findByStateHash(generator.hash(state))
                .map(OAuthFlowEntity::getIntent)
                .orElse(OAuthIntent.LOGIN);
    }

    /** {@code FRONTEND_BASE_URL} + callback path: the API is same-origin with the SPA in every environment. */
    public String redirectUri() {
        return UriComponentsBuilder.fromUriString(verificationProperties.getFrontendBaseUrl())
                .path(CALLBACK_PATH).build().toUriString();
    }

    static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }
}
