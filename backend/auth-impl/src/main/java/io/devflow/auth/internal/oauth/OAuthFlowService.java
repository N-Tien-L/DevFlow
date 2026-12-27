package io.devflow.auth.internal.oauth;

import io.devflow.auth.api.MobileOAuthAuthorizeRequest;
import io.devflow.auth.internal.entity.OAuthClientType;
import io.devflow.auth.internal.entity.OAuthFlowEntity;
import io.devflow.auth.internal.entity.OAuthIntent;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.exception.AuthProblemException;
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
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Starts and consumes GitHub authorization requests (T-049, M-003).
 *
 * <p>Web flows store SHA-256 digests of {@code state} and a browser-binding nonce in an HttpOnly cookie.
 * Mobile flows omit cookies, require PKCE {@code S256} and an exact-match redirect URI allowlist, and store
 * {@code SHA-256(pkce_code_challenge)} in {@code binding_hash}. Both channels are single use ({@code consumed_at}).
 */
@Service
public class OAuthFlowService {

    public static final String CALLBACK_PATH = "/api/v1/auth/oauth/github/callback";
    static final String SCOPES = "read:user user:email";
    /** 32 random bytes, base64url without padding. */
    private static final Pattern STATE = Pattern.compile("^[A-Za-z0-9_-]{43}$");
    /** Binding of a web LINK or REAUTH: the nonce, then the session that started it. */
    private static final Pattern SESSION_BINDING =
            Pattern.compile("^[A-Za-z0-9_-]{43}\\.([0-9a-f-]{36})\\.([0-9]{1,9})$");
    /** RFC 7636 S256 code challenge: SHA-256 digest encoded as base64url without padding. */
    private static final Pattern PKCE_CHALLENGE = Pattern.compile("^[A-Za-z0-9_-]{43}$");
    /** RFC 7636 code verifier: 43..128 unreserved URI characters. */
    private static final Pattern PKCE_VERIFIER = Pattern.compile("^[A-Za-z0-9\\-._~]{43,128}$");
    /** Client-generated CSRF state for mobile PKCE flows. */
    private static final Pattern CLIENT_STATE = Pattern.compile("^[A-Za-z0-9._~-]{16,128}$");

    private final OAuthFlowRepository flowRepository;
    private final VerificationTokenGenerator generator;
    private final GitHubOAuthProperties properties;
    private final MobileOAuthProperties mobileProperties;
    private final VerificationProperties verificationProperties;
    private final Clock clock;

    public OAuthFlowService(OAuthFlowRepository flowRepository, VerificationTokenGenerator generator,
                            GitHubOAuthProperties properties, MobileOAuthProperties mobileProperties,
                            VerificationProperties verificationProperties, Clock clock) {
        this.flowRepository = flowRepository;
        this.generator = generator;
        this.properties = properties;
        this.mobileProperties = mobileProperties;
        this.verificationProperties = verificationProperties;
        this.clock = clock;
    }

    /** The authorize URL to send the browser/app to, and the raw binding nonce for web flow cookies (null for mobile). */
    public record StartedFlow(String authorizationUrl, String bindingNonce) {
        @Override
        public String toString() {
            return "StartedFlow[authorizationUrl=***, bindingNonce=***]";
        }
    }

    /** Hint looked up without consuming the flow so early callback failures route back to the right channel. */
    public record FlowHint(OAuthClientType clientType, OAuthIntent intent, String mobileRedirectUri, String clientState) {
        static final FlowHint WEB_LOGIN = new FlowHint(OAuthClientType.WEB, OAuthIntent.LOGIN, null, null);

        public boolean isMobile() {
            return clientType == OAuthClientType.MOBILE;
        }

        @Override
        public String toString() {
            return "FlowHint[clientType=" + clientType + ", intent=" + intent + ", clientState=***]";
        }
    }

