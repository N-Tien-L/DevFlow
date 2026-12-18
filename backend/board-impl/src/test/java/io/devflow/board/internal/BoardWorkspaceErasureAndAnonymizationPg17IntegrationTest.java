package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.internal.entity.AccountCleanupJobEntity;
import io.devflow.board.internal.entity.AccountCleanupKind;
import io.devflow.board.internal.entity.BoardAuditEntity;
import io.devflow.board.internal.entity.BoardDraftSaveReceiptEntity;
import io.devflow.board.internal.entity.BoardDraftSaveReceiptId;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskAttachmentEntity;
import io.devflow.board.internal.entity.TaskAttachmentStatus;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.AccountCleanupJobRepository;
import io.devflow.board.internal.repository.AttachmentDeletionOutboxRepository;
import io.devflow.board.internal.repository.BoardAuditRepository;
import io.devflow.board.internal.repository.BoardDraftSaveReceiptRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskAttachmentRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.storage.ObjectStorageClient;
import io.devflow.board.internal.storage.StorageProperties;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import io.devflow.common.config.JpaAuditingConfig;

/**
 * PG17 integration tests for Board synchronous workspace erasure, dual-key PENDING attachment outbox,
 * {@code board_task_key_counters} / {@code board_draft_save_receipts} / {@code board_account_cleanup_jobs}
 * removal, and synchronous {@code user.account_deleted} Board audit anonymization (T-064 tasks 3.2 &amp; 3.3).
 */
