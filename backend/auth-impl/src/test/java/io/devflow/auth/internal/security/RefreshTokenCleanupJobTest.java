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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.mockito.ArgumentMatchers.any;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshTokenCleanupJobTest {

    @Mock
    private RefreshTokenRepository repository;

    @Mock
    private AuthMetrics metrics;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Test
    void purgeDeletesExpiredRowsAndRecordsCount() {
        Instant now = Instant.parse("2026-12-19T03:30:00Z");
        when(repository.deleteExpired(now)).thenReturn(4);
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());

        new RefreshTokenCleanupJob(repository, metrics, Clock.fixed(now, ZoneOffset.UTC), transactionManager).purge();

        verify(repository).deleteExpired(now);
        var ordered = inOrder(transactionManager, metrics);
        ordered.verify(transactionManager).commit(any());
        ordered.verify(metrics).purged("refresh_token", 4);
    }

    @Test
    void purgeCommitFailureRecordsOnlyTheFailure() {
        Instant now = Instant.parse("2026-12-19T03:30:00Z");
        when(repository.deleteExpired(now)).thenReturn(4);
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        doThrow(new TransactionSystemException("forced commit failure")).when(transactionManager).commit(any());

        new RefreshTokenCleanupJob(repository, metrics, Clock.fixed(now, ZoneOffset.UTC), transactionManager).purge();

        verify(metrics).cleanupFailed("refresh_token");
        verify(metrics, never()).purged("refresh_token", 4);
    }
}