    /** A consumed flow: what the callback may do and the PKCE verifier GitHub needs for the code exchange. */
    public record ConsumedFlow(OAuthIntent intent, UUID userId, String codeVerifier, OAuthClientType clientType,
                               String pkceCodeChallenge, String mobileRedirectUri, String clientState,
                               UUID familyId, Integer sessionTokenVersion, String bindingHash) {
        public boolean isMobile() {
            return clientType == OAuthClientType.MOBILE;
        }

        @Override
        public String toString() {
            return "ConsumedFlow[intent=" + intent + ", userId=" + userId + ", clientType=" + clientType
                    + ", codeVerifier=***, pkceCodeChallenge=***, clientState=***]";
        }
    }

    /**
     * Starts a cookie-bound web flow that belongs to no session.
     *
     * @param user null for {@link OAuthIntent#LOGIN}
     */
    @Transactional
    public StartedFlow start(OAuthIntent intent, UserEntity user) {
        return start(intent, user, null);
    }

    @Transactional
    public StartedFlow start(OAuthIntent intent, UserEntity user, UUID family) {
        return start(intent, user, family, generator.generateRawToken());
    }

    /**
     * Starts a web LINK or REAUTH. The callback carries no access token, so the cookie names the session that must
     * still be live then. Only the hash of the whole value is stored, so the browser cannot name another one.
     */
    @Transactional
    public StartedFlow startForSession(OAuthIntent intent, UserEntity user, UserPrincipal session) {
        return start(intent, user, null, generator.generateRawToken() + "." + session.getSessionId() + "."
                + session.getTokenVersion());
    }

    private StartedFlow start(OAuthIntent intent, UserEntity user, UUID family, String binding) {
        String state = generator.generateRawToken();
        String verifier = generator.generateRawToken();
        Instant expiresAt = clock.instant().plus(properties.getFlowTtl());
        flowRepository.save(new OAuthFlowEntity(generator.hash(state), generator.hash(binding), intent, user,
                verifier, expiresAt, family));

        return new StartedFlow(buildAuthorizeUrl(state, verifier, intent), binding);
    }

    /**
     * Starts a cookie-less native mobile flow bound to client PKCE {@code S256}.
     * Rejects non-{@code S256} methods, malformed challenge/state, or non-allowlisted redirect URIs with
     * {@code 400 OAUTH_PKCE_INVALID} before persisting any row.
     *
     * @param user    null for {@link OAuthIntent#LOGIN}, the signed-in user for LINK and REAUTH
     * @param session null for LOGIN, the session that may confirm a LINK or REAUTH
     */
    @Transactional
    public StartedFlow startMobile(MobileOAuthAuthorizeRequest request, OAuthIntent intent, UserEntity user,
                                   UserPrincipal session) {
        if (!"S256".equals(request.codeChallengeMethod())) {
            throw pkceInvalid("Only S256 PKCE code challenge method is supported.");
        }
        if (!PKCE_CHALLENGE.matcher(request.codeChallenge()).matches()) {
            throw pkceInvalid("Invalid PKCE code challenge format.");
        }
        if (!CLIENT_STATE.matcher(request.state()).matches()) {
            throw pkceInvalid("Invalid OAuth state format.");
        }
        if (!mobileProperties.isAllowedRedirectUri(request.redirectUri())) {
            throw pkceInvalid("Redirect URI is not allowed.");
        }

        String state = generator.generateRawToken();
        String verifier = generator.generateRawToken();
        Instant expiresAt = clock.instant().plus(properties.getFlowTtl());
        flowRepository.save(OAuthFlowEntity.mobile(
                generator.hash(state),
                session == null ? generator.hash(request.codeChallenge())
                        : sessionBinding(request.codeChallenge(), session),
                intent,
                user,
                verifier,
                expiresAt,
                request.codeChallenge(),
                request.redirectUri(),
                request.state()));

        return new StartedFlow(buildAuthorizeUrl(state, verifier, intent), null);
    }

