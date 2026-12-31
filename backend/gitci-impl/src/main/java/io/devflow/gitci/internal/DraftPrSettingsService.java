package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class DraftPrSettingsService {
    private static final Logger log = LoggerFactory.getLogger(DraftPrSettingsService.class);

    private final JdbcTemplate jdbc;
    private final AuthApi auth;
    private final WorkspaceWriteFence fence;
    private final TransactionTemplate tx;
    private final MeterRegistry metrics;
    private final GitCiReadRateLimiter actorQuota = new GitCiReadRateLimiter(30, 60);
    private final boolean enabled;

    DraftPrSettingsService(JdbcTemplate jdbc, AuthApi auth, GitHubAppOAuthConfig app, WorkspaceWriteFence fence,
            PlatformTransactionManager transactions, MeterRegistry metrics,
            @Value("${devflow.gitci.draft-pr.enabled:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.auth = auth;
        this.fence = fence;
        this.tx = new TransactionTemplate(transactions);
        this.metrics = metrics;
        this.enabled = enabled && app.enabled;
    }

    record Settings(boolean enabled, boolean available, long optInRevision) {}

    record Binding(UUID boardId, String name, String remoteId, Long installationId, String mode, String access,
                   long bindingRevision, boolean optedIn, long optInRevision) {
        boolean app() {
            return "APP".equals(mode);
        }

        boolean active() {
            return app() && "ACTIVE".equals(access);
        }
    }

    private record Change(Settings settings, boolean changed) {}

    Settings get(UUID actor, UUID workspace, UUID repository) {
        actorQuota.check(actor);
        return tx.execute(status -> {
            requireManager(actor, workspace);
            return settings(requireApp(workspace, repository));
        });
    }

    Settings update(UUID actor, UUID workspace, UUID repository, boolean optIn) {
        actorQuota.check(actor);
        Change change = tx.execute(status -> {
            requireManager(actor, workspace);
            Binding binding = requireApp(workspace, repository);
            if (optIn && !available(binding)) throw GitCiReadException.draftDisabled();
            if (binding.optedIn() == optIn) return new Change(settings(binding), false);
            int updated = jdbc.update("""
                    UPDATE repositories SET draft_enabled=?,opt_in_revision=opt_in_revision+1,updated_at=now()
                    WHERE id=? AND workspace_id=?
                    """, optIn, repository, workspace);
            if (updated != 1) throw GitCiReadException.draftStale();
            return new Change(settings(requireApp(workspace, repository)), true);
        });
        if (change.changed()) {
            metrics.counter("gitci.draft_pr.opt_in", "enabled", Boolean.toString(optIn)).increment();
            log.info("AUDIT gitci.draft_pr enabled={} actorId={} workspaceId={} repositoryId={} revision={} correlationId={}",
                    optIn, actor, workspace, repository, change.settings().optInRevision(), MDC.get("correlationId"));
        }
        return change.settings();
    }

    boolean enabled() {
        return enabled;
    }

    /** The caller must hold the workspace write fence in the current transaction. */
    Binding lockBinding(UUID workspace, UUID repository) {
        return jdbc.query("""
                SELECT board_id,name,remote_repo_id,installation_id,connection_mode,app_access,binding_revision,
                    draft_enabled,opt_in_revision
                FROM repositories WHERE workspace_id=? AND id=? AND provider='GITHUB' FOR UPDATE
                """, (rs, index) -> new Binding(rs.getObject("board_id", UUID.class), rs.getString("name"),
                rs.getString("remote_repo_id"), rs.getObject("installation_id", Long.class),
                rs.getString("connection_mode"), rs.getString("app_access"), rs.getLong("binding_revision"),
                rs.getBoolean("draft_enabled"), rs.getLong("opt_in_revision")), workspace, repository)
                .stream().findFirst().orElseThrow(GitCiReadException::repositoryNotFound);
    }

    private Binding requireApp(UUID workspace, UUID repository) {
        Binding binding = lockBinding(workspace, repository);
        if (!binding.app()) throw GitCiReadException.draftDisabled();
        return binding;
    }

    private boolean available(Binding binding) {
        return enabled && binding.active();
    }

    private Settings settings(Binding binding) {
        return new Settings(binding.optedIn(), available(binding), binding.optInRevision());
    }

    private void requireManager(UUID actor, UUID workspace) {
        auth.currentActiveBrowserFamily(actor).orElseThrow(GitCiReadException::draftAccessDenied);
        try {
            fence.require(workspace);
        } catch (WorkspaceWriteDeniedException denied) {
            throw GitCiReadException.workspaceNotFound();
        }
        if (!auth.lockWorkspaceMembership(actor, workspace)) {
            throw GitCiReadException.draftAccessDenied();
        }
        if (auth.findWorkspacesForUser(actor).stream().noneMatch(member -> workspace.equals(member.id())
                && ("OWNER".equals(member.role()) || "ADMIN".equals(member.role())))) {
            throw GitCiReadException.draftAccessDenied();
        }
    }
}
