package io.devflow.auth.internal.oauth;

import io.devflow.auth.internal.entity.OAuthIntent;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.mfa.MfaEnrollmentService;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.verification.VerificationProperties;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Handles {@code GET /api/v1/auth/oauth/github/callback} (T-049) and decides where the browser goes next.
 *
 * <p>Order: validate the state format, consume the flow (single use, binding cookie), honour a GitHub error, validate
 * the code, call GitHub (outside any transaction), then apply the intent in its own transaction. Every outcome is a
 * redirect to a fixed SPA path on {@code FRONTEND_BASE_URL}; JWTs never appear in a URL. Logs carry the user id,
 * intent and outcome only.
 */
@Service
public class GitHubOAuthCallbackService {

    private static final Logger log = LoggerFactory.getLogger(GitHubOAuthCallbackService.class);
    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9_-]{1,256}$");

    private final OAuthFlowService flowService;
    private final GitHubOAuthClient client;
    private final GitHubSignInService signInService;
    private final MobileOAuthProperties mobileProperties;
    private final GitHubOAuthProperties githubProperties;
    private final VerificationProperties verificationProperties;
    private final AuthMetrics metrics;
    private final VerificationTokenGenerator generator;
    private final MfaEnrollmentService mfa;
    private final MobileOAuthCompletionService mobileCompletion;

    /**
     * Where to send the browser/app, the raw handoff-binding nonce for a successful web LOGIN (null otherwise),
     * and whether the flow belongs to the cookie-less native mobile channel.
     */
    public record CallbackResult(String location, String handoffBinding, String mfaEnrollmentProof, boolean mobileFlow) {
        CallbackResult(String location, String handoffBinding) {
            this(location, handoffBinding, null, false);
        }

        CallbackResult(String location, String binding, boolean mobile) {
            this(location, binding, null, mobile);
        }
        @Override
        public String toString() {
            return "CallbackResult[location=***, handoffBinding=***, mobileFlow=" + mobileFlow + "]";
        }
    }

    public GitHubOAuthCallbackService(OAuthFlowService flowService, GitHubOAuthClient client,
                                      GitHubSignInService signInService, MobileOAuthProperties mobileProperties,
                                      GitHubOAuthProperties githubProperties, VerificationProperties verificationProperties,
                                      AuthMetrics metrics,
                                      VerificationTokenGenerator generator, MfaEnrollmentService mfa,
                                      MobileOAuthCompletionService mobileCompletion) {
        this.flowService = flowService;
        this.client = client;
        this.signInService = signInService;
        this.mobileProperties = mobileProperties;
        this.githubProperties = githubProperties;
        this.verificationProperties = verificationProperties;
        this.metrics = metrics;
        this.generator = generator;
        this.mfa = mfa;
        this.mobileCompletion = mobileCompletion;
    }

    /**
     * @return redirect destination (SPA URL or allowlisted mobile deep-link) plus optional web handoff binding
     */
    public CallbackResult handle(String code, String state, String error, String bindingNonce) {
        OAuthFlowService.FlowHint hint = flowService.peekFlow(state);
        OAuthFlowService.ConsumedFlow flow;
        try {
            flow = flowService.consume(state, bindingNonce);
        } catch (OAuthFailure failure) {
            if (hint.isMobile() && mobileProperties.isAllowedRedirectUri(hint.mobileRedirectUri())) {
                return new CallbackResult(
                        failMobile(hint.intent(), hint.mobileRedirectUri(), hint.clientState(), failure, null), null, true);
            }
            return new CallbackResult(fail(hint.intent(), failure, null), null, false);
        }
        boolean mobile = flow.isMobile();
        OAuthIntent intent = flow.intent();
        if (mobile && !mobileProperties.isAllowedRedirectUri(flow.mobileRedirectUri())) {
            return new CallbackResult(fail(OAuthIntent.LOGIN, OAuthFailure.stateInvalid(), null), null, true);
        }

        try {
            if (!mobile && intent == OAuthIntent.LINK && githubProperties.isRestrictedPrebindingOnly()) {
                throw OAuthFailure.stateInvalid();
            }
            if (error != null) {
                throw "access_denied".equals(error)
                        ? new OAuthFailure(OAuthFailure.CANCELLED, "cancelled")
                        : OAuthFailure.stateInvalid();
            }
            if (code == null || !CODE.matcher(code).matches()) {
                throw OAuthFailure.stateInvalid();
            }
            GitHubProfile profile = client.authenticate(code, flow.codeVerifier(), flowService.redirectUri());
            if (mobile) {
                return intent == OAuthIntent.LOGIN ? loginMobile(profile, flow) : parkMobile(profile, flow);
            }
            return switch (intent) {
                case LOGIN -> login(profile);
                case LINK -> new CallbackResult(link(flow, profile), null);
                case REAUTH -> new CallbackResult(reauth(flow, profile), null);
                case MFA_ENROLLMENT -> mfaEnrollment(flow, profile);
            };
        } catch (OAuthFailure failure) {
            if (mobile) {
                return new CallbackResult(
                        failMobile(intent, flow.mobileRedirectUri(), flow.clientState(), failure,
                                flow.userId()), null, true);
            }
            return new CallbackResult(fail(intent, failure, flow.userId()), null, false);
        }
    }

    private CallbackResult login(GitHubProfile profile) {
        String binding = generator.generateRawToken();
        GitHubSignInService.SignInResult result;
        try {
            result = signInService.signIn(profile, binding);
        } catch (DataIntegrityViolationException race) {
            // A concurrent first sign-in with the same GitHub account or email won the unique constraint: resolve
            // again, which now finds the identity (or refuses the email). A second race gives up.
            try {
                result = signInService.signIn(profile, binding);
            } catch (DataIntegrityViolationException again) {
                throw OAuthFailure.stateInvalid();
            }
        }
        record(OAuthIntent.LOGIN, result.outcome(), result.userId());
        return new CallbackResult(
                spa("/oauth/github/callback").fragment("code=" + result.handoffCode()).build().toUriString(),
                binding, false);
    }

    private CallbackResult loginMobile(GitHubProfile profile, OAuthFlowService.ConsumedFlow flow) {
        GitHubSignInService.SignInResult result;
        try {
            result = signInService.signInMobile(profile, flow.pkceCodeChallenge());
        } catch (DataIntegrityViolationException race) {
            try {
                result = signInService.signInMobile(profile, flow.pkceCodeChallenge());
            } catch (DataIntegrityViolationException again) {
                throw OAuthFailure.stateInvalid();
            }
        }
        recordMobile(OAuthIntent.LOGIN, result.outcome(), result.userId());
        return mobileSuccess(flow, result.handoffCode());
    }

    /** LINK and REAUTH change nothing here: the app confirms with its access token and PKCE verifier (M-022). */
    private CallbackResult parkMobile(GitHubProfile profile, OAuthFlowService.ConsumedFlow flow) {
        String code = mobileCompletion.park(flow, profile);
        recordMobile(flow.intent(), "authorized", flow.userId());
        return mobileSuccess(flow, code);
    }

    private static CallbackResult mobileSuccess(OAuthFlowService.ConsumedFlow flow, String code) {
        String location = UriComponentsBuilder.fromUriString(flow.mobileRedirectUri())
                .queryParam("code", code)
                .queryParam("state", flow.clientState())
                .encode()
                .build()
                .toUriString();
        return new CallbackResult(location, null, true);
    }

    private String link(OAuthFlowService.ConsumedFlow flow, GitHubProfile profile) {
        try {
            whileLive(flow, () -> {
                signInService.link(flow.userId(), profile, false);
                return null;
            });
        } catch (DataIntegrityViolationException race) {
            throw new OAuthFailure(OAuthFailure.IDENTITY_IN_USE, "identity_in_use");
        }
        record(OAuthIntent.LINK, "linked", flow.userId());
        return spa("/account").queryParam("linked", "github").build().toUriString();
    }

    private String reauth(OAuthFlowService.ConsumedFlow flow, GitHubProfile profile) {
        String grant = whileLive(flow, () -> signInService.reauthenticate(flow.userId(), profile));
        record(OAuthIntent.REAUTH, "reauthenticated", flow.userId());
        return spa("/account").fragment("reauth=" + grant).build().toUriString();
    }

    /** Nothing completes for a session that ended while the browser was at GitHub. */
    private <T> T whileLive(OAuthFlowService.ConsumedFlow flow, Supplier<T> action) {
        try {
            return mobileCompletion.whileLive(flow.userId(), flow.sessionTokenVersion(), flow.familyId(), action);
        } catch (AuthProblemException ended) {
            throw OAuthFailure.stateInvalid();
        }
    }

    private CallbackResult mfaEnrollment(OAuthFlowService.ConsumedFlow flow, GitHubProfile profile) {
        String proof = mfa.issueGitHubProof(flow, profile);
        record(OAuthIntent.MFA_ENROLLMENT, "reauthenticated", flow.userId());
        return new CallbackResult(spa("/account").queryParam("mfa", "github").build().toUriString(), null, proof, false);
    }

    private String fail(OAuthIntent intent, OAuthFailure failure, Object userId) {
        record(intent, failure.getOutcome(), userId);
        String page = intent == OAuthIntent.LOGIN ? "/login" : "/account";
        return spa(page).queryParam("error", failure.getCode()).build().toUriString();
    }

    private String failMobile(OAuthIntent intent, String redirectUri, String clientState, OAuthFailure failure,
                              Object userId) {
        recordMobile(intent, failure.getOutcome(), userId);
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(redirectUri)
                .queryParam("error", failure.getCode());
        if (clientState != null && !clientState.isBlank()) {
            builder.queryParam("state", clientState);
        }
        return builder.encode().build().toUriString();
    }

    private void record(OAuthIntent intent, String outcome, Object userId) {
        String intentTag = intent.name().toLowerCase(Locale.ROOT);
        metrics.oauth(intentTag, outcome);
        log.info("GitHub OAuth {} finished: outcome={}, user={}", intentTag, outcome, userId == null ? "-" : userId);
    }

    private void recordMobile(OAuthIntent intent, String outcome, Object userId) {
        String intentTag = "mobile_" + intent.name().toLowerCase(Locale.ROOT);
        metrics.oauth(intentTag, outcome);
        log.info("GitHub OAuth {} finished: outcome={}, user={}", intentTag, outcome, userId == null ? "-" : userId);
    }

    private UriComponentsBuilder spa(String path) {
        return UriComponentsBuilder.fromUriString(verificationProperties.getFrontendBaseUrl()).path(path);
    }
}
