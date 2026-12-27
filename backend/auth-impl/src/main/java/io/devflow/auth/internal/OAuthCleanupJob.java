package io.devflow.auth.internal;

import io.devflow.auth.internal.entity.VerificationTokenType;
import io.devflow.auth.internal.repository.OAuthFlowRepository;
import io.devflow.auth.internal.repository.OAuthMobileCompletionRepository;
import io.devflow.auth.internal.repository.VerificationTokenRepository;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.verification.VerificationProperties;
import java.time.Clock;
import java.util.Set;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

/** OAuth cleanup for the split release profile. */
public class OAuthCleanupJob {

    private final OAuthFlowRepository flows;
    private final OAuthMobileCompletionRepository mobile;
    private final VerificationTokenRepository tokens;
    private final VerificationProperties properties;
    private final AuthMetrics metrics;
    private final Clock clock;

    OAuthCleanupJob(OAuthFlowRepository flows, OAuthMobileCompletionRepository mobile,
                    VerificationTokenRepository tokens, VerificationProperties properties,
                    AuthMetrics metrics, Clock clock) {
        this.flows = flows;
        this.mobile = mobile;
        this.tokens = tokens;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Transactional
    @Scheduled(cron = "${devflow.verification.purge-cron:0 0 3 * * *}", zone = "UTC")
    public void purge() {
        var now = clock.instant();
        int flowCount = flows.deleteStaleFlows(now) + mobile.deleteExpired(now);
        int tokenCount = tokens.deleteStaleTokensOfTypes(now.minus(properties.getTokenRetention()),
                Set.of(VerificationTokenType.OAUTH_HANDOFF, VerificationTokenType.OAUTH_MOBILE_HANDOFF,
                        VerificationTokenType.OAUTH_REAUTH, VerificationTokenType.OAUTH_MFA_ENROLLMENT));
        metrics.purged("oauth_flow", flowCount);
        metrics.purged("verification_token", tokenCount);
    }
}
