package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubAppTransport.Failure.BINDING_CHANGED;
import static io.devflow.gitci.internal.GitHubAppTransport.Failure.REJECTED;
import static io.devflow.gitci.internal.GitHubAppTransport.Failure.TRANSIENT;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.devflow.gitci.internal.GitHubAppInstallationTokens.CacheKey;
import io.devflow.gitci.internal.GitHubAppInstallationTokens.Scope;
import io.devflow.gitci.internal.GitHubAppTransport.Exchange;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.devflow.gitci.internal.GitHubPullRequestAppProperties.Binding;
import jakarta.annotation.PreDestroy;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** Resolves a workspace's current binding, without holding a database transaction over provider I/O. */
@Component
class GitHubReadBindings {
    private final JdbcTemplate jdbc;
    private final GitHubAppInstallationTokens tokens;
    private final boolean dynamicSigningEnabled;
    private final Exchange exchange;
    private final GitHubAppTransport transport;

    @Autowired
    GitHubReadBindings(JdbcTemplate jdbc, GitHubPullRequestAppProperties signing, GitHubAppOAuthConfig app,
                       ObjectMapper json, @Value("${devflow.gitci.github-app.app-id:0}") long appId) {
        this(jdbc, GitHubAppInstallationTokens.configured(signing, json),
                app.enabled && signing.isEnabled() && Long.toString(appId).equals(signing.getAppId()),
                new GitHubAppTransport(json));
    }

    private GitHubReadBindings(JdbcTemplate jdbc, GitHubAppInstallationTokens tokens, boolean dynamicSigningEnabled,
                               GitHubAppTransport transport) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.dynamicSigningEnabled = dynamicSigningEnabled;
        this.exchange = transport::exchange;
        this.transport = transport;
    }

    GitHubReadBindings(JdbcTemplate jdbc, GitHubAppInstallationTokens tokens, boolean dynamicSigningEnabled,
                       Exchange exchange) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.dynamicSigningEnabled = dynamicSigningEnabled;
        this.exchange = exchange;
        this.transport = null;
    }

    GitHubAppInstallationTokens tokens() {
        return tokens;
    }

    Exchange exchange() {
        return exchange;
    }

    Connection resolve(UUID workspace, UUID repository, String remote, String url, long revision) {
        Connection current = lookup(workspace, repository);
        if (current == null || current.revision() != revision
                || !Objects.equals(current.remote(), remote) || !Objects.equals(current.url(), url)) {
            tokens.evictRevision(workspace, repository, revision);
            throw new ProviderFailure(BINDING_CHANGED);
        }
        return current;
    }

    void requireCurrent(Connection observed) {
        if (!observed.equals(lookup(observed.workspace(), observed.repository()))) {
            tokens.evictRevision(observed.workspace(), observed.repository(), observed.revision());
            throw new ProviderFailure(BINDING_CHANGED);
        }
    }

    CacheKey appKey(Connection current, Scope scope) {
        if (!dynamicSigningEnabled || !"ACTIVE".equals(current.access())
                || current.installation() == null || current.installation() <= 0
                || current.revision() <= 0 || current.remote() == null
                || !current.remote().matches("[1-9][0-9]{0,18}")) {
            throw new ProviderFailure(REJECTED);
        }
        try {
            return new CacheKey(current.workspace(), current.repository(), current.revision(),
                    new Binding(Long.parseLong(current.remote()), current.installation()), scope);
        } catch (NumberFormatException ex) {
            throw new ProviderFailure(REJECTED);
        }
    }

    private Connection lookup(UUID workspace, UUID repository) {
        try {
            return jdbc.query("""
                    SELECT remote_repo_id, repository_url, connection_mode, app_access, installation_id, binding_revision
                    FROM repositories WHERE id=? AND workspace_id=? AND provider='GITHUB'
                    """, (row, index) -> new Connection(workspace, repository, row.getString("remote_repo_id"),
                    row.getString("repository_url"), row.getString("connection_mode"), row.getString("app_access"),
                    row.getObject("installation_id", Long.class), row.getLong("binding_revision")), repository, workspace)
                    .stream().findFirst().orElse(null);
        } catch (DataAccessException ex) {
            throw new ProviderFailure(TRANSIENT);
        }
    }

    void evict(UUID workspace, UUID repository) {
        tokens.evict(workspace, repository);
    }

    @TransactionalEventListener
    void clear(WorkspaceDeletedEvent event) {
        tokens.evictWorkspace(event.workspaceId());
    }

    @TransactionalEventListener
    void clear(WorkspaceErasureRequestedEvent event) {
        tokens.evictWorkspace(event.workspaceId());
    }

    @Scheduled(fixedDelay = 300_000)
    void clearExpiredTokens() {
        tokens.clearExpired();
    }

    @PreDestroy
    void close() {
        if (transport != null) transport.close();
    }

    record Connection(UUID workspace, UUID repository, String remote, String url, String mode, String access,
                      Long installation, long revision) {
        boolean manual() {
            return "MANUAL".equals(mode);
        }
    }
}
