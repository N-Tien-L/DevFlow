package io.devflow.auth.internal.security;

import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.support.AuthMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshTokenCleanupJobTest {

    @Mock
    private RefreshTokenRepository repository;

    @Mock
    private AuthMetrics metrics;

    @Test
    void purgeDeletesExpiredRowsAndRecordsCount() {
        Instant now = Instant.parse("2026-12-19T03:30:00Z");
        when(repository.deleteExpired(now)).thenReturn(4);

        new RefreshTokenCleanupJob(repository, metrics, Clock.fixed(now, ZoneOffset.UTC)).purge();

        verify(repository).deleteExpired(now);
        verify(metrics).purged("refresh_token", 4);
    }
}
