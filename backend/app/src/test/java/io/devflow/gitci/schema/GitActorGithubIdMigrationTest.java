package io.devflow.gitci.schema;

import static org.assertj.core.api.Assertions.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** T-049: git_domain_event_outbox.actor_github_id (V22) on real PostgreSQL. */
class GitActorGithubIdMigrationTest extends GitCiPostgresSupport {
    private static final String INSERT = "INSERT INTO git_domain_event_outbox(id,repository_id,workspace_id,task_id,event_type,"
            + "git_object_key,repo,pr_url,occurred_at,actor_github_id) VALUES (?,?,?,?,?,?,'test/repo',?,CURRENT_TIMESTAMP,?)";

    @Override boolean migrateBeforeEach() { return false; }

    private UUID[] repository() {
        UUID repo = insert("repositories", row("repositories"));
        return new UUID[] {repo, jdbc.queryForObject("SELECT workspace_id FROM repositories WHERE id=?", UUID.class, repo)};
    }

    @Test void v22AddsNullableBigintAndKeepsExistingRowsNull() {
        migration("21").migrate();
        UUID[] repo = repository();
        UUID legacy = UUID.randomUUID();
        jdbc.update("INSERT INTO git_domain_event_outbox(id,repository_id,workspace_id,task_id,event_type,git_object_key,repo,pr_url,occurred_at) "
                + "VALUES (?,?,?,?,'git.pr_merged','7','test/repo','https://github.com/test/repo/pull/7',CURRENT_TIMESTAMP)",
                legacy, repo[0], repo[1], UUID.randomUUID());

        migration("22").migrate(); migration("22").validate();

        var column = jdbc.queryForMap("SELECT data_type,is_nullable FROM information_schema.columns WHERE table_schema=? "
                + "AND table_name='git_domain_event_outbox' AND column_name='actor_github_id'", schema);
        assertThat(column).containsEntry("data_type", "bigint").containsEntry("is_nullable", "YES");
        assertThat(jdbc.queryForObject("SELECT actor_github_id FROM git_domain_event_outbox WHERE id=?", Long.class, legacy)).isNull();
    }

    @Test void positiveIdIsAcceptedOnPullRequestRowsAndLargeGithubIdsFit() {
        migration("22").migrate();
        UUID[] repo = repository();
        for (String type : new String[] {"git.pr_opened", "git.pr_merged"}) {
            UUID id = UUID.randomUUID();
            jdbc.update(INSERT, id, repo[0], repo[1], UUID.randomUUID(), type, "1", "https://github.com/test/repo/pull/1", 4_294_967_296L);
            assertThat(jdbc.queryForObject("SELECT actor_github_id FROM git_domain_event_outbox WHERE id=?", Long.class, id))
                    .isEqualTo(4_294_967_296L);
        }
    }

    @Test void nonPositiveIdsAreRejected() {
        migration("22").migrate();
        UUID[] repo = repository();
        for (long invalid : new long[] {0L, -1L}) {
            sqlState("23514", () -> jdbc.update(INSERT, UUID.randomUUID(), repo[0], repo[1], UUID.randomUUID(), "git.pr_opened",
                    "2", "https://github.com/test/repo/pull/2", invalid));
        }
    }

    @Test void commitRowsCanNeverCarryAnId() {
        migration("22").migrate();
        UUID[] repo = repository();
        sqlState("23514", () -> jdbc.update(INSERT, UUID.randomUUID(), repo[0], repo[1], UUID.randomUUID(), "git.commit_linked",
                SHA, null, 42L));
        jdbc.update(INSERT, UUID.randomUUID(), repo[0], repo[1], UUID.randomUUID(), "git.commit_linked", SHA, null, null);
        assertThat(count("git_domain_event_outbox")).isEqualTo(1);
    }
}
