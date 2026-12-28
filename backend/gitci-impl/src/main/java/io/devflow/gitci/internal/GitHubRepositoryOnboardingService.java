package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.api.CreatedGitHubRepositoryResponse;
import io.devflow.gitci.api.GitHubRepositoryConnectionCheckResponse;
import io.devflow.gitci.api.GitHubRepositoryConnectionCheckResponse.Result;
import io.devflow.gitci.api.GitHubRepositoryConnectionListResponse;
import io.devflow.gitci.api.GitHubRepositoryConnectionResponse;
import io.devflow.gitci.api.RegisterGitHubRepositoryRequest;
import io.devflow.gitci.api.RotatedGitHubRepositorySecretResponse;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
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
 * scoped to a workspace where the caller is OWNER or ADMIN (testing and disconnecting: OWNER only);
 * Board ownership is proved through the
 * read-only {@link BoardApi}. Secrets are only ever returned from create/rotate and never logged.
 */
@Service
class GitHubRepositoryOnboardingService {
    private static final Logger log = LoggerFactory.getLogger(GitHubRepositoryOnboardingService.class);
    private static final Set<String> MANAGER_ROLES = Set.of("OWNER", "ADMIN");
    private static final Set<String> OWNER_ROLE = Set.of("OWNER");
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
    private final GitHubWebhookProperties webhookProperties;
    private final BooleanSupplier webhookReceiver;
    private final GitHubWebhookSignatureVerifier verifier = new GitHubWebhookSignatureVerifier(Clock.systemUTC());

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
                WorkspaceWriteFence.legacyBackwardCompatible(), new GitHubWebhookProperties());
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
            WorkspaceWriteFence writeFence,
            GitHubWebhookProperties webhookProperties) {
        this(jdbc, txManager, authApi, boardApi, rateLimiter, cipher, properties, metrics, writeFence,
                webhookProperties, webhookProperties::isEnabled);
    }

    GitHubRepositoryOnboardingService(JdbcTemplate jdbc, PlatformTransactionManager txManager, AuthApi authApi,
            BoardApi boardApi, GitCiReadRateLimiter rateLimiter, RepositorySecretCipher cipher,
            RepositoryOnboardingProperties properties, MeterRegistry metrics, WorkspaceWriteFence writeFence,
            GitHubWebhookProperties webhookProperties, BooleanSupplier webhookReceiver) {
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
        this.webhookProperties = webhookProperties;
        this.webhookReceiver = webhookReceiver;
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
                                   r.previous_secret_valid_until,
                                   (SELECT max(a.occurred_at) FROM github_webhook_delivery_attempts a
                                     WHERE a.repository_id = r.id) AS last_delivery_at,
                                   (SELECT count(*) FROM github_webhook_delivery_attempts a
                                     WHERE a.repository_id = r.id AND a.outcome = 'FAILED'
                                       AND a.occurred_at > CURRENT_TIMESTAMP - INTERVAL '24 hours') AS failures
                            FROM repositories r
                            WHERE r.workspace_id = ? AND r.provider = 'GITHUB' AND r.disconnected_at IS NULL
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

            String secret = RepositorySecretCipher.generateSecret();
            UUID id;
            try {
                id = writeTx.execute(status -> {
                    writeFence.require(workspaceId);
                    Integer existing = jdbc.queryForObject("SELECT count(*) FROM repositories "
                            + "WHERE provider = 'GITHUB' AND lower(name) = lower(?) AND disconnected_at IS NULL",
                            Integer.class, repository);
                    if (existing != null && existing > 0) {
                        throw GitCiReadException.repositoryAlreadyConnected();
                    }
                    Optional<UUID> reconnected = reconnect(workspaceId, request.boardId(), repository, secret);
                    if (reconnected.isPresent()) return reconnected.get();
                    UUID created = UUID.randomUUID();
                    jdbc.update("""
                                    INSERT INTO repositories
                                        (id, workspace_id, board_id, provider, remote_repo_id, name, repository_url,
                                         webhook_secret_ref, webhook_secret_ciphertext, webhook_secret_key_version)
                                    VALUES (?, ?, ?, 'GITHUB', NULL, ?, ?, NULL, ?, ?)
                                    """,
                            created, workspaceId, request.boardId(), repository,
                            "https://github.com/" + repository, cipher.encrypt(created, secret), cipher.keyVersion());
                    return created;
                });
            } catch (DuplicateKeyException ex) {
                throw GitCiReadException.repositoryAlreadyConnected();
            } catch (DataAccessException ex) {
                throw GitCiReadException.unavailable();
            }
            GitHubRepositoryConnectionResponse response = new GitHubRepositoryConnectionResponse(
                    id, workspaceId, request.boardId(), repository, "https://github.com/" + repository,
                    callbackUrl(base, id), "PENDING", false, true, null, 0L, null);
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
                                       webhook_secret_ciphertext, previous_secret_valid_until
                                FROM repositories
                                WHERE id = ? AND workspace_id = ? AND provider = 'GITHUB'
                                  AND disconnected_at IS NULL
                                FOR UPDATE
                                """,
                        (rs, n) -> new ManagedRow(
                                rs.getObject(1, UUID.class),
                                rs.getObject(2, UUID.class),
                                rs.getString(3),
                                rs.getString(4),
                                rs.getString(5),
                                rs.getString(6),
                                toInstant(rs.getTimestamp(7))),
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
                        status(row.remoteId(), 0L, true), row.remoteId() != null, true,
                        null, 0L, validUntil);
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

    /** Diagnoses one connection without calling GitHub; see {@link GitHubRepositoryConnectionCheckResponse}. */
    GitHubRepositoryConnectionCheckResponse check(UUID workspaceId, UUID repositoryId) {
        String outcome = "success";
        String previousMdcUser = MDC.get("userId");
        try {
            requireWorkspaceOwner(workspaceId);
            if (repositoryId == null) throw GitCiReadException.repositoryNotFound();
            List<CheckRow> rows = jdbc.query("""
                            SELECT r.id, r.remote_repo_id, r.webhook_secret_ciphertext, r.webhook_secret_ref,
                                   a.occurred_at, a.event_name, a.outcome,
                                   (SELECT count(*) FROM github_webhook_delivery_attempts f
                                     WHERE f.repository_id = r.id AND f.outcome = 'FAILED'
                                       AND f.occurred_at > CURRENT_TIMESTAMP - INTERVAL '24 hours') AS failures
                            FROM repositories r
                            LEFT JOIN LATERAL (
                                SELECT occurred_at, event_name, outcome FROM github_webhook_delivery_attempts
                                WHERE repository_id = r.id ORDER BY occurred_at DESC, id DESC LIMIT 1) a ON TRUE
                            WHERE r.id = ? AND r.workspace_id = ? AND r.provider = 'GITHUB'
                              AND r.disconnected_at IS NULL
                            """,
                    (rs, n) -> new CheckRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                            rs.getString(4), toInstant(rs.getTimestamp(5)), rs.getString(6), rs.getString(7),
                            rs.getLong(8)),
                    repositoryId, workspaceId);
            if (rows.isEmpty()) throw GitCiReadException.repositoryNotFound();
            CheckRow row = rows.get(0);
            Result result = diagnose(row);
            return new GitHubRepositoryConnectionCheckResponse(row.id(), result, result == Result.READY,
                    row.lastDeliveryAt(), row.lastEvent(), row.lastFailed(), row.failures(), Instant.now());
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } catch (DataAccessException ex) {
            outcome = "unavailable";
            throw GitCiReadException.unavailable();
        } finally {
            record("test", outcome);
            restoreMdc(previousMdcUser);
        }
    }

    /** Erases the secrets and refuses further deliveries. Commits, pull requests and CI history stay on tasks. */
    void disconnect(UUID workspaceId, UUID repositoryId) {
        String outcome = "success";
        String previousMdcUser = MDC.get("userId");
        try {
            requireWorkspaceOwner(workspaceId);
            if (repositoryId == null) throw GitCiReadException.repositoryNotFound();
            writeTx.executeWithoutResult(status -> {
                writeFence.require(workspaceId);
                int updated = jdbc.update("""
                                UPDATE repositories
                                SET disconnected_at = CURRENT_TIMESTAMP,
                                    webhook_secret_ciphertext = NULL,
                                    webhook_secret_key_version = NULL,
                                    previous_webhook_secret_ciphertext = NULL,
                                    previous_secret_valid_until = NULL,
                                    updated_at = CURRENT_TIMESTAMP
                                WHERE id = ? AND workspace_id = ? AND provider = 'GITHUB'
                                  AND disconnected_at IS NULL
                                """, repositoryId, workspaceId);
                if (updated != 1) throw GitCiReadException.repositoryNotFound();
                // A log fetched under the erased secret can no longer be redacted, so its job must not survive.
                jdbc.update("""
                                WITH stopped AS (
                                    UPDATE ci_log_fetch_jobs job
                                    SET status = 'FAILED', error_code = 'REPOSITORY_BINDING_CHANGED',
                                        claim_token = NULL, lease_until = NULL
                                    FROM ci_pipelines pipeline
                                    WHERE pipeline.id = job.pipeline_id AND pipeline.repository_id = ?
                                      AND job.status IN ('PENDING', 'PROCESSING')
                                    RETURNING job.failure_id
                                )
                                UPDATE ci_failures failure
                                SET log_status = 'UNAVAILABLE', log_error_code = 'REPOSITORY_BINDING_CHANGED',
                                    updated_at = CURRENT_TIMESTAMP
                                FROM stopped WHERE failure.id = stopped.failure_id
                                """, repositoryId);
            });
            log.info("AUDIT gitci.repository.disconnect workspaceId={} repositoryId={}", workspaceId, repositoryId);
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } catch (DataAccessException ex) {
            outcome = "unavailable";
            throw GitCiReadException.unavailable();
        } finally {
            record("disconnect", outcome);
            restoreMdc(previousMdcUser);
        }
    }

    /**
     * Reuses the disconnected row of the same repository so its history returns with it. The numeric GitHub id is
     * cleared: the name may meanwhile belong to a recreated repository, so a signed ping has to prove it again.
     */
    private Optional<UUID> reconnect(UUID workspaceId, UUID boardId, String repository, String secret) {
        List<UUID> rows = jdbc.queryForList("""
                        SELECT id FROM repositories
                        WHERE workspace_id = ? AND provider = 'GITHUB' AND lower(name) = lower(?)
                          AND disconnected_at IS NOT NULL
                        ORDER BY disconnected_at DESC, id LIMIT 1 FOR UPDATE
                        """, UUID.class, workspaceId, repository);
        if (rows.isEmpty()) return Optional.empty();
        UUID id = rows.get(0);
        jdbc.update("""
                        UPDATE repositories
                        SET disconnected_at = NULL, remote_repo_id = NULL, webhook_secret_ref = NULL,
                            board_id = ?, name = ?, repository_url = ?,
                            webhook_secret_ciphertext = ?, webhook_secret_key_version = ?,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = ?
                        """,
                boardId, repository, "https://github.com/" + repository, cipher.encrypt(id, secret),
                cipher.keyVersion(), id);
        // Deliveries accepted under the erased secret say nothing about the new one.
        jdbc.update("DELETE FROM github_webhook_delivery_attempts WHERE repository_id = ?", id);
        return Optional.of(id);
    }

    private Result diagnose(CheckRow row) {
        if (!webhookReceiver.getAsBoolean()) return Result.RECEIVER_DISABLED;
        if (properties.validatedBaseUrl() == null) return Result.CALLBACK_URL_MISSING;
        if (!secretUsable(row)) return Result.SECRET_UNREADABLE;
        if (row.remoteId() == null) return Result.WAITING_FOR_PING;
        return Boolean.TRUE.equals(row.lastFailed()) ? Result.LAST_DELIVERY_FAILED : Result.READY;
    }

    /** Signs a probe with the stored secret and verifies it exactly as the receiver would. */
    private boolean secretUsable(CheckRow row) {
        String secret;
        if (row.ciphertext() != null) {
            try {
                secret = cipher.decrypt(row.id(), row.ciphertext());
            } catch (RepositorySecretException ex) {
                return false;
            }
        } else {
            GitHubWebhookProperties.Binding legacy = webhookProperties.getBindings().get(row.id());
            if (legacy == null || !Objects.equals(legacy.getReference(), row.reference())) return false;
            secret = legacy.getCurrent();
        }
        byte[] probe = row.id().toString().getBytes(StandardCharsets.UTF_8);
        return secret != null && !secret.isEmpty()
                && verifier.verify(probe, verifier.signatureOf(probe, secret), secret, null, null);
    }

    private UUID requireWorkspaceManager(UUID workspaceId) {
        return requireRole(workspaceId, MANAGER_ROLES, GitCiReadException::workspaceAdminRequired);
    }

    private UUID requireWorkspaceOwner(UUID workspaceId) {
        return requireRole(workspaceId, OWNER_ROLE, GitCiReadException::workspaceOwnerRequired);
    }

    private UUID requireRole(UUID workspaceId, Set<String> roles, Supplier<GitCiReadException> denied) {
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
        } catch (GitCiReadException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw GitCiReadException.unavailable();
        }
        if (membership.isEmpty()) throw GitCiReadException.workspaceNotFound();
        String role = membership.get().role();
        if (role == null || !roles.contains(role.toUpperCase(Locale.ROOT))) {
            throw denied.get();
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

    private static String normalizeRepository(String raw) {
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
        return new GitHubRepositoryConnectionResponse(
                id,
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("board_id", UUID.class),
                rs.getString("name"),
                rs.getString("repository_url"),
                base == null ? null : callbackUrl(base, id),
                status(remoteId, failures, managed),
                remoteId != null,
                managed,
                toInstant(rs.getTimestamp("last_delivery_at")),
                failures,
                toInstant(rs.getTimestamp("previous_secret_valid_until")));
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
                              String ciphertext, Instant previousValidUntil) {
    }

    private record CheckRow(UUID id, String remoteId, String ciphertext, String reference, Instant lastDeliveryAt,
                            String lastEvent, String lastOutcome, long failures) {
        Boolean lastFailed() {
            return lastOutcome == null ? null : "FAILED".equals(lastOutcome);
        }
    }

    private record Rotated(GitHubRepositoryConnectionResponse response, String secret, Instant validUntil) {
    }
}
