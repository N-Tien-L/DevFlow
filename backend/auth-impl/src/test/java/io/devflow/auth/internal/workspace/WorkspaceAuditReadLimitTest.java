package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.exception.AuditExportBusyException;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

/** Remote Board rows are read without a database connection, so the connection pool does not limit them. */
class WorkspaceAuditReadLimitTest {
    private static final String LAST_PAGE = String.valueOf(WorkspaceAuditService.MAX_PAGE);

    private final CountDownLatch release = new CountDownLatch(1);

    @Test
    void onlyAFewDeepPagesReadARemoteBoardAtOnce() throws Exception {
        var started = new CountDownLatch(WorkspaceAuditService.MAX_REMOTE_DEEP_READS);
        var service = service(new BlockingSource(true, started));
        try (var threads = Executors.newCachedThreadPool()) {
            var deep = new ArrayList<CompletableFuture<?>>();
            for (int i = 0; i < WorkspaceAuditService.MAX_REMOTE_DEEP_READS; i++) {
                deep.add(CompletableFuture.supplyAsync(() -> list(service, LAST_PAGE), threads));
            }
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> list(service, LAST_PAGE)).isInstanceOfSatisfying(AuthProblemException.class,
                        busy -> {
                            assertThat(busy.getStatus().value()).isEqualTo(503);
                            assertThat(busy.getCode()).isEqualTo("AUDIT_LOG_BUSY");
                        });
                // The first pages hold few rows and never wait for the deep ones.
                var first = CompletableFuture.supplyAsync(() -> list(service, "0"), threads);
                release.countDown();
                first.get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            for (var page : deep) page.get(5, TimeUnit.SECONDS);
        }
        // Success and refusal both gave their slot back.
        for (int i = 0; i <= WorkspaceAuditService.MAX_REMOTE_DEEP_READS; i++) list(service, LAST_PAGE);
    }

    @Test
    void oneUserLeavesSlotsForTheOthers() throws Exception {
        var started = new CountDownLatch(WorkspaceAuditService.MAX_REMOTE_DEEP_READS_PER_USER);
        var fourth = new CountDownLatch(WorkspaceAuditService.MAX_REMOTE_DEEP_READS);
        var service = service(new BlockingSource(true, started, fourth));
        UUID eager = UUID.randomUUID();
        try (var threads = Executors.newCachedThreadPool()) {
            var deep = new ArrayList<CompletableFuture<?>>();
            try {
                for (int i = 0; i < WorkspaceAuditService.MAX_REMOTE_DEEP_READS_PER_USER; i++) {
                    deep.add(CompletableFuture.supplyAsync(() -> list(service, eager, "BOARD", LAST_PAGE), threads));
                }
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> list(service, eager, "BOARD", LAST_PAGE))
                        .isInstanceOfSatisfying(AuthProblemException.class,
                                busy -> assertThat(busy.getCode()).isEqualTo("AUDIT_LOG_BUSY"));
                while (deep.size() < WorkspaceAuditService.MAX_REMOTE_DEEP_READS) {
                    deep.add(CompletableFuture.supplyAsync(() -> list(service, LAST_PAGE), threads));
                }
                assertThat(fourth.await(5, TimeUnit.SECONDS)).as("the others read").isTrue();
            } finally {
                release.countDown();
            }
            for (var page : deep) page.get(5, TimeUnit.SECONDS);
        }
        list(service, eager, "BOARD", LAST_PAGE);
    }

    @Test
    void aDeepPageWithoutBoardRowsNeedsNoSlot() throws Exception {
        var started = new CountDownLatch(WorkspaceAuditService.MAX_REMOTE_DEEP_READS);
        var service = service(new BlockingSource(true, started));
        try (var threads = Executors.newCachedThreadPool()) {
            var deep = new ArrayList<CompletableFuture<?>>();
            try {
                for (int i = 0; i < WorkspaceAuditService.MAX_REMOTE_DEEP_READS; i++) {
                    deep.add(CompletableFuture.supplyAsync(() -> list(service, LAST_PAGE), threads));
                }
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                list(service, UUID.randomUUID(), "AUTH", LAST_PAGE);
                service.list(UUID.randomUUID(), UUID.randomUUID().toString(), null, null,
                        "WORKSPACE_SETTINGS_UPDATED", null, null, null, LAST_PAGE);
            } finally {
                release.countDown();
            }
            for (var page : deep) page.get(5, TimeUnit.SECONDS);
        }
    }

    /** Both hold up to 10,000 rows of Board, and Auth has room for few of them. */
    @Test
    void exportsAndDeepPagesShareTheSlots() throws Exception {
        var started = new CountDownLatch(WorkspaceAuditService.MAX_REMOTE_DEEP_READS);
        var service = service(new BlockingSource(true, started));
        try (var threads = Executors.newCachedThreadPool()) {
            var reads = new ArrayList<CompletableFuture<?>>();
            try {
                for (int i = 0; i < WorkspaceAuditService.MAX_REMOTE_DEEP_READS; i++) {
                    boolean page = i % 2 == 0;
                    reads.add(CompletableFuture.supplyAsync(() -> page ? list(service, LAST_PAGE)
                            : export(service, UUID.randomUUID(), "BOARD"), threads));
                }
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> export(service, UUID.randomUUID(), "BOARD"))
                        .isInstanceOfSatisfying(AuditExportBusyException.class,
                                busy -> assertThat(busy.getStatus().value()).isEqualTo(503));
                assertThatThrownBy(() -> list(service, LAST_PAGE)).isInstanceOf(AuthProblemException.class);
                export(service, UUID.randomUUID(), "AUTH");
            } finally {
                release.countDown();
            }
            for (var read : reads) read.get(5, TimeUnit.SECONDS);
        }
        // Success and refusal both gave the slots back, also those of the exports.
        UUID user = UUID.randomUUID();
        for (int i = 0; i <= WorkspaceAuditService.MAX_REMOTE_DEEP_READS; i++) export(service, user, "BOARD");
    }

    @Test
    void aFailedReadGivesItsSlotBack() {
        var service = service(new BoardAuditSource() {
            @Override
            public WorkspaceAuditSlice read(WorkspaceAuditSliceQuery query) {
                throw new AuditSourceUnavailableException();
            }

            @Override
            public boolean remote() {
                return true;
            }
        });
        for (int i = 0; i <= WorkspaceAuditService.MAX_REMOTE_DEEP_READS; i++) {
            assertThatThrownBy(() -> list(service, LAST_PAGE))
                    .isInstanceOf(BoardAuditSource.AuditSourceUnavailableException.class);
        }
    }

    @Test
    void theMonolithKeepsItsConnectionPoolAsTheOnlyLimit() throws Exception {
        int readers = WorkspaceAuditService.MAX_REMOTE_DEEP_READS + 2;
        var started = new CountDownLatch(readers);
        var service = service(new BlockingSource(false, started));
        try (var threads = Executors.newCachedThreadPool()) {
            var deep = new ArrayList<CompletableFuture<?>>();
            for (int i = 0; i < readers; i++) {
                deep.add(CompletableFuture.supplyAsync(() -> list(service, LAST_PAGE), threads));
            }
            boolean allRead = started.await(5, TimeUnit.SECONDS);
            release.countDown();
            assertThat(allRead).isTrue();
            for (var page : deep) page.get(5, TimeUnit.SECONDS);
        }
    }

    private static Object list(WorkspaceAuditService service, String page) {
        return list(service, UUID.randomUUID(), "BOARD", page);
    }

    private static Object list(WorkspaceAuditService service, UUID user, String source, String page) {
        return service.list(user, UUID.randomUUID().toString(), source, null, null, null, null, null, page);
    }

    private static Object export(WorkspaceAuditService service, UUID user, String source) {
        var buffer = service.export(user, UUID.randomUUID().toString(), "csv", source, null, null, null, null, null, null);
        buffer.close();
        return buffer;
    }

    private static WorkspaceAuditService service(BoardAuditSource source) {
        return new WorkspaceAuditService(mock(WorkspaceSecurityAuditEventRepository.class), source,
                mock(WorkspaceAccessService.class), mock(RateLimiterService.class),
                mock(PlatformTransactionManager.class), new ObjectMapper(), Clock.systemUTC());
    }

    private final class BlockingSource implements BoardAuditSource {
        private final boolean remote;
        private final CountDownLatch[] started;

        BlockingSource(boolean remote, CountDownLatch... started) {
            this.remote = remote;
            this.started = started;
        }

        @Override
        public WorkspaceAuditSlice read(WorkspaceAuditSliceQuery query) {
            for (var latch : started) latch.countDown();
            try {
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException stopped) {
                throw new IllegalStateException(stopped);
            }
            return new WorkspaceAuditSlice(List.of(), false);
        }

        @Override
        public boolean remote() {
            return remote;
        }
    }
}
