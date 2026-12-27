package io.devflow.auth.internal.mfa;

import org.springframework.context.annotation.Import;

/** MFA components used by the split owner. The monolith discovers them normally. */
@Import({MfaController.class, MfaChallengeController.class, MfaEnrollmentService.class,
        MfaFactors.class, MfaChallenges.class, MfaEntropy.class, MfaSeedProtection.class,
        MfaRecoveryCodes.class, MfaEnrollmentCookie.class, MfaPersistenceAdvice.class,
        MfaKeyReadiness.class, MfaCleanupJob.class})
public class MfaRestConfiguration {
}
