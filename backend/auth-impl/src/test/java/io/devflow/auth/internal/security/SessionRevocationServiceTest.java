package io.devflow.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.auth.internal.passwordreset.PasswordResetProperties;
import io.devflow.auth.internal.repository.UserRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.CannotGetJdbcConnectionException;

class SessionRevocationServiceTest {

    private final UserRepository userRepository = mock(UserRepository.class);
    private final SessionRevocationService service =
            new SessionRevocationService(userRepository, new PasswordResetProperties());

    @Test
    void tokenIsRevokedExactlyWhenItsVersionDiffersFromTheStoredOne() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findTokenVersion(userId)).thenReturn(Optional.of(1));

        // A version-0 token is revoked whatever its issue time, including the same second as the reset.
        assertThat(service.isRevoked(userId, 0)).isTrue();
        assertThat(service.isRevoked(userId, 1)).isFalse();
    }

    @Test
    void tokensOfADeletedAccountAreRevoked() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findTokenVersion(userId)).thenReturn(Optional.empty());

        assertThat(service.isRevoked(userId, 0)).isTrue();
    }

    @Test
    void aMissLoadsThroughTheRepositoryAndCachesTheResult() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findTokenVersion(userId)).thenReturn(Optional.of(3));

        assertThat(service.isRevoked(userId, 3)).isFalse();

        verify(userRepository, times(1)).findTokenVersion(userId);
        reset(userRepository);
        // A hit answers from the cache without touching the repository.
        assertThat(service.isRevoked(userId, 3)).isFalse();
        assertThat(service.isRevoked(userId, 2)).isTrue();
        verify(userRepository, never()).findTokenVersion(userId);
    }

    @Test
    void aDeletedAccountIsCachedToo() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findTokenVersion(userId)).thenReturn(Optional.empty());

        assertThat(service.isRevoked(userId, 0)).isTrue();
        assertThat(service.isRevoked(userId, 0)).isTrue();

        verify(userRepository, times(1)).findTokenVersion(userId);
    }

    @Test
    void aRepositoryFailurePropagatesAndCachesNothing() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findTokenVersion(userId))
                .thenThrow(new CannotGetJdbcConnectionException("pool exhausted"))
                .thenReturn(Optional.of(0));

        assertThatThrownBy(() -> service.isRevoked(userId, 0)).isInstanceOf(CannotGetJdbcConnectionException.class);

        // Nothing was cached by the failure: the next call reaches the repository again.
        assertThat(service.isRevoked(userId, 0)).isFalse();
        verify(userRepository, times(2)).findTokenVersion(userId);
    }

    @Test
    void cachesTheVersionUntilEvicted() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findTokenVersion(userId)).thenReturn(Optional.of(0), Optional.of(1));

        assertThat(service.isRevoked(userId, 0)).isFalse();
        assertThat(service.isRevoked(userId, 0)).isFalse();
        verify(userRepository, times(1)).findTokenVersion(userId);

        service.evict(userId);
        assertThat(service.isRevoked(userId, 0)).isTrue();
        verify(userRepository, times(2)).findTokenVersion(userId);
    }

    /**
     * A password reset on this instance evicts the user while another request is still loading the old version.
     * The stale load must not be cached over the eviction, or pre-reset tokens would pass here until the TTL ends.
     */
    @Test
    void anEvictionDuringALoadIsNotUndoneByThatLoad() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findTokenVersion(userId))
                .thenAnswer(invocation -> {
                    // The reset commits version 4 and evicts while this lookup still returns version 3.
                    service.evict(userId);
                    return Optional.of(3);
                })
                .thenReturn(Optional.of(4));

        // The in-flight request read the version from before the reset.
        assertThat(service.isRevoked(userId, 3)).isFalse();
        // Every later request sees the reset.
        assertThat(service.isRevoked(userId, 3)).isTrue();
        verify(userRepository, times(2)).findTokenVersion(userId);
    }

    /**
     * T-050 (design D6): the database lookup of a cache miss must not run inside the cache's map lock. On Java 21 a
     * blocking call made while a monitor is held pins the virtual thread's carrier, which JFR reports as
     * {@code jdk.VirtualThreadPinned}. The stub blocks for 50 ms, well over the 10 ms threshold.
     */
    @Test
    void aCacheMissOnAVirtualThreadDoesNotPinItsCarrier() throws Exception {
        UUID userId = UUID.randomUUID();
        when(userRepository.findTokenVersion(userId)).thenAnswer(invocation -> {
            Thread.sleep(50);
            return Optional.of(0);
        });

        List<RecordedEvent> pinned;
        Path dump = Files.createTempFile("session-revocation-pinning", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable("jdk.VirtualThreadPinned").withThreshold(Duration.ofMillis(10)).withStackTrace();
            recording.start();
            Thread lookup = Thread.ofVirtual().start(() -> service.isRevoked(userId, 0));
            lookup.join(Duration.ofSeconds(5));
            assertThat(lookup.isAlive()).isFalse();
            recording.stop();
            recording.dump(dump);
            pinned = RecordingFile.readAllEvents(dump).stream()
                    .filter(event -> "jdk.VirtualThreadPinned".equals(event.getEventType().getName()))
                    .filter(SessionRevocationServiceTest::hasSessionRevocationFrame)
                    .toList();
        } finally {
            Files.deleteIfExists(dump);
        }

        verify(userRepository, times(1)).findTokenVersion(userId);
        assertThat(pinned).as("pinned virtual-thread events from SessionRevocationService").isEmpty();
    }

    private static boolean hasSessionRevocationFrame(RecordedEvent event) {
        return event.getStackTrace() != null && event.getStackTrace().getFrames().stream()
                .map(RecordedFrame::getMethod)
                .anyMatch(method -> SessionRevocationService.class.getName().equals(method.getType().getName()));
    }
}