    /**
     * Consumes the flow named by {@code state}, once, if it is live and channel binding checks pass.
     *
     * @throws OAuthFailure {@code OAUTH_STATE_INVALID} for a malformed, unknown, used or expired state, or a missing
     *                      or wrong binding cookie (web) / invalid mobile redirect or PKCE fields (mobile)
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
        OAuthClientType clientType = flow.getClientType() == null ? OAuthClientType.WEB : flow.getClientType();
        String pkceCodeChallenge = flow.getPkceCodeChallenge();
        String mobileRedirectUri = flow.getMobileRedirectUri();
        String clientState = flow.getClientState();

        // Consumed before channel checks: a state seen once is spent, whoever presented it.
        if (flowRepository.consume(flow.getId(), clock.instant()) != 1) {
            throw OAuthFailure.stateInvalid();
        }
        if (clientType == OAuthClientType.MOBILE) {
            if (intent == OAuthIntent.MFA_ENROLLMENT
                    || pkceCodeChallenge == null
                    || clientState == null
                    || !mobileProperties.isAllowedRedirectUri(mobileRedirectUri)
                    // The callback has no session. The app that confirms a LINK or REAUTH proves that binding.
                    || intent == OAuthIntent.LOGIN && !MessageDigest.isEqual(
                            generator.hash(pkceCodeChallenge).getBytes(StandardCharsets.US_ASCII),
                            bindingHash.getBytes(StandardCharsets.US_ASCII))) {
                throw OAuthFailure.stateInvalid();
            }
            return new ConsumedFlow(intent, userId, verifier, OAuthClientType.MOBILE,
                    pkceCodeChallenge, mobileRedirectUri, clientState, null, null, bindingHash);
        }
        if (bindingNonce == null || bindingNonce.length() > 128 || !MessageDigest.isEqual(
                generator.hash(bindingNonce).getBytes(StandardCharsets.US_ASCII),
                bindingHash.getBytes(StandardCharsets.US_ASCII))) {
            throw OAuthFailure.stateInvalid();
        }
        if (intent == OAuthIntent.LINK || intent == OAuthIntent.REAUTH) {
            var session = SESSION_BINDING.matcher(bindingNonce);
            if (!session.matches()) {
                throw OAuthFailure.stateInvalid();
            }
            return new ConsumedFlow(intent, userId, verifier, OAuthClientType.WEB, null, null, null,
                    UUID.fromString(session.group(1)), Integer.valueOf(session.group(2)), bindingHash);
        }
        return new ConsumedFlow(intent, userId, verifier, OAuthClientType.WEB, null, null, null,
                flow.getFamilyId(), flow.getSessionTokenVersion(), bindingHash);
    }

    /** Ties a mobile LINK or REAUTH to its PKCE challenge and to the one session that started it. */
    String sessionBinding(String codeChallenge, UserPrincipal session) {
        return generator.hash(codeChallenge + "." + session.getSessionId() + "." + session.getTokenVersion());
    }

    /**
     * Looks up channel and intent metadata of a flow without consuming it, so an early failure can redirect to the
     * right destination. Unknown or malformed state falls back to web LOGIN.
     */
    @Transactional(readOnly = true)
    public FlowHint peekFlow(String state) {
        if (state == null || !STATE.matcher(state).matches()) {
            return FlowHint.WEB_LOGIN;
        }
        return flowRepository.findByStateHash(generator.hash(state))
                .map(flow -> new FlowHint(
                        flow.getClientType() == null ? OAuthClientType.WEB : flow.getClientType(),
                        flow.getIntent(),
                        flow.getMobileRedirectUri(),
                        flow.getClientState()))
                .orElse(FlowHint.WEB_LOGIN);
    }

    /** {@code FRONTEND_BASE_URL} + callback path: shared by web and native mobile GitHub OAuth flows. */
    public String redirectUri() {
        return UriComponentsBuilder.fromUriString(verificationProperties.getFrontendBaseUrl())
                .path(CALLBACK_PATH).build().toUriString();
    }

    public static boolean isValidPkceVerifier(String codeVerifier) {
        return codeVerifier != null && PKCE_VERIFIER.matcher(codeVerifier).matches();
    }

    public static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }

    private String buildAuthorizeUrl(String state, String verifier, OAuthIntent intent) {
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
        return url.encode().build().toUriString();
    }

    private static AuthProblemException pkceInvalid(String message) {
        return new AuthProblemException(HttpStatus.BAD_REQUEST, "OAUTH_PKCE_INVALID", message);
    }
}
