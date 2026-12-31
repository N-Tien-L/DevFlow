package io.devflow.gitci.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.testsupport.SharedPostgresDatabase;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class GitHubAppMigrationIntegrationTest extends SharedPostgresDatabase {
    private static final Database POSTGRES = newDevflowDatabase();
    private final String schema = "git_app_" + UUID.randomUUID().toString().replace("-", "");
    private final JdbcTemplate jdbc = connect();

    private JdbcTemplate connect() {
        return new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl() + "&currentSchema=" + schema,
                POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private void migrate(String version) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas(schema).defaultSchema(schema).target(version).load().migrate();
    }

    @Test
    void upgradePreservesSessionsAndManualFormsIncludingReceiptsAndLinks() {
        migrate("45");
        UUID actor = UUID.randomUUID();
        UUID family = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name) VALUES (?,'test@example.org','hash','Test')", actor);
        jdbc.update("""
                INSERT INTO refresh_tokens(id,family_id,user_id,expires_at)
                VALUES (?,?,?,now()+interval '1 day')
                """, family, family, actor);
        UUID repo = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories(id,workspace_id,provider,remote_repo_id,name,repository_url,
                                         webhook_secret_ref,webhook_secret_ciphertext,webhook_secret_key_version)
                VALUES (?,gen_random_uuid(),'GITHUB','12','a/property','url','ref',null,null),
                       (gen_random_uuid(),gen_random_uuid(),'GITHUB',null,'a/pending','url',null,'pending',1),
                       (gen_random_uuid(),gen_random_uuid(),'GITHUB','13','a/verified','url',null,'verified',1)
                """, repo);
        jdbc.update("""
                INSERT INTO github_webhook_receipts(repository_id,delivery_id,payload_sha256,event_name,status,completed_at)
                VALUES (?,'delivery',repeat('a',64),'push','COMPLETED',now())
                """, repo);
        UUID task = UUID.randomUUID();
        UUID commit = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO git_commits(id,repository_id,sha,message,task_id,committed_at)
                VALUES (?,?,repeat('a',40),'test',?,now())
                """, commit, repo, task);
        jdbc.update("INSERT INTO git_commit_task_links(commit_id,task_id,source_kind) VALUES (?,?,'MESSAGE')", commit, task);
        migrate("46");
        migrate("47");
        assertThat(jdbc.queryForList("""
                SELECT coalesce(webhook_secret_ref,webhook_secret_ciphertext) FROM repositories
                WHERE connection_mode='MANUAL' AND NOT draft_enabled AND installation_id IS NULL
                """, String.class)).containsExactlyInAnyOrder("ref", "pending", "verified");
        assertThat(jdbc.queryForObject("""
                SELECT family_id FROM refresh_tokens WHERE user_id=? AND session_token_version=0
                  AND used_at IS NULL AND revoked_at IS NULL AND expires_at>now()
                """, UUID.class, actor)).isEqualTo(family);
        jdbc.update("""
                UPDATE repositories SET connection_mode='APP', board_id=gen_random_uuid(), installation_id=9,
                  app_access='ACTIVE', webhook_secret_ref=null, binding_revision=1 WHERE id=?
                """, repo);
        assertThat(jdbc.queryForObject("""
                SELECT l.task_id FROM github_webhook_receipts r JOIN git_commits c USING(repository_id)
                JOIN git_commit_task_links l ON l.commit_id=c.id WHERE r.repository_id=? AND r.delivery_id='delivery'
                """, UUID.class, repo)).isEqualTo(task);
    }

    private void claim() {
        jdbc.update("""
                INSERT INTO repositories(workspace_id,board_id,provider,name,repository_url,remote_repo_id,
                                         connection_mode,installation_id,app_access,binding_revision)
                VALUES (gen_random_uuid(),gen_random_uuid(),'GITHUB','a/b','url','12','APP',9,'ACTIVE',1)
                """);
    }

    @Test
    void freshInstallRejectsMixedSourcesAndConflictingRoutesAndRetainsRemovalEvidence() {
        migrate("47");
        claim();
        assertThatThrownBy(this::claim).isInstanceOf(DuplicateKeyException.class);
        for (String invalid : new String[]{"webhook_secret_ref='ref'", "installation_id=null", "board_id=null",
                "remote_repo_id=null", "remote_repo_id='012'", "app_access=null", "connection_mode='MANUAL'"}) {
            assertThatThrownBy(() -> jdbc.update("UPDATE repositories SET " + invalid))
                    .as(invalid).isInstanceOf(DataIntegrityViolationException.class);
        }
        jdbc.update("""
                UPDATE repositories SET connection_mode='MANUAL',installation_id=null,app_access=null,
                    webhook_secret_ciphertext='fresh',webhook_secret_key_version=1,removal_pending=true,
                    removal_installation_id=9,removal_repository_id=12,binding_revision=2
                """);
        assertThatThrownBy(() -> jdbc.update("UPDATE repositories SET removal_repository_id=null"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE repositories SET draft_enabled=true"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(connect().queryForObject("""
                SELECT removal_installation_id FROM repositories WHERE removal_pending AND removal_repository_id=12
                    AND connection_mode='MANUAL' AND installation_id IS NULL
                """, Long.class)).isEqualTo(9L);
        claim();
    }

    @Test
    void setupCannotOutliveTenMinutesAndLifecycleReceiptsDeduplicateEachIdentity() {
        migrate("47");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO github_app_flows(workspace_id,actor_id,intent,state_hash,browser_hash,expires_at)
                VALUES (gen_random_uuid(),gen_random_uuid(),'INSTALL',repeat('a',64),repeat('b',64),
                    now()+interval '10 minutes 1 second')
                """)).isInstanceOf(DataIntegrityViolationException.class);
        String receipt = "INSERT INTO github_app_lifecycle_receipts(delivery_id,payload_sha256) VALUES (?,?)";
        jdbc.update(receipt, "first", "a".repeat(64));
        assertThatThrownBy(() -> jdbc.update(receipt, "second", "a".repeat(64)))
                .isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(receipt, "first", "b".repeat(64)))
                .isInstanceOf(DuplicateKeyException.class);
    }
}
