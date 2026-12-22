package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.devflow.auth.internal.listener.WorkspaceWriteAccessListener;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class WorkspaceLifecycleLockAndListenerTest {

    @Test
    void lockUsesPostgresAdvisoryLockClass0x7064_whenSupported() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WorkspaceLifecycleLock lock = new WorkspaceLifecycleLock(jdbc);
        ReflectionTestUtils.setField(lock, "supported", true);
        UUID workspaceId = UUID.fromString("12345678-1234-1234-1234-123456789abc");

        lock.lockShared(workspaceId);
        lock.lockExclusive(workspaceId);

        verify(jdbc).query(eq("select pg_advisory_xact_lock_shared(?, ?)"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class),
                eq(0x7064), eq(workspaceId.hashCode()));
        verify(jdbc).query(eq("select pg_advisory_xact_lock(?, ?)"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class),
                eq(0x7064), eq(workspaceId.hashCode()));
    }

    @Test
    void lockIsNoOpOnH2_whenNotSupported() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WorkspaceLifecycleLock lock = new WorkspaceLifecycleLock(jdbc);
        ReflectionTestUtils.setField(lock, "supported", false);
        lock.lockExclusive(UUID.randomUUID());
        lock.lockShared(UUID.randomUUID());
        verify(jdbc, never()).query(any(String.class), any(org.springframework.jdbc.core.ResultSetExtractor.class),
                any(), any());
    }

    @Test
    void lockExclusiveAll_sortsWorkspaceIdsAscending() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WorkspaceLifecycleLock lock = new WorkspaceLifecycleLock(jdbc);
        ReflectionTestUtils.setField(lock, "supported", true);
        UUID high = UUID.fromString("00000000-0000-0000-0000-000000000020");
        UUID low = UUID.fromString("00000000-0000-0000-0000-000000000010");
        lock.lockExclusiveAll(java.util.List.of(high, low));
        InOrder order = inOrder(jdbc);
        order.verify(jdbc).query(eq("select pg_advisory_xact_lock(?, ?)"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(0x7064), eq(low.hashCode()));
        order.verify(jdbc).query(eq("select pg_advisory_xact_lock(?, ?)"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(0x7064), eq(high.hashCode()));
    }

    @Test
    void lockForAccountDeletion_usesExclusiveModeAtFirstUuidWithTheSameKey() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WorkspaceLifecycleLock lock = new WorkspaceLifecycleLock(jdbc);
        ReflectionTestUtils.setField(lock, "supported", true);
        UUID earliest = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID independent = UUID.fromString("00000000-0000-0000-0000-000000000020");
        UUID owned = UUID.fromString("00000000-0000-0001-0000-000000000000");
        assertThat(earliest.hashCode()).isEqualTo(owned.hashCode());

        lock.lockForAccountDeletion(List.of(owned), List.of(independent, owned, earliest));

        InOrder order = inOrder(jdbc);
        order.verify(jdbc).query(eq("select pg_advisory_xact_lock(?, ?)"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(0x7064), eq(owned.hashCode()));
        order.verify(jdbc).query(eq("select pg_advisory_xact_lock_shared(?, ?)"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(0x7064), eq(independent.hashCode()));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void patternCListener_takesSharedLockThenPlainExistsCheck() {
        WorkspaceLifecycleLock lock = mock(WorkspaceLifecycleLock.class);
        WorkspaceRepository repository = mock(WorkspaceRepository.class);
        WorkspaceWriteAccessListener listener = new WorkspaceWriteAccessListener(lock, repository);
        UUID workspaceId = UUID.randomUUID();
        when(repository.existsById(workspaceId)).thenReturn(true);
        WorkspaceWriteAccessRequestedEvent event = new WorkspaceWriteAccessRequestedEvent(workspaceId);

        listener.onWorkspaceWriteAccessRequested(event);

        InOrder order = inOrder(lock, repository);
        order.verify(lock).lockShared(workspaceId);
        order.verify(repository).existsById(workspaceId);
        assertThat(event.isGranted()).isTrue();
        assertThat(event.decision()).isEqualTo(WorkspaceWriteAccessRequestedEvent.Decision.GRANTED);
    }

    @Test
    void patternCListener_deniesMissingWorkspace() {
        WorkspaceLifecycleLock lock = mock(WorkspaceLifecycleLock.class);
        WorkspaceRepository repository = mock(WorkspaceRepository.class);
        WorkspaceWriteAccessListener listener = new WorkspaceWriteAccessListener(lock, repository);
        UUID workspaceId = UUID.randomUUID();
        when(repository.existsById(workspaceId)).thenReturn(false);
        WorkspaceWriteAccessRequestedEvent event = new WorkspaceWriteAccessRequestedEvent(workspaceId);
        listener.onWorkspaceWriteAccessRequested(event);
        assertThat(event.isGranted()).isFalse();
        assertThat(event.decision()).isEqualTo(WorkspaceWriteAccessRequestedEvent.Decision.DENIED);
    }

    @Test
    void duplicateDecision_failsClosedAsAmbiguous() {
        WorkspaceWriteAccessRequestedEvent event = new WorkspaceWriteAccessRequestedEvent(UUID.randomUUID());
        event.recordDecision(true);
        event.recordDecision(true);
        assertThat(event.decision()).isEqualTo(WorkspaceWriteAccessRequestedEvent.Decision.AMBIGUOUS);
        assertThat(event.isGranted()).isFalse();
    }
}
