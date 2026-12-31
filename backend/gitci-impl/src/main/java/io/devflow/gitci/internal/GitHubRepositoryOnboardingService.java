package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.api.CreatedGitHubRepositoryResponse;
import io.devflow.gitci.api.GitHubRepositoryConnectionListResponse;
import io.devflow.gitci.api.GitHubRepositoryConnectionResponse;
import io.devflow.gitci.api.RegisterGitHubRepositoryRequest;
import io.devflow.gitci.api.RotatedGitHubRepositorySecretResponse;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Self-serve GitHub repository connections. Every manager action is authenticated, rate limited, and
 * scoped to a workspace where the caller is OWNER or ADMIN; Board ownership is proved through the
 * read-only {@link BoardApi}. Secrets are only ever returned from create/rotate and never logged.
 */
@Service
class GitHubRepositoryOnboardingService {
    private static final Logger log = LoggerFactory.getLogger(GitHubRepositoryOnboardingService.class);
    private static final Set<String> MANAGER_ROLES = Set.of("OWNER", "ADMIN");
    private static final Pattern REPOSITORY = Pattern.compile(
            "^([A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?)/([A-Za-z0-9._-]{1,100})$");
    private static final int MAX_REPOSITORY_LENGTH = 140;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate writeTx;
    private final AuthApi authApi;
    private final BoardApi boardApi;
    private final GitCiReadRateLimiter rateLimiter;
    private final RepositorySecretCipher cipher;
    private final RepositoryOnboardingProperties properties;
    private final MeterRegistry metrics;
    private final WorkspaceWriteFence writeFence;

    GitHubRepositoryOnboardingService(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            AuthApi authApi,
            BoardApi boardApi,
            GitCiReadRateLimiter rateLimiter,
            RepositorySecretCipher cipher,
            RepositoryOnboardingProperties properties,
            MeterRegistry metrics) {
        this(jdbc, txManager, authApi, boardApi, rateLimiter, cipher, properties, metrics,
                WorkspaceWriteFence.legacyBackwardCompatible());
    }