@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = BoardWorkspaceErasureAndAnonymizationPg17IntegrationTest.FullBoardTestApp.class)
@Import({
        AccountCleanupProcessor.class,
        AccountDeletionEventListener.class,
        AttachmentDeletionWorker.class,
        WorkspaceAttachmentLock.class,
        UserWriteLock.class,
        BoardWorkspaceErasureAndAnonymizationPg17IntegrationTest.SupportBeans.class
})
class BoardWorkspaceErasureAndAnonymizationPg17IntegrationTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackages = "io.devflow.board.internal.entity")
    @EnableJpaRepositories(basePackages = "io.devflow.board.internal.repository")
    @Import(JpaAuditingConfig.class)
    static class FullBoardTestApp {}

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    private static final Instant FIXED_NOW = Instant.parse("2026-12-15T10:00:00Z");

    @TestConfiguration
    static class SupportBeans {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        Clock clock() {
            return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        }

        @Bean
        ObjectStorageClient objectStorageClient() {
            return mock(ObjectStorageClient.class);
        }

        @Bean
        AttachmentCleanupExecutor attachmentCleanupExecutor() {
            return mock(AttachmentCleanupExecutor.class);
        }

        @Bean
        TaskAttachmentMetrics taskAttachmentMetrics() {
            return mock(TaskAttachmentMetrics.class);
        }

        @Bean
        StorageProperties storageProperties() {
            return new StorageProperties();
        }
    }

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.flyway.locations", () -> "filesystem:"
                + System.getProperty("devflow.test.migration-location"));
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.open-in-view", () -> false);
    }

    @Autowired private AccountDeletionEventListener listener;
    @Autowired private BoardRepository boards;
    @Autowired private ColumnRepository columns;
    @Autowired private TaskRepository tasks;
    @Autowired private BoardAuditRepository audits;
    @Autowired private TaskAttachmentRepository attachments;
    @Autowired private AttachmentDeletionOutboxRepository outbox;
    @Autowired private AccountCleanupJobRepository cleanupJobs;
    @Autowired private BoardDraftSaveReceiptRepository draftReceipts;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void erasesWorkspaceSynchronouslyWithDualKeyPendingOutboxAndPreservesOtherWorkspace() {
        UUID wsTarget = UUID.fromString("55000000-0000-0000-0000-000000000001");
        UUID wsOther = UUID.fromString("55000000-0000-0000-0000-000000000002");
        UUID actor = UUID.fromString("66000000-0000-0000-0000-000000000001");

        BoardEntity targetBoard = boards.saveAndFlush(new BoardEntity(wsTarget, "Target Board"));
        ColumnEntity targetCol = columns.saveAndFlush(new ColumnEntity(targetBoard, "Todo", 0, StatusCategory.TODO));
        TaskEntity targetTask = tasks.saveAndFlush(new TaskEntity(targetCol, "Card 1", 0));

        BoardEntity otherBoard = boards.saveAndFlush(new BoardEntity(wsOther, "Other Board"));
        ColumnEntity otherCol = columns.saveAndFlush(new ColumnEntity(otherBoard, "Todo", 0, StatusCategory.TODO));
        tasks.saveAndFlush(new TaskEntity(otherCol, "Other Card", 0));

        audits.saveAndFlush(new BoardAuditEntity(actor, "CREATE", "BOARD", targetBoard.getId(), wsTarget,
                UUID.randomUUID(), "198.51.100.10", "[\"name\"]"));
        audits.saveAndFlush(new BoardAuditEntity(actor, "CREATE", "BOARD", otherBoard.getId(), wsOther,
                UUID.randomUUID(), "198.51.100.11", "[\"name\"]"));

        Instant futureExpiry = FIXED_NOW.plusSeconds(300);
        String pendingKey = "ws/" + wsTarget + "/task/" + targetTask.getId() + "/pending.bin";
        String readyKey = "ws/" + wsTarget + "/task/" + targetTask.getId() + "/ready.bin";
        attachments.saveAndFlush(new TaskAttachmentEntity(
                UUID.randomUUID(), targetTask.getId(), wsTarget, pendingKey,
                "pending.bin", "application/octet-stream", 128L,
                TaskAttachmentStatus.PENDING, actor, futureExpiry, FIXED_NOW));
        attachments.saveAndFlush(new TaskAttachmentEntity(
                UUID.randomUUID(), targetTask.getId(), wsTarget, readyKey,
                "ready.bin", "application/octet-stream", 256L,
                TaskAttachmentStatus.READY, actor, null, FIXED_NOW));

        cleanupJobs.saveAndFlush(new AccountCleanupJobEntity(AccountCleanupKind.WORKSPACE, wsTarget, actor, FIXED_NOW));
        draftReceipts.saveAndFlush(new BoardDraftSaveReceiptEntity(
                new BoardDraftSaveReceiptId(wsTarget, actor, UUID.randomUUID()),
                "fp-1234", targetBoard.getId(), FIXED_NOW, futureExpiry));
        jdbc.update("UPDATE board_task_key_counters SET last_number = 42 WHERE workspace_id = ?", wsTarget);
        jdbc.update("UPDATE board_task_key_counters SET last_number = 7 WHERE workspace_id = ?", wsOther);

        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(wsTarget, FIXED_NOW);
        listener.onWorkspaceErasureRequested(event);

        assertThat(event.acknowledgedParticipants()).containsExactly(WorkspaceErasureRequestedEvent.Participant.BOARD);
        assertThat(boards.findByWorkspaceIdOrderByCreatedAtAscIdAsc(wsTarget)).isEmpty();
        assertThat(boards.findByWorkspaceIdOrderByCreatedAtAscIdAsc(wsOther)).hasSize(1);
        assertThat(audits.findAll()).extracting(BoardAuditEntity::getWorkspaceId).containsExactly(wsOther);
        assertThat(cleanupJobs.findByKindAndSubjectId(AccountCleanupKind.WORKSPACE, wsTarget)).isEmpty();
        assertThat(draftReceipts.findAll()).isEmpty();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_task_key_counters WHERE workspace_id = ?", Integer.class, wsTarget))
                .isZero();
        assertThat(jdbc.queryForObject(
                "SELECT last_number FROM board_task_key_counters WHERE workspace_id = ?", Integer.class, wsOther))
                .isEqualTo(7);

        // Dual-key outbox: PENDING enqueues both staging/<key> and <key> at expiresAt + grace; READY enqueues <key> now.
        List<String> queuedKeys = outbox.findAll().stream()
                .map(entry -> entry.getObjectKey())
                .toList();
        assertThat(queuedKeys).containsExactlyInAnyOrder(
                TaskAttachmentService.stagingObjectKey(pendingKey),
                pendingKey,
                readyKey);
        Instant expectedPendingDue = futureExpiry.plus(AttachmentDeletionWorker.STAGING_CLEANUP_GRACE);
        assertThat(outbox.findAll().stream()
                .filter(e -> e.getObjectKey().equals(pendingKey)
                        || e.getObjectKey().equals(TaskAttachmentService.stagingObjectKey(pendingKey)))
                .map(e -> e.getNextAttemptAt())
                .toList())
                .containsOnly(expectedPendingDue);
    }

    @Test
    void anonymisesUserBoardAuditRowsSynchronouslyInIdAscOrderOnAccountDeleted() {
        UUID ws = UUID.fromString("55000000-0000-0000-0000-000000000099");
        UUID deletedUser = UUID.fromString("66000000-0000-0000-0000-000000000010");
        UUID keptUser = UUID.fromString("66000000-0000-0000-0000-000000000020");

        BoardAuditEntity deleted1 = audits.saveAndFlush(new BoardAuditEntity(
                deletedUser, "CREATE", "TASK", UUID.randomUUID(), ws,
                UUID.randomUUID(), "203.0.113.10", "[\"title\"]"));
        BoardAuditEntity deleted2 = audits.saveAndFlush(new BoardAuditEntity(
                deletedUser, "UPDATE", "TASK", UUID.randomUUID(), ws,
                UUID.randomUUID(), "203.0.113.11", "[\"priority\"]"));
        BoardAuditEntity kept = audits.saveAndFlush(new BoardAuditEntity(
                keptUser, "CREATE", "TASK", UUID.randomUUID(), ws,
                UUID.randomUUID(), "203.0.113.12", "[\"title\"]"));

        listener.record(new UserAccountDeletedEvent(deletedUser, FIXED_NOW));

        assertThat(audits.findById(deleted1.getId()).orElseThrow().getActorId()).isEqualTo(DeletedUser.ID);
        assertThat(audits.findById(deleted1.getId()).orElseThrow().getClientIp()).isNull();
        assertThat(audits.findById(deleted2.getId()).orElseThrow().getActorId()).isEqualTo(DeletedUser.ID);
        assertThat(audits.findById(deleted2.getId()).orElseThrow().getClientIp()).isNull();
        assertThat(audits.findById(kept.getId()).orElseThrow().getActorId()).isEqualTo(keptUser);
        assertThat(audits.findById(kept.getId()).orElseThrow().getClientIp()).isEqualTo("203.0.113.12");
        assertThat(cleanupJobs.findByKindAndSubjectId(AccountCleanupKind.USER, deletedUser)).isPresent();
    }
}
