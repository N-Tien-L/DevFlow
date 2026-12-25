package io.devflow.auth.internal.verification;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.auth.internal.pat.PersonalAccessTokenProperties;
import io.devflow.auth.internal.repository.OAuthFlowRepository;
import io.devflow.auth.internal.repository.OAuthMobileCompletionRepository;
import io.devflow.auth.internal.repository.PersonalAccessTokenRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.VerificationTokenRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.workspace.WorkspaceProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class VerificationCleanupJobTest {

    @Test
    void purgesOAuthFlowsThatExpiredOrWereConsumedBeforeNow() {
        Instant now = Instant.parse("2026-12-01T03:00:00Z");
        OAuthFlowRepository flows = mock(OAuthFlowRepository.class);
        AuthMetrics metrics = mock(AuthMetrics.class);
        when(flows.deleteStaleFlows(any())).thenReturn(3);
        OAuthMobileCompletionRepository completions = mock(OAuthMobileCompletionRepository.class);
        when(completions.deleteExpired(now)).thenReturn(2);
        VerificationCleanupJob job = new VerificationCleanupJob(
                mock(VerificationTokenRepository.class), mock(UserRepository.class),
                mock(WorkspaceInvitationRepository.class), mock(PersonalAccessTokenRepository.class),
                new VerificationProperties(), new WorkspaceProperties(), new PersonalAccessTokenProperties(),
                flows, completions, metrics, Clock.fixed(now, ZoneOffset.UTC));

        job.purge();

        verify(flows).deleteStaleFlows(now);
        verify(metrics).purged("oauth_flow", 5);
    }
}