    @Autowired
    GitHubRepositoryOnboardingService(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            AuthApi authApi,
            BoardApi boardApi,
            GitCiReadRateLimiter rateLimiter,
            RepositorySecretCipher cipher,
            RepositoryOnboardingProperties properties,
            MeterRegistry metrics,
            WorkspaceWriteFence writeFence) {
        this.jdbc = jdbc;
        this.writeTx = new TransactionTemplate(txManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.writeTx.setTimeout(6);
        this.authApi = authApi;
        this.boardApi = boardApi;
        this.rateLimiter = rateLimiter;
        this.cipher = cipher;
        this.properties = properties;
        this.metrics = metrics;
        this.writeFence = writeFence;
    }

    GitHubRepositoryConnectionListResponse list(UUID workspaceId) {
        String outcome = "success";
        String previousMdcUser = MDC.get("userId");
        try {
            requireWorkspaceManager(workspaceId);
            String base = properties.validatedBaseUrl();
            List<GitHubRepositoryConnectionResponse> rows = jdbc.query("""
                            SELECT r.id, r.workspace_id, r.board_id, r.name, r.repository_url,
                                   r.remote_repo_id, r.webhook_secret_ciphertext IS NOT NULL AS managed,
                                   r.previous_secret_valid_until, r.connection_mode, r.app_access,
                                   r.removal_pending, r.draft_enabled, r.manual_ping_required,
                                   (SELECT max(a.occurred_at) FROM github_webhook_delivery_attempts a
                                     WHERE a.repository_id = r.id
                                       AND a.occurred_at > r.delivery_mode_started_at) AS last_delivery_at,
                                   (SELECT count(*) FROM github_webhook_delivery_attempts a
                                     WHERE a.repository_id = r.id AND a.outcome = 'FAILED'
                                       AND a.occurred_at > r.delivery_mode_started_at
                                       AND a.occurred_at > CURRENT_TIMESTAMP - INTERVAL '24 hours') AS failures
                            FROM repositories r
                            WHERE r.workspace_id = ? AND r.provider = 'GITHUB'
                            ORDER BY r.created_at ASC, r.id ASC
                            """,
                    (rs, n) -> toResponse(rs, base), workspaceId);
            return new GitHubRepositoryConnectionListResponse(rows);
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } catch (DataAccessException ex) {
            outcome = "unavailable";
            throw GitCiReadException.unavailable();
        } finally {
            record("list", outcome);
            restoreMdc(previousMdcUser);
        }
    }

    CreatedGitHubRepositoryResponse register(UUID workspaceId, RegisterGitHubRepositoryRequest request) {
        String outcome = "success";
        String previousMdcUser = MDC.get("userId");
        try {
            requireWorkspaceManager(workspaceId);
            if (request == null || request.repository() == null || request.boardId() == null) {
                throw GitCiReadException.validationFailed("repository and boardId are required.");
            }
            String repository = normalizeRepository(request.repository());
            requireBoardInWorkspace(request.boardId(), workspaceId);
            String base = properties.validatedBaseUrl();
            if (base == null) {
                throw GitCiReadException.callbackUnavailable();
            }
            if (!cipher.available()) {
                throw GitCiReadException.secretStorageUnavailable();
            }

            UUID id = UUID.randomUUID();
            String secret = RepositorySecretCipher.generateSecret();
            String ciphertext = cipher.encrypt(id, secret);
            String callbackUrl = callbackUrl(base, id);
            try {
                writeTx.executeWithoutResult(status -> {
                    writeFence.require(workspaceId);
                    Integer existing = jdbc.queryForObject("SELECT count(*) FROM repositories "
                            + "WHERE provider = 'GITHUB' AND lower(name) = lower(?)", Integer.class, repository);
                    if (existing != null && existing > 0) {
                        throw GitCiReadException.repositoryAlreadyConnected();
                    }
                    jdbc.update("""
                                    INSERT INTO repositories
                                        (id, workspace_id, board_id, provider, remote_repo_id, name, repository_url,
                                         webhook_secret_ref, webhook_secret_ciphertext, webhook_secret_key_version)
                                    VALUES (?, ?, ?, 'GITHUB', NULL, ?, ?, NULL, ?, ?)
                                    """,
                            id, workspaceId, request.boardId(), repository,
                            "https://github.com/" + repository, ciphertext, cipher.keyVersion());
                });
            } catch (DuplicateKeyException ex) {
                throw GitCiReadException.repositoryAlreadyConnected();
            } catch (DataAccessException ex) {
                throw GitCiReadException.unavailable();
            }
            GitHubRepositoryConnectionResponse response = new GitHubRepositoryConnectionResponse(
                    id, workspaceId, request.boardId(), repository, "https://github.com/" + repository,
                    callbackUrl, "PENDING", false, true, null, 0L, null, "MANUAL", null, false, false);
            log.info("AUDIT gitci.repository.register workspaceId={} repositoryId={} boardId={}",
                    workspaceId, id, request.boardId());
            return new CreatedGitHubRepositoryResponse(response, secret);
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            record("register", outcome);
            restoreMdc(previousMdcUser);
        }
    }

    RotatedGitHubRepositorySecretResponse rotate(UUID workspaceId, UUID repositoryId) {
        String outcome = "success";
        String previousMdcUser = MDC.get("userId");
        try {
            requireWorkspaceManager(workspaceId);
            if (repositoryId == null) throw GitCiReadException.repositoryNotFound();
            if (!cipher.available()) throw GitCiReadException.secretStorageUnavailable();
            String base = properties.validatedBaseUrl();

            Rotated result = writeTx.execute(status -> {
                writeFence.require(workspaceId);
                List<ManagedRow> rows = jdbc.query("""
                                SELECT id, board_id, name, repository_url, remote_repo_id,
                                       webhook_secret_ciphertext, previous_secret_valid_until, manual_ping_required, removal_pending
                                FROM repositories
                                WHERE id = ? AND workspace_id = ? AND provider = 'GITHUB'
                                FOR UPDATE
                                """,
                        (rs, n) -> new ManagedRow(
                                rs.getObject(1, UUID.class),
                                rs.getObject(2, UUID.class),
                                rs.getString(3),
                                rs.getString(4),
                                rs.getString(5),
                                rs.getString(6),
                                toInstant(rs.getTimestamp(7)), rs.getBoolean(8), rs.getBoolean(9)),
                        repositoryId, workspaceId);
                if (rows.isEmpty()) throw GitCiReadException.repositoryNotFound();
                ManagedRow row = rows.get(0);
                if (row.ciphertext() == null) throw GitCiReadException.repositorySecretNotManaged();

                String secret = RepositorySecretCipher.generateSecret();
                String ciphertext = cipher.encrypt(row.id(), secret);
                Instant validUntil = Instant.now().plus(
                        Math.max(1, properties.getPreviousSecretOverlapHours()), ChronoUnit.HOURS);
                jdbc.update("""
                                UPDATE repositories
                                SET previous_webhook_secret_ciphertext = webhook_secret_ciphertext,
                                    previous_secret_valid_until = ?,
                                    webhook_secret_ciphertext = ?,
                                    webhook_secret_key_version = ?,
                                    updated_at = CURRENT_TIMESTAMP
                                WHERE id = ? AND workspace_id = ?
                                """,
                        Timestamp.from(validUntil), ciphertext, cipher.keyVersion(), row.id(), workspaceId);
                GitHubRepositoryConnectionResponse response = new GitHubRepositoryConnectionResponse(
                        row.id(), workspaceId, row.boardId(), row.name(), row.repositoryUrl(),
                        base == null ? null : callbackUrl(base, row.id()),
                        status(row.pingRequired() ? null : row.remoteId(), 0L, true),
                        row.remoteId() != null && !row.pingRequired(), true,
                        null, 0L, validUntil, "MANUAL", null, row.removalPending(), false);
                log.info("AUDIT gitci.repository.rotate workspaceId={} repositoryId={}", workspaceId, row.id());
                return new Rotated(response, secret, validUntil);
            });
            return new RotatedGitHubRepositorySecretResponse(result.response(), result.secret(), result.validUntil());
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } catch (DataAccessException ex) {
            outcome = "unavailable";
            throw GitCiReadException.unavailable();
        } finally {
            record("rotate", outcome);
            restoreMdc(previousMdcUser);
        }
    }

    private UUID requireWorkspaceManager(UUID workspaceId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthenticatedActor actor)) {
            throw GitCiReadException.authenticationRequired();
        }
        UUID actorId = actor.userId();
        MDC.put("userId", actorId.toString());
        rateLimiter.check(actorId);
        if (workspaceId == null) throw GitCiReadException.workspaceNotFound();
        Optional<WorkspaceSummary> membership;
        try {
            membership = authApi.findWorkspacesForUser(actorId).stream()
                    .filter(ws -> workspaceId.equals(ws.id()))
                    .findFirst();
        } catch (RuntimeException ex) {
            throw GitCiReadException.unavailable();
        }
        if (membership.isEmpty()) throw GitCiReadException.workspaceNotFound();
        String role = membership.get().role();
        if (role == null || !MANAGER_ROLES.contains(role.toUpperCase(Locale.ROOT))) {
            throw GitCiReadException.workspaceAdminRequired();
        }
        return actorId;
    }

    private void requireBoardInWorkspace(UUID boardId, UUID workspaceId) {
        Optional<BoardSummary> board;
        try {
            board = boardApi.findBoard(boardId);
        } catch (RuntimeException ex) {
            throw GitCiReadException.unavailable();
        }
        if (board.isEmpty() || !workspaceId.equals(board.get().workspaceId())) {
            throw GitCiReadException.boardNotFound();
        }
    }

    static String normalizeRepository(String raw) {
        if (!raw.equals(raw.trim())) {
            throw GitCiReadException.validationFailed("repository must be a GitHub owner/name.");
        }
        String value = raw;
        if (value.length() > MAX_REPOSITORY_LENGTH) {
            throw GitCiReadException.validationFailed("repository must be a GitHub owner/name.");
        }
        Matcher matcher = REPOSITORY.matcher(value);
        if (!matcher.matches()) {
            throw GitCiReadException.validationFailed("repository must be a GitHub owner/name.");
        }
        String name = matcher.group(2);
        if (name.equals(".") || name.equals("..")) {
            throw GitCiReadException.validationFailed("repository must be a GitHub owner/name.");
        }
        return matcher.group(1) + "/" + name;
    }

    private static String callbackUrl(String base, UUID repositoryId) {
        return base + "/api/v1/gitci/webhook/github?repositoryId=" + repositoryId;
    }

    private static GitHubRepositoryConnectionResponse toResponse(ResultSet rs, String base) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String remoteId = rs.getString("remote_repo_id");
        long failures = rs.getLong("failures");
        boolean managed = rs.getBoolean("managed");
        String mode = rs.getString("connection_mode");
        boolean app = "APP".equals(mode);
        String access = rs.getString("app_access");
        Instant lastDeliveryAt = toInstant(rs.getTimestamp("last_delivery_at"));
        if (rs.getBoolean("manual_ping_required")) remoteId = null;
        return new GitHubRepositoryConnectionResponse(
                id,
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("board_id", UUID.class),
                rs.getString("name"),
                rs.getString("repository_url"),
                base == null ? null : app ? base + "/api/v1/gitci/webhook/github-app" : callbackUrl(base, id),
                app ? access : status(remoteId, failures, managed),
                app ? lastDeliveryAt != null : remoteId != null,
                managed,
                lastDeliveryAt,
                failures,
                toInstant(rs.getTimestamp("previous_secret_valid_until")), mode, access,
                rs.getBoolean("removal_pending"), rs.getBoolean("draft_enabled"));
    }

    private static String status(String remoteId, long failures, boolean managed) {
        if (remoteId == null) return "PENDING";
        if (failures > 0) return "DEGRADED";
        return managed ? "VERIFIED" : "VERIFIED_LEGACY";
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private void record(String action, String outcome) {
        try {
            metrics.counter("devflow.gitci.repository.onboarding", "action", action, "outcome", outcome)
                    .increment();
        } catch (RuntimeException ignored) {
            // Metric failure must never alter a response.
        }
    }

    private static String outcomeFor(GitCiReadException ex) {
        return switch (ex.status().value()) {
            case 400 -> "invalid";
            case 401 -> "unauthenticated";
            case 403 -> "forbidden";
            case 404 -> "not_found";
            case 409 -> "conflict";
            case 429 -> "rate_limited";
            case 503 -> "unavailable";
            default -> "error";
        };
    }

    private static void restoreMdc(String previous) {
        if (previous == null) MDC.remove("userId");
        else MDC.put("userId", previous);
    }

    private record ManagedRow(UUID id, UUID boardId, String name, String repositoryUrl, String remoteId,
                              String ciphertext, Instant previousValidUntil, boolean pingRequired, boolean removalPending) {
    }

    private record Rotated(GitHubRepositoryConnectionResponse response, String secret, Instant validUntil) {
    }
}
