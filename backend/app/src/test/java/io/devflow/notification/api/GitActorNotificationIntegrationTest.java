package io.devflow.notification.api;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-049: a linked member's own merge no longer notifies them, while other assignees still are notified.
 * Real outbox, real AuthApi identity lookup, real Notification consumer and Board task lookup.
 */
@Testcontainers
@SpringBootTest(properties = {"devflow.gitci.outbox.worker-enabled=false", "devflow.board.git.auto-transition-enabled=false"})
class GitActorNotificationIntegrationTest {
    static final long MERGER_GH = 5_000_005L, STRANGER_GH = 6_000_006L;
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17-alpine");
    @Autowired JdbcTemplate jdbc;
    @Autowired io.devflow.gitci.internal.GitDomainEventOutbox outbox;
    UUID workspace, repo, column, merger, teammate;

    @DynamicPropertySource static void config(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        r.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        r.add("spring.flyway.enabled", () -> "true");
    }

    @BeforeEach void fixtures() {
        jdbc.update("DELETE FROM repositories");
        jdbc.update("DELETE FROM boards");
        jdbc.update("DELETE FROM workspaces WHERE slug LIKE 't049n-%'");
        jdbc.update("DELETE FROM users WHERE email LIKE 't049n-%'");
        merger = user(); teammate = user();
        workspace = jdbc.queryForObject("INSERT INTO workspaces(name,slug,owner_id) VALUES ('t049n',?,?) RETURNING id", UUID.class,
                "t049n-" + UUID.randomUUID(), teammate);
        for (UUID member : List.of(merger, teammate))
            jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'MEMBER')", workspace, member);
        jdbc.update("INSERT INTO user_identities(user_id,provider,provider_user_id,linked_at) VALUES (?,'GITHUB',?,now())", merger, Long.toString(MERGER_GH));
        UUID board = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'fixture') RETURNING id", UUID.class, workspace);
        column = jdbc.queryForObject("INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'fixture',0,'TODO') RETURNING id", UUID.class, board);
        repo = UUID.randomUUID();
        jdbc.update("INSERT INTO repositories(id,workspace_id,provider,remote_repo_id,name,repository_url,webhook_secret_ref) "
                + "VALUES (?,?,'GITHUB','123','fixture','https://github.com/test/repo','test:t049n')", repo, workspace);
    }

    @Test void linkedMergerIsNotNotifiedButOtherAssigneesAre() {
        UUID ownTask = task(merger), teammateTask = task(teammate);
        mergedRow(ownTask, MERGER_GH); mergedRow(teammateTask, MERGER_GH);

        outbox.dispatch();

        assertThat(notified()).containsExactly(Map.entry(teammate, teammateTask));
    }

    @Test void withoutALinkedSenderTheAssigneeIsStillNotified() {
        UUID ownTask = task(merger);
        mergedRow(ownTask, STRANGER_GH);

        outbox.dispatch();

        assertThat(notified()).containsExactly(Map.entry(merger, ownTask));
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name) VALUES (?,?,'x','t049n')", id, "t049n-" + id + "@example.test");
        return id;
    }
    private UUID task(UUID assignee) {
        return jdbc.queryForObject("INSERT INTO tasks(column_id,title,position,assignee_id) VALUES (?,'fixture',0,?) RETURNING id", UUID.class, column, assignee);
    }
    private void mergedRow(UUID task, long githubId) {
        jdbc.update("INSERT INTO git_domain_event_outbox(id,repository_id,workspace_id,task_id,event_type,git_object_key,repo,pr_url,occurred_at,actor_github_id) "
                + "VALUES (?,?,?,?,'git.pr_merged','9','test/repo','https://github.com/test/repo/pull/9',CURRENT_TIMESTAMP,?)",
                UUID.randomUUID(), repo, workspace, task, githubId);
    }
    private List<Map.Entry<UUID, UUID>> notified() {
        return jdbc.query("SELECT recipient_id,reference_id FROM notifications WHERE type='git.pr_merged' AND workspace_id=?",
                (rs, n) -> Map.entry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), workspace);
    }
}
