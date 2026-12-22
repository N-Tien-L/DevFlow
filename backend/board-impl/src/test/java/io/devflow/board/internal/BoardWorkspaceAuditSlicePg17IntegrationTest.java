package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardAuditActorKind;
import io.devflow.board.api.BoardAuditProjectionItem;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import io.devflow.common.event.DeletedUser;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * PG17 integration tests for {@link BoardApi#findWorkspaceAuditSlice(WorkspaceAuditSliceQuery)} (T-064 task 3.1).
 */
@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = TestBoardApplication.class)
@Import(BoardService.class)
class BoardWorkspaceAuditSlicePg17IntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    private static final UUID WORKSPACE_ONE = UUID.fromString("11000000-0000-0000-0000-000000000011");
    private static final UUID WORKSPACE_TWO = UUID.fromString("11000000-0000-0000-0000-000000000022");
    private static final UUID ACTOR_ALICE = UUID.fromString("22000000-0000-0000-0000-000000000001");
    private static final UUID ACTOR_BOB = UUID.fromString("22000000-0000-0000-0000-000000000002");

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

    @Autowired private BoardApi boardApi;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void enforcesWorkspaceIsolationAndMapsAllTwentyAllowlistedActions() {
        Instant base = Instant.parse("2026-12-10T10:00:00Z");
        record RowSpec(String resourceType, String rawAction, String commentOp, String expectedAction) {}
        List<RowSpec> specs = List.of(
                new RowSpec("BOARD", "CREATE", null, "BOARD_CREATED"),
                new RowSpec("BOARD", "UPDATE", null, "BOARD_UPDATED"),
                new RowSpec("BOARD", "ARCHIVE", null, "BOARD_ARCHIVED"),
                new RowSpec("BOARD", "RESTORE", null, "BOARD_RESTORED"),
                new RowSpec("BOARD", "DELETE", null, "BOARD_DELETED"),
                new RowSpec("COLUMN", "CREATE", null, "COLUMN_CREATED"),
                new RowSpec("COLUMN", "UPDATE", null, "COLUMN_UPDATED"),
                new RowSpec("COLUMN", "DELETE", null, "COLUMN_DELETED"),
                new RowSpec("COLUMN", "REORDER", null, "COLUMN_REORDERED"),
                new RowSpec("TASK", "CREATE", null, "TASK_CREATED"),
                new RowSpec("TASK", "UPDATE", null, "TASK_UPDATED"),
                new RowSpec("TASK", "ARCHIVE", null, "TASK_ARCHIVED"),
                new RowSpec("TASK", "RESTORE", null, "TASK_RESTORED"),
                new RowSpec("TASK", "DELETE", null, "TASK_DELETED"),
                new RowSpec("TASK", "REORDER", null, "TASK_REORDERED"),
                new RowSpec("TASK", "MOVE", null, "TASK_MOVED"),
                new RowSpec("TASK", "LINK_CREATED", null, "TASK_LINK_CREATED"),
                new RowSpec("TASK", "LINK_DELETED", null, "TASK_LINK_DELETED"),
                new RowSpec("TASK", "UPDATE", "EDIT", "TASK_COMMENT_EDITED"),
                new RowSpec("TASK", "UPDATE", "DELETE", "TASK_COMMENT_DELETED"));

        for (int i = 0; i < specs.size(); i++) {
            RowSpec s = specs.get(i);
            insertAuditRow(
                    UUID.randomUUID(), WORKSPACE_ONE, ACTOR_ALICE, s.rawAction(), s.resourceType(),
                    UUID.randomUUID(), "MANUAL", null, s.commentOp(), "[\"title\"]",
                    base.plusSeconds(i));
        }
        // Foreign workspace noise
        insertAuditRow(
                UUID.randomUUID(), WORKSPACE_TWO, ACTOR_BOB, "CREATE", "BOARD",
                UUID.randomUUID(), "MANUAL", null, null, "[\"name\"]", base.plusSeconds(100));

        WorkspaceAuditSlice all = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, null, null, null, null, base.plusSeconds(200), null, null, 50));

        assertThat(all.hasMore()).isFalse();
        assertThat(all.items()).hasSize(20);
        assertThat(all.items().stream().map(BoardAuditProjectionItem::action).toList())
                .containsExactlyInAnyOrderElementsOf(specs.stream().map(RowSpec::expectedAction).toList());

        // TASK_UPDATED filter must NOT include TASK_COMMENT_EDITED / TASK_COMMENT_DELETED
        WorkspaceAuditSlice taskUpdated = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, null, "TASK_UPDATED", null, null, base.plusSeconds(200), null, null, 50));
        assertThat(taskUpdated.items()).hasSize(1);
        assertThat(taskUpdated.items().getFirst().action()).isEqualTo("TASK_UPDATED");

        WorkspaceAuditSlice commentEdited = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, null, "TASK_COMMENT_EDITED", null, null, base.plusSeconds(200), null, null, 50));
        assertThat(commentEdited.items()).hasSize(1);
        assertThat(commentEdited.items().getFirst().action()).isEqualTo("TASK_COMMENT_EDITED");

        // Unknown / Auth action returns empty slice
        WorkspaceAuditSlice authAction = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, null, "WORKSPACE_SETTINGS_UPDATED", null, null, base.plusSeconds(200), null, null, 50));
        assertThat(authAction.items()).isEmpty();
        assertThat(authAction.hasMore()).isFalse();
    }

    @Test
    void projectsActorKindsAndExcludesSystemGitFromUuidActorFilter() {
        Instant base = Instant.parse("2026-12-10T11:00:00Z");
        UUID userRow = UUID.randomUUID();
        UUID deletedRow = UUID.randomUUID();
        UUID gitRow = UUID.randomUUID();

        insertAuditRow(userRow, WORKSPACE_ONE, ACTOR_ALICE, "CREATE", "TASK",
                UUID.randomUUID(), "MANUAL", null, null, "[\"title\",\"priority\"]", base);
        insertAuditRow(deletedRow, WORKSPACE_ONE, DeletedUser.ID, "UPDATE", "TASK",
                UUID.randomUUID(), "MANUAL", null, null, "[\"description\"]", base.plusSeconds(1));
        insertAuditRow(gitRow, WORKSPACE_ONE, null, "MOVE", "TASK",
                UUID.randomUUID(), "GIT", UUID.randomUUID(), null, "[\"columnId\",\"position\"]", base.plusSeconds(2));

        WorkspaceAuditSlice all = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, null, null, null, null, base.plusSeconds(10), null, null, 10));
        assertThat(all.items()).hasSize(3);
        assertThat(all.items().get(0).actorKind()).isEqualTo(BoardAuditActorKind.SYSTEM_GIT);
        assertThat(all.items().get(0).actorId()).isNull();
        assertThat(all.items().get(1).actorKind()).isEqualTo(BoardAuditActorKind.DELETED_USER);
        assertThat(all.items().get(1).actorId()).isEqualTo(DeletedUser.ID);
        assertThat(all.items().get(2).actorKind()).isEqualTo(BoardAuditActorKind.USER);
        assertThat(all.items().get(2).actorId()).isEqualTo(ACTOR_ALICE);
        assertThat(all.items().get(2).changedFields()).containsExactly("title", "priority");

        WorkspaceAuditSlice deletedOnly = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, DeletedUser.ID, null, null, null, base.plusSeconds(10), null, null, 10));
        assertThat(deletedOnly.items()).extracting(BoardAuditProjectionItem::localId).containsExactly(deletedRow);

        WorkspaceAuditSlice aliceOnly = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, ACTOR_ALICE, null, null, null, base.plusSeconds(10), null, null, 10));
        assertThat(aliceOnly.items()).extracting(BoardAuditProjectionItem::localId).containsExactly(userRow);
    }

    @Test
    void ordersEqualTimestampsByUnsigned128BitUuidDescAndSupportsKeysetContinuation() {
        Instant sameTime = Instant.parse("2026-12-10T12:00:00.123456Z");
        UUID idLowest = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID idMidLow = UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff");
        UUID idMidHigh = UUID.fromString("80000000-0000-0000-0000-000000000000");
        UUID idHighest = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

        for (UUID id : List.of(idLowest, idMidHigh, idHighest, idMidLow)) {
            insertAuditRow(id, WORKSPACE_ONE, ACTOR_ALICE, "UPDATE", "TASK",
                    UUID.randomUUID(), "MANUAL", null, null, "[\"title\"]", sameTime);
        }

        WorkspaceAuditSlice page1 = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, null, null, null, null, sameTime, null, null, 2));
        assertThat(page1.hasMore()).isTrue();
        assertThat(page1.items()).extracting(BoardAuditProjectionItem::localId)
                .containsExactly(idHighest, idMidHigh);

        BoardAuditProjectionItem cursor = page1.items().getLast();
        WorkspaceAuditSlice page2 = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, null, null, null, null, sameTime, cursor.occurredAt(), cursor.localId(), 2));
        assertThat(page2.hasMore()).isFalse();
        assertThat(page2.items()).extracting(BoardAuditProjectionItem::localId)
                .containsExactly(idMidLow, idLowest);
    }

    @Test
    void appliesFromToAndCutoffInclusiveBounds() {
        Instant t1 = Instant.parse("2026-12-10T09:00:00Z");
        Instant t2 = Instant.parse("2026-12-10T10:00:00Z");
        Instant t3 = Instant.parse("2026-12-10T11:00:00Z");
        UUID id1 = UUID.randomUUID();
        UUID id2 = UUID.randomUUID();
        UUID id3 = UUID.randomUUID();

        insertAuditRow(id1, WORKSPACE_ONE, ACTOR_ALICE, "CREATE", "BOARD", UUID.randomUUID(), "MANUAL", null, null, "[]", t1);
        insertAuditRow(id2, WORKSPACE_ONE, ACTOR_ALICE, "UPDATE", "BOARD", UUID.randomUUID(), "MANUAL", null, null, "[]", t2);
        insertAuditRow(id3, WORKSPACE_ONE, ACTOR_ALICE, "ARCHIVE", "BOARD", UUID.randomUUID(), "MANUAL", null, null, "[]", t3);

        WorkspaceAuditSlice filtered = boardApi.findWorkspaceAuditSlice(new WorkspaceAuditSliceQuery(
                WORKSPACE_ONE, null, null, t2, t3, t2, null, null, 10));
        assertThat(filtered.items()).extracting(BoardAuditProjectionItem::localId).containsExactly(id2);
    }

    private void insertAuditRow(
            UUID id,
            UUID workspaceId,
            UUID actorId,
            String action,
            String resourceType,
            UUID resourceId,
            String cause,
            UUID sourceEventId,
            String commentOp,
            String changedFields,
            Instant createdAt) {
        boolean isMove = "MOVE".equals(action);
        jdbc.update(
                """
                INSERT INTO board_audit_events (
                    id, actor_id, action, resource_type, resource_id, workspace_id,
                    correlation_id, client_ip, changed_fields, source_column_id, destination_column_id,
                    cause, source_event_id, comment_id, comment_operation, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                actorId,
                action,
                resourceType,
                resourceId,
                workspaceId,
                UUID.randomUUID(),
                "203.0.113.42",
                changedFields,
                isMove ? UUID.randomUUID() : null,
                isMove ? UUID.randomUUID() : null,
                cause,
                sourceEventId,
                commentOp != null ? UUID.randomUUID() : null,
                commentOp,
                Timestamp.from(createdAt));
    }
}
