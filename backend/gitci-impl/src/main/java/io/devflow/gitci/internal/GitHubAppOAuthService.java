package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubAppOAuthConfig.hash;
import static io.devflow.gitci.internal.GitHubAppOAuthConfig.random;

import io.devflow.auth.api.AuthApi;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class GitHubAppOAuthService {
    private final GitHubAppOAuthConfig config;
    private final GitHubAppOAuthClient provider;
    private final JdbcTemplate jdbc;
    private final AuthApi auth;
    private final WorkspaceWriteFence fence;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final GitCiReadRateLimiter workspaceLimit = new GitCiReadRateLimiter(60, 60);
    private final DraftPrGrantEligibility draftGrant;

    GitHubAppOAuthService(GitHubAppOAuthConfig config, GitHubAppOAuthClient provider, JdbcTemplate jdbc,
                          AuthApi auth, WorkspaceWriteFence fence, PlatformTransactionManager manager, Clock clock) {
        this(config, provider, jdbc, auth, fence, manager, clock, null);
    }

    @Autowired
    GitHubAppOAuthService(GitHubAppOAuthConfig config, GitHubAppOAuthClient provider, JdbcTemplate jdbc,
                          AuthApi auth, WorkspaceWriteFence fence, PlatformTransactionManager manager, Clock clock,
                          DraftPrGrantEligibility draftGrant) {
        this.config = config;
        this.provider = provider;
        this.jdbc = jdbc;
        this.auth = auth;
        this.fence = fence;
        this.tx = new TransactionTemplate(manager);
        this.clock = clock;
        this.draftGrant = draftGrant;
    }

    static final class Failure extends RuntimeException {
        final int status;
        final String code;
        final int retry;
        Failure(int status, String code, int retry) {
            super(code, null, false, false);
            this.status = status;
            this.code = code;
            this.retry = retry;
        }
        static Failure invalid() { return new Failure(400, "GITHUB_APP_RESTART_REQUIRED", 0); }
        static Failure denied() { return new Failure(403, "GITHUB_APP_ACCESS_DENIED", 0); }
    }

    record Next(UUID workspaceId, String url, String grant) {
        @Override public String toString() { return "GitHub App continuation"; }
    }

    record ResumeResult(UUID workspaceId, String url, String grant, int grantMaxAge) {
        @Override public String toString() { return "GitHub App continuation"; }
    }

    private record Scope(UUID id, UUID workspace, UUID actor, String intent, String browserHash, Instant expires,
                         UUID taskId, UUID repositoryId) {
        String context(String purpose) {
            String value = purpose + ":" + id + ":" + workspace + ":" + actor + ":" + intent + ":" + browserHash;
            return taskId == null && repositoryId == null ? value : value + ":" + taskId + ":" + repositoryId;
        }
    }

    private record Pending(Scope scope, String family, String verifier, String code, UUID pipelineId) {
        @Override public String toString() { return "GitHub App authorization"; }
    }

    Next start(UUID actor, UUID workspace, String browser, boolean existing) {
        return tx.execute(status -> {
            UUID family = authorize(actor, workspace);
            return issue(actor, workspace, family.toString(), hash(browser), existing, clock.instant().plusSeconds(600));
        });
    }

    Next startDraft(UUID actor, UUID taskId, UUID pipelineId, String browser) {
        if (taskId == null || pipelineId == null) {
            throw GitCiReadException.validationFailed("A task and pipeline are required.");
        }
        if (draftGrant == null) throw new IllegalStateException("Draft grant unavailable");
        return tx.execute(status -> {
            DraftPrGrantEligibility.Resolution target = draftGrant.require(actor, taskId, pipelineId);
            workspaceLimit.check(target.workspaceId());
            Instant now = clock.instant();
            Instant expires = now.plusSeconds(900);
            String state = random();
            String verifier = random();
            String browserHash = hash(browser);
            Scope scope = new Scope(UUID.randomUUID(), target.workspaceId(), actor, "DRAFT", browserHash, expires,
                    taskId, target.repositoryId());
            if (!now.isBefore(expires)) throw Failure.invalid();
            jdbc.update("""
                    INSERT INTO github_app_flows(id,workspace_id,actor_id,task_id,repository_id,intent,state_hash,
                        browser_hash,verifier_envelope,created_at,expires_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                    """, scope.id(), scope.workspace(), actor, taskId, target.repositoryId(), "DRAFT", hash(state),
                    browserHash, config.seal(scope.context("start"),
                            target.family() + ":" + verifier + ":" + pipelineId),
                    Timestamp.from(now), Timestamp.from(expires));
            return new Next(target.workspaceId(), authorizeUrl(state, verifier), null);
        });
    }

    private Next issue(UUID actor, UUID workspace, String family, String browserHash, boolean existing, Instant expires) {
        String state = random();
        String verifier = random();
        Scope scope = new Scope(UUID.randomUUID(), workspace, actor, existing ? "INSTALL" : "SETUP", browserHash,
                expires, null, null);
        Instant now = clock.instant();
        if (!now.isBefore(expires)) throw Failure.invalid();
        jdbc.update("""
                INSERT INTO github_app_flows(id, workspace_id, actor_id, intent, state_hash, browser_hash,
                    verifier_envelope, created_at, expires_at) VALUES (?,?,?,?,?,?,?,?,?)
                """, scope.id(), workspace, actor, scope.intent(), hash(state), browserHash,
                config.seal(scope.context("start"), family + ":" + verifier), Timestamp.from(now),
                Timestamp.from(expires));
        String url = existing ? authorizeUrl(state, verifier)
                : "https://github.com/apps/" + config.slug + "/installations/new?state=" + state;
        return new Next(workspace, url, null);
    }

    private String authorizeUrl(String state, String verifier) {
        return "https://github.com/login/oauth/authorize?client_id=" + config.clientId
                + "&redirect_uri=" + GitHubAppOAuthClient.encode(config.callback())
                + "&code_challenge_method=S256&code_challenge=" + GitHubAppOAuthConfig.challenge(verifier)
                + "&state=" + state;
    }

    String accept(String state, String browser, boolean setup, String code, boolean cancelled) {
        return tx.execute(status -> {
            Scope scope = find(true, state, browser);
            boolean validIntent = setup ? "SETUP".equals(scope.intent())
                    : "INSTALL".equals(scope.intent()) || "DRAFT".equals(scope.intent());
            if (!validIntent) throw Failure.invalid();
            fence.require(scope.workspace());
            byte[] envelope = lock(scope, true, hash(state));
            if (cancelled) {
                delete(scope);
                return null;
            }
            String value = config.open(scope.context("start"), envelope);
            String handoff = random();
            jdbc.update("""
                    UPDATE github_app_flows SET consumed_at=?, continuation_hash=?, verifier_envelope=?
                    WHERE id=?
                    """, Timestamp.from(clock.instant()), hash(handoff),
                    config.seal(scope.context("return"), value + ":" + code), scope.id());
            return handoff;
        });
    }

    Next resume(UUID actor, String browser, String handoff) {
        ResumeResult result = resumeWithTtl(actor, browser, handoff);
        return new Next(result.workspaceId(), result.url(), result.grant());
    }

    ResumeResult resumeWithTtl(UUID actor, String browser, String handoff) {
        Pending pending = tx.execute(status -> claim(actor, browser, handoff));
        Scope scope = pending.scope();
        if ("SETUP".equals(scope.intent())) {
            return tx.execute(status -> {
                requireSameFamily(actor, pending);
                Next next = issue(actor, scope.workspace(), pending.family(), scope.browserHash(), true,
                        scope.expires());
                return new ResumeResult(next.workspaceId(), next.url(), null, 0);
            });
        }
        String token = provider.exchange(pending.code(), pending.verifier());
        if ("DRAFT".equals(scope.intent())) {
            String grant = tx.execute(status -> finishDraft(actor, pending, token));
            return new ResumeResult(scope.workspace(), null, grant, 900);
        }
        String grant = tx.execute(status -> finishInstall(actor, pending, token));
        return new ResumeResult(scope.workspace(), null, grant, 600);
    }

    private Pending claim(UUID actor, String browser, String handoff) {
        Scope scope = find(false, handoff, browser);
        if (!scope.actor().equals(actor)) throw Failure.denied();
        String keyHash = hash(handoff);
        if ("DRAFT".equals(scope.intent())) return claimDraft(scope, actor, keyHash);
        UUID family = authorize(actor, scope.workspace());
        byte[] envelope = lock(scope, false, keyHash);
        String[] parts = config.open(scope.context("return"), envelope).split(":", 3);
        if (parts.length != 3) throw Failure.invalid();
        if (!family.toString().equals(parts[0])) throw Failure.denied();
        if ("SETUP".equals(scope.intent())) {
            delete(scope);
        } else {
            jdbc.update("UPDATE github_app_flows SET continuation_hash=null,verifier_envelope=null WHERE id=?",
                    scope.id());
        }
        return new Pending(scope, parts[0], parts[1], parts[2], null);
    }

    private Pending claimDraft(Scope scope, UUID actor, String keyHash) {
        if (draftGrant == null) throw new IllegalStateException("Draft grant unavailable");
        if (scope.taskId() == null || scope.repositoryId() == null
                || !clock.instant().isBefore(scope.expires())) {
            throw Failure.invalid();
        }
        byte[] envelope = unlockedContinuation(scope, keyHash);
        String value;
        try {
            value = config.open(scope.context("return"), envelope);
        } catch (IllegalStateException invalid) {
            throw Failure.invalid();
        }
        String[] parts = value.split(":", 4);
        if (parts.length != 4 || !opaque(parts[1], 43)
                || !parts[3].matches("[a-zA-Z0-9._~-]{1,512}")) {
            throw Failure.invalid();
        }
        UUID storedFamily;
        UUID pipeline;
        try {
            storedFamily = UUID.fromString(parts[0]);
            pipeline = UUID.fromString(parts[2]);
        } catch (IllegalArgumentException invalid) {
            throw Failure.invalid();
        }
        DraftPrGrantEligibility.Resolution target = draftGrant.require(actor, scope.taskId(), pipeline);
        if (!scope.workspace().equals(target.workspaceId())
                || !scope.repositoryId().equals(target.repositoryId())) {
            throw Failure.invalid();
        }
        if (!target.family().equals(storedFamily)) throw Failure.denied();
        byte[] locked = lock(scope, false, keyHash);
        if (!Arrays.equals(envelope, locked)) throw Failure.invalid();
        int changed = jdbc.update("""
                UPDATE github_app_flows SET continuation_hash=null,verifier_envelope=null
                WHERE id=? AND consumed_at IS NOT NULL AND continuation_hash=? AND token_envelope IS NULL
                """, scope.id(), keyHash);
        if (changed != 1) throw Failure.invalid();
        return new Pending(scope, storedFamily.toString(), parts[1], parts[3], pipeline);
    }

    private byte[] unlockedContinuation(Scope scope, String keyHash) {
        var rows = jdbc.query("""
                SELECT verifier_envelope FROM github_app_flows
                WHERE id=? AND intent='DRAFT' AND browser_hash=? AND consumed_at IS NOT NULL
                    AND token_envelope IS NULL AND continuation_hash=?
                """, (rs, index) -> rs.getBytes(1), scope.id(), scope.browserHash(), keyHash);
        if (rows.size() != 1 || rows.getFirst() == null) throw Failure.invalid();
        return rows.getFirst();
    }

    private String finishDraft(UUID actor, Pending pending, String token) {
        if (draftGrant == null) throw new IllegalStateException("Draft grant unavailable");
        Scope scope = pending.scope();
        DraftPrGrantEligibility.Resolution target = draftGrant.require(actor, scope.taskId(),
                pending.pipelineId());
        if (!scope.workspace().equals(target.workspaceId())
                || !scope.repositoryId().equals(target.repositoryId())) {
            throw Failure.invalid();
        }
        if (!target.family().toString().equals(pending.family())) throw Failure.denied();
        Instant now = clock.instant();
        if (!now.isBefore(scope.expires())) throw Failure.invalid();
        String grant = random();
        byte[] sealed = config.seal(DraftPrAdmission.grantContext(scope.id(), scope.workspace(), actor,
                scope.taskId(), scope.repositoryId(), scope.browserHash()), pending.family() + ":" + token);
        int changed = jdbc.update("""
                UPDATE github_app_flows SET token_envelope=?, continuation_hash=?
                WHERE id=? AND intent='DRAFT' AND workspace_id=? AND actor_id=? AND task_id=?
                    AND repository_id=? AND browser_hash=? AND consumed_at IS NOT NULL
                    AND continuation_hash IS NULL AND token_envelope IS NULL AND expires_at>?
                """, sealed, hash(grant), scope.id(), scope.workspace(), actor, scope.taskId(),
                scope.repositoryId(), scope.browserHash(), Timestamp.from(now));
        if (changed != 1) throw Failure.invalid();
        return grant;
    }

    private String finishInstall(UUID actor, Pending pending, String token) {
        Scope scope = pending.scope();
        requireSameFamily(actor, pending);
        String grant = random();
        byte[] sealed = config.seal(scope.context("grant"), pending.family() + ":" + token);
        int changed = jdbc.update("""
                UPDATE github_app_flows SET token_envelope=?,continuation_hash=?
                WHERE id=? AND consumed_at IS NOT NULL AND continuation_hash IS NULL
                    AND token_envelope IS NULL AND expires_at>?
                """, sealed, hash(grant), scope.id(), Timestamp.from(clock.instant()));
        if (changed != 1) throw Failure.invalid();
        return grant;
    }

    private void requireSameFamily(UUID actor, Pending pending) {
        if (!authorize(actor, pending.scope().workspace()).toString().equals(pending.family())) {
            throw Failure.denied();
        }
        if (!clock.instant().isBefore(pending.scope().expires())) throw Failure.invalid();
    }

    record Access(UUID actor, UUID workspace, String browser, String grant) {
        @Override public String toString() { return "GitHub App access"; }
    }

    void cancel(Access access) {
        tx.executeWithoutResult(status -> credential(access, true));
    }

    String credential(Access access, boolean consume) {
        UUID family = authorize(access.actor, access.workspace);
        String browser = hash(access.browser);
        var values = jdbc.query("""
                SELECT id,expires_at,token_envelope FROM github_app_flows
                WHERE intent='INSTALL' AND consumed_at IS NOT NULL AND token_envelope IS NOT NULL
                    AND workspace_id=? AND actor_id=? AND browser_hash=? AND continuation_hash=?
                FOR UPDATE
                """, (rs, i) -> {
            Scope scope = new Scope(rs.getObject(1, UUID.class), access.workspace, access.actor, "INSTALL",
                    browser, rs.getTimestamp(2).toInstant(), null, null);
            if (!clock.instant().isBefore(scope.expires())) throw Failure.invalid();
            String[] fields = config.open(scope.context("grant"), rs.getBytes(3)).split(":", 2);
            if (!family.toString().equals(fields[0])) throw Failure.denied();
            return fields[1];
        }, access.workspace, access.actor, browser, hash(access.grant));
        if (values.size() != 1) throw Failure.invalid();
        if (consume) {
            jdbc.update("DELETE FROM github_app_flows WHERE continuation_hash=?", hash(access.grant));
        }
        return values.getFirst();
    }

    UUID authorize(UUID actor, UUID workspace) {
        workspaceLimit.check(workspace);
        UUID family = auth.currentActiveBrowserFamily(actor).orElseThrow(Failure::denied);
        fence.require(workspace);
        if (!auth.lockWorkspaceMembership(actor, workspace)) throw Failure.denied();
        if (auth.findWorkspacesForUser(actor).stream().noneMatch(ws -> workspace.equals(ws.id())
                && ("OWNER".equals(ws.role()) || "ADMIN".equals(ws.role())))) throw Failure.denied();
        return family;
    }

    private Scope find(boolean initial, String key, String browser) {
        String column = initial ? "state_hash" : "continuation_hash";
        List<Scope> rows = jdbc.query("""
                SELECT id,workspace_id,actor_id,intent,browser_hash,expires_at,task_id,repository_id
                FROM github_app_flows
                WHERE intent IN ('SETUP','INSTALL','DRAFT') AND browser_hash=? AND token_envelope IS NULL AND
                """ + column + "=?", (rs, i) -> new Scope(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(),
                rs.getObject(7, UUID.class), rs.getObject(8, UUID.class)),
                hash(browser), hash(key));
        if (rows.size() != 1) throw Failure.invalid();
        return rows.getFirst();
    }

    private byte[] lock(Scope scope, boolean initial, String keyHash) {
        String condition = initial ? "consumed_at IS NULL AND state_hash=?"
                : "consumed_at IS NOT NULL AND continuation_hash=?";
        var rows = jdbc.query("SELECT verifier_envelope FROM github_app_flows WHERE id=? AND token_envelope IS NULL AND "
                + condition + " FOR UPDATE", (rs, i) -> rs.getBytes(1), scope.id, keyHash);
        if (rows.size() != 1 || rows.getFirst() == null || !clock.instant().isBefore(scope.expires())) {
            throw Failure.invalid();
        }
        return rows.getFirst();
    }

    private static boolean opaque(String value, int length) {
        return value != null && value.length() == length && value.matches("[a-zA-Z0-9_-]+");
    }

    private void delete(Scope scope) {
        jdbc.update("DELETE FROM github_app_flows WHERE id=?", scope.id);
    }
}
