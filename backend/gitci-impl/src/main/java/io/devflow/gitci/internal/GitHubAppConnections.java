package io.devflow.gitci.internal;

import io.devflow.board.api.BoardApi;
import io.devflow.gitci.internal.GitHubAppOAuthService.Access;
import io.devflow.gitci.internal.GitHubAppOAuthService.Failure;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class GitHubAppConnections {
    private static final Logger log = LoggerFactory.getLogger(GitHubAppConnections.class);
    private final GitHubAppOAuthService oauth;
    private final GitHubAppCatalog catalog;
    private final GitHubReadBindings readBindings;
    private final BoardApi boards;
    private final RepositorySecretCipher cipher;
    private final RepositoryOnboardingProperties onboarding;
    private final GitHubWebhookProperties hooks;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final MeterRegistry metrics;
    private final GitHubAppLifecycleAccess lifecycleAccess;

    GitHubAppConnections(GitHubAppOAuthService oauth, GitHubAppCatalog catalog, GitHubReadBindings readBindings,
                         BoardApi boards, RepositorySecretCipher cipher, RepositoryOnboardingProperties onboarding,
                         GitHubWebhookProperties hooks, JdbcTemplate jdbc,
                         PlatformTransactionManager manager, MeterRegistry metrics, GitHubAppOAuthConfig config,
                         @Value("${devflow.gitci.github-app.app-id:0}") long appId,
                         @Value("${devflow.gitci.github-app.webhook-secret:}") String webhookSecret) {
        this(oauth, catalog, readBindings, boards, cipher, onboarding, hooks, jdbc, manager, metrics,
                config, appId, webhookSecret, null);
    }

    @Autowired
    GitHubAppConnections(GitHubAppOAuthService oauth, GitHubAppCatalog catalog, GitHubReadBindings readBindings,
                         BoardApi boards, RepositorySecretCipher cipher, RepositoryOnboardingProperties onboarding,
                         GitHubWebhookProperties hooks, JdbcTemplate jdbc,
                         PlatformTransactionManager manager, MeterRegistry metrics, GitHubAppOAuthConfig config,
                         @Value("${devflow.gitci.github-app.app-id:0}") long appId,
                         @Value("${devflow.gitci.github-app.webhook-secret:}") String webhookSecret,
                         GitHubAppLifecycleAccess lifecycleAccess) {
        this.oauth = oauth;
        this.catalog = catalog;
        this.readBindings = readBindings;
        this.boards = boards;
        this.cipher = cipher;
        this.onboarding = onboarding;
        this.hooks = hooks;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.metrics = metrics;
        this.lifecycleAccess = lifecycleAccess;
        if (config.enabled && (appId <= 0 || !webhookSecret.matches("[!-~]{32,512}")
                || webhookSecret.equals(config.clientSecret) || !config.origin.equals(onboarding.validatedBaseUrl())
                || !hooks.isEnabled() || !cipher.available() || hooks.getBindings().values().stream()
                .anyMatch(b -> webhookSecret.equals(b.getCurrent()) || webhookSecret.equals(b.getPrevious())))) {
            throw new IllegalStateException("GitHub App requires a dedicated webhook secret and working manual recovery");
        }
    }

    record Selection(@Positive long installationId, @Positive long repositoryId, @NotNull UUID boardId,
                     UUID upgradeRepositoryId) {}
    record Saved(UUID id) {}
    record Manual(UUID id, String callbackUrl, String webhookSecret) {
        @Override public String toString() { return "Manual webhook issued"; }
    }

    private record Existing(UUID id, UUID board, String remote, Long installation, String access,
                            String mode, boolean pending, String name, String url) {}

    private record RollbackTarget(long installationId, long repositoryId) {}

    List<GitHubAppCatalog.Installation> installations(Access access) {
        return choices(access, catalog::installations);
    }

    List<GitHubAppCatalog.Repository> repositories(Access access, long installation) {
        if (installation <= 0) throw Failure.invalid();
        return choices(access, token -> catalog.repositories(token, installation));
    }

    private <T> T choices(Access access, Function<String,T> lookup) {
        String token = tx.execute(status -> oauth.credential(access, false));
        T result = lookup.apply(token);
        tx.executeWithoutResult(status -> oauth.credential(access, false));
        return result;
    }

    Saved save(Access access, Selection selection) {
        String token = tx.execute(status -> {
            String value = oauth.credential(access, false);
            checkBoard(selection.boardId, access.workspace());
            return value;
        });
        // Never hold an account or repository lock during a network call.
        long generation = GitHubAppWebhookLifecycle.generation(jdbc, selection.installationId);
        var remote = catalog.verify(token, selection.installationId, selection.repositoryId);
        try {
            Saved saved = tx.execute(status -> {
                GitHubWebhookService.limitLocks(jdbc);
                var evidence = GitHubAppWebhookLifecycle.lockInstallation(jdbc, selection.installationId);
                oauth.credential(access, true);
                checkBoard(selection.boardId, access.workspace());
                if (evidence.generation() != generation || evidence.removed()) throw conflict();
                Saved result = bind(access.workspace(), selection, remote);
                GitHubAppWebhookLifecycle.clearRepositoryRemoval(jdbc, selection.installationId, remote.id());
                return result;
            });
            readBindings.evict(access.workspace(), saved.id);
            audit("bind", access.actor(), access.workspace(), saved.id);
            return saved;
        } catch (DuplicateKeyException duplicate) {
            throw conflict();
        }
    }

    private void checkBoard(UUID board, UUID workspace) {
        boards.findBoard(board).filter(b -> workspace.equals(b.workspaceId()) && !b.archived())
                .orElseThrow(Failure::denied);
    }

    private Saved bind(UUID workspace, Selection selection, GitHubAppCatalog.Repository remote) {
        String numeric = Long.toString(remote.id());
        String url = "https://github.com/" + remote.name();
        var matches = jdbc.query("""
                SELECT id, board_id, remote_repo_id, installation_id, app_access, connection_mode,
                       removal_pending, name, repository_url FROM repositories
                WHERE workspace_id=? AND provider='GITHUB'
                    AND (remote_repo_id=? OR (remote_repo_id IS NULL AND lower(name)=lower(?)) OR id=?)
                ORDER BY id FOR UPDATE
                """, (rs, i) -> new Existing(rs.getObject(1,UUID.class), rs.getObject(2,UUID.class),
                rs.getString(3), rs.getObject(4,Long.class), rs.getString(5), rs.getString(6),
                rs.getBoolean(7), rs.getString(8), rs.getString(9)),
                workspace, numeric, remote.name(), selection.upgradeRepositoryId);
        if (matches.isEmpty()) {
            if (selection.upgradeRepositoryId != null) throw conflict();
            UUID id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO repositories(id,workspace_id,board_id,provider,remote_repo_id,name,repository_url,
                        connection_mode,installation_id,app_access,binding_revision,delivery_mode_started_at)
                    VALUES (?,?,?,'GITHUB',?,?,?,'APP',?,'ACTIVE',1,clock_timestamp())
                    """, id, workspace, selection.boardId, numeric, remote.name(), url, selection.installationId);
            return new Saved(id);
        }
        if (matches.size() != 1) throw conflict();
        Existing row = matches.getFirst();
        if (row.pending || (row.remote == null ? !remote.name().equalsIgnoreCase(row.name) : !numeric.equals(row.remote))) {
            throw conflict();
        }
        if ("APP".equals(row.mode)) {
            if (!selection.boardId.equals(row.board) || !Long.valueOf(selection.installationId).equals(row.installation)
                    || (selection.upgradeRepositoryId != null && !row.id.equals(selection.upgradeRepositoryId))) {
                throw conflict();
            }
            if ("ACTIVE".equals(row.access)) {
                if (remote.name().equals(row.name) && url.equals(row.url)) {
                    return new Saved(row.id);
                }
                int changed = jdbc.update("""
                        UPDATE repositories SET name=?, repository_url=?,
                            binding_revision=binding_revision+1, updated_at=now()
                        WHERE id=? AND workspace_id=?
                        """, remote.name(), url, row.id, workspace);
                if (changed != 1) throw conflict();
                invalidateGrants(row.id);
                return new Saved(row.id);
            }
        } else if (!row.id.equals(selection.upgradeRepositoryId)) throw conflict();
        jdbc.update("""
                UPDATE repositories SET board_id=?, remote_repo_id=?, name=?, repository_url=?,
                    connection_mode='APP', installation_id=?, app_access='ACTIVE', binding_revision=binding_revision+1,
                    draft_enabled=false, opt_in_revision=opt_in_revision+1, manual_ping_required=false,
                    webhook_secret_ref=null, webhook_secret_ciphertext=null, webhook_secret_key_version=null,
                    previous_webhook_secret_ciphertext=null, previous_secret_valid_until=null,
                    delivery_mode_started_at=clock_timestamp(), updated_at=now()
                WHERE id=? AND workspace_id=?
                """, selection.boardId, numeric, remote.name(), url, selection.installationId, row.id, workspace);
        invalidateGrants(row.id);
        return new Saved(row.id);
    }

    String recoveryOrigin() {
        String origin = onboarding.validatedBaseUrl();
        if (origin == null || !origin.startsWith("https://") || !hooks.isEnabled() || !cipher.available()) {
            throw new Failure(503, "GITHUB_MANUAL_RECOVERY_UNAVAILABLE", 0);
        }
        return origin;
    }

    Manual rollback(UUID actor, UUID workspace, UUID id) {
        String callback = recoveryOrigin() + "/api/v1/gitci/webhook/github?repositoryId=" + id;
        String secret = RepositorySecretCipher.generateSecret();
        String encrypted = cipher.encrypt(id, secret);
        RollbackTarget target = tx.execute(status -> {
            GitHubWebhookService.limitLocks(jdbc);
            oauth.authorize(actor, workspace);
            return jdbc.query("""
                    SELECT installation_id, remote_repo_id::bigint
                    FROM repositories WHERE id=? AND workspace_id=? AND connection_mode='APP'
                    """, (rs, row) -> new RollbackTarget(rs.getLong(1), rs.getLong(2)), id, workspace)
                    .stream().findFirst().orElseThrow(GitHubAppConnections::conflict);
        });
        if (target == null) throw conflict();
        long installation = target.installationId();
        long remote = target.repositoryId();
        long generation = GitHubAppWebhookLifecycle.generation(jdbc, installation);
        boolean permanent = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM github_app_lifecycle_evidence
                    WHERE installation_id=? AND repository_id=0 AND removed
                )
                """, Boolean.class, installation));
        boolean providerAbsent = !permanent && lifecycleAccess != null
                && lifecycleAccess.verifyRepositoryAbsent(installation, remote,
                        System.nanoTime() + 3_000_000_000L);
        tx.executeWithoutResult(status -> {
            GitHubWebhookService.limitLocks(jdbc);
            var evidence = GitHubAppWebhookLifecycle.lockInstallation(jdbc, installation);
            oauth.authorize(actor, workspace);
            boolean permanentNow = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM github_app_lifecycle_evidence
                        WHERE installation_id=? AND repository_id=0 AND removed
                    )
                    """, Boolean.class, installation));
            boolean verifiedRemoval = permanentNow
                    || (providerAbsent && evidence.generation() == generation);
            boolean pending = !verifiedRemoval;
            var ids = jdbc.queryForList("""
                    UPDATE repositories SET connection_mode='MANUAL', app_access=null,
                        removal_pending=?, removal_installation_id=?, removal_repository_id=?,
                        installation_id=null,
                        binding_revision=binding_revision+1, draft_enabled=false, opt_in_revision=opt_in_revision+1,
                        manual_ping_required=true, webhook_secret_ciphertext=?, webhook_secret_key_version=?,
                        delivery_mode_started_at=clock_timestamp(), updated_at=now()
                    WHERE id=? AND workspace_id=? AND connection_mode='APP' AND installation_id=?
                      AND remote_repo_id=?
                    RETURNING id
                    """, UUID.class, pending, pending ? installation : null, pending ? remote : null,
                    encrypted, cipher.keyVersion(), id, workspace, installation, Long.toString(remote));
            if (ids.size() != 1) throw conflict();
            invalidateGrants(id);
        });
        readBindings.evict(workspace, id);
        audit("rollback", actor, workspace, id);
        return new Manual(id, callback, secret);
    }

    private void invalidateGrants(UUID id) {
        jdbc.update("DELETE FROM github_app_flows WHERE repository_id=?", id);
    }

    private void audit(String action, UUID actor, UUID workspace, UUID repository) {
        metrics.counter("gitci.github.app.connections", "action", action).increment();
        log.info("AUDIT gitci.app action={} actorId={} workspaceId={} repositoryId={} correlationId={}",
                action, actor, workspace, repository, MDC.get("correlationId"));
    }

    private static Failure conflict() { return new Failure(409, "GITHUB_CONNECTION_CONFLICT", 0); }
}
