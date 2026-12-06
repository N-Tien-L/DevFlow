package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.common.event.EventTypes;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.api.GitOutboxFailedItem;
import io.devflow.gitci.api.GitOutboxFailedPageResponse;
import io.devflow.gitci.api.RequeueFailedOutboxRequest;
import io.devflow.gitci.api.RequeueFailedOutboxResponse;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Authenticated workspace-admin/ops service for inspecting and requeueing FAILED Git outbox rows (T-047).
 *
 * <p>Enforces OWNER/ADMIN role checks via {@link AuthApi}, anti-IDOR 404 for non-members, per-actor rate
 * limiting, structured audit logging (never logging payloads or PII), and Micrometer instrumentation.
 */
@Service
class GitOutboxOpsService {

    private static final Logger log = LoggerFactory.getLogger(GitOutboxOpsService.class);
    static final int MAX_PAGE_SIZE = 50;
    static final int MAX_PAGE_INDEX = 10_000;
    static final int DEFAULT_REQUEUE_LIMIT = 25;
    static final int MAX_REQUEUE_LIMIT = 100;
    private static final Set<String> ADMIN_ROLES = Set.of("OWNER", "ADMIN");
    private static final Set<String> ALLOWED_EVENT_TYPES = Set.of(
            EventTypes.GIT_COMMIT_LINKED, EventTypes.GIT_PR_OPENED, EventTypes.GIT_PR_MERGED);

    private final NamedParameterJdbcTemplate namedJdbc;
    private final GitDomainEventOutbox outbox;
    private final AuthApi authApi;
    private final GitOutboxOpsRateLimiter rateLimiter;
    private final MeterRegistry metrics;
    private final TransactionTemplate readTx;
    private final TransactionTemplate writeTx;

    GitOutboxOpsService(
            JdbcTemplate jdbc,
            GitDomainEventOutbox outbox,
            AuthApi authApi,
            GitOutboxOpsRateLimiter rateLimiter,
            MeterRegistry metrics,
            PlatformTransactionManager txManager) {
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.outbox = outbox;
        this.authApi = authApi;
        this.rateLimiter = rateLimiter;
        this.metrics = metrics;
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
        this.readTx.setTimeout(5);
        this.writeTx = new TransactionTemplate(txManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.writeTx.setTimeout(6);
    }

    GitOutboxFailedPageResponse listFailed(
            UUID workspaceId, int page, int size, UUID repositoryId, String eventType) {
        String outcome = "success";
        String previousMdcUser = MDC.get("userId");
        try {
            UUID actorId = requireWorkspaceAdmin(workspaceId);
            validatePage(page, size);
            String normalizedType = normalizeEventType(eventType);

            return readTx.execute(ignored -> {
                StringBuilder where = new StringBuilder("workspace_id = :workspaceId AND status = 'FAILED'");
                MapSqlParameterSource params = new MapSqlParameterSource()
                        .addValue("workspaceId", workspaceId);
                if (repositoryId != null) {
                    where.append(" AND repository_id = :repositoryId");
                    params.addValue("repositoryId", repositoryId);
                }
                if (normalizedType != null) {
                    where.append(" AND event_type = :eventType");
                    params.addValue("eventType", normalizedType);
                }

                Long totalRaw = namedJdbc.queryForObject(
                        "SELECT count(*) FROM git_domain_event_outbox WHERE " + where, params, Long.class);
                long total = totalRaw == null ? 0L : totalRaw;
                int totalPages = total == 0 ? 0 : (int) ((total + size - 1) / size);
                if (total == 0 || (long) page * size >= total) {
                    return new GitOutboxFailedPageResponse(List.of(), page, size, total, totalPages);
                }

                params.addValue("limit", size);
                params.addValue("offset", (long) page * size);
                String sql = "SELECT id, repository_id, task_id, event_type, repo, attempts, occurred_at, created_at "
                        + "FROM git_domain_event_outbox WHERE " + where
                        + " ORDER BY created_at ASC, id ASC LIMIT :limit OFFSET :offset";
                List<GitOutboxFailedItem> items = namedJdbc.query(sql, params, (rs, n) -> new GitOutboxFailedItem(
                        rs.getObject("id", UUID.class),
                        rs.getObject("repository_id", UUID.class),
                        rs.getObject("task_id", UUID.class),
                        rs.getString("event_type"),
                        rs.getString("repo"),
                        rs.getInt("attempts"),
                        toInstant(rs.getTimestamp("occurred_at")),
                        toInstant(rs.getTimestamp("created_at"))));

                log.info("AUDIT gitci.outbox.list_failed actorId={} workspaceId={} count={} page={} size={}",
                        actorId, workspaceId, items.size(), page, size);
                return new GitOutboxFailedPageResponse(items, page, size, total, totalPages);
            });
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetric("list_failed", outcome);
            restoreMdcUser(previousMdcUser);
        }
    }

    RequeueFailedOutboxResponse requeueById(UUID workspaceId, UUID eventId) {
        String outcome = "success";
        String previousMdcUser = MDC.get("userId");
        try {
            UUID actorId = requireWorkspaceAdmin(workspaceId);
            if (eventId == null) {
                throw GitCiReadException.validationFailed("eventId is required.");
            }
            boolean requeued = Boolean.TRUE.equals(
                    writeTx.execute(ignored -> outbox.requeueInWorkspace(workspaceId, eventId)));
            if (!requeued) {
                throw GitCiReadException.outboxEventNotFound();
            }
            log.info("AUDIT gitci.outbox.requeue mode=single actorId={} workspaceId={} eventId={} requeuedCount=1",
                    actorId, workspaceId, eventId);
            return new RequeueFailedOutboxResponse(1, List.of(eventId));
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetric("requeue_single", outcome);
            restoreMdcUser(previousMdcUser);
        }
    }

    RequeueFailedOutboxResponse requeueByFilter(UUID workspaceId, RequeueFailedOutboxRequest request) {
        String outcome = "success";
        String previousMdcUser = MDC.get("userId");
        try {
            UUID actorId = requireWorkspaceAdmin(workspaceId);
            UUID repositoryId = request == null ? null : request.repositoryId();
            String normalizedType = normalizeEventType(request == null ? null : request.eventType());
            int limit = resolveRequeueLimit(request == null ? null : request.limit());

            List<UUID> ids = writeTx.execute(
                    ignored -> outbox.requeueFilteredInWorkspace(workspaceId, repositoryId, normalizedType, limit));
            List<UUID> resultIds = ids == null ? List.of() : List.copyOf(ids);
            log.info("AUDIT gitci.outbox.requeue mode=filter actorId={} workspaceId={} repositoryId={} eventType={} limit={} requeuedCount={}",
                    actorId, workspaceId, repositoryId, normalizedType, limit, resultIds.size());
            return new RequeueFailedOutboxResponse(resultIds.size(), resultIds);
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetric("requeue_filter", outcome);
            restoreMdcUser(previousMdcUser);
        }
    }

    private UUID requireWorkspaceAdmin(UUID workspaceId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthenticatedActor actor)) {
            throw GitCiReadException.authenticationRequired();
        }
        UUID actorId = actor.userId();
        MDC.put("userId", actorId.toString());
        rateLimiter.check(actorId);
        if (workspaceId == null) {
            throw GitCiReadException.workspaceNotFound();
        }
        Optional<WorkspaceSummary> membership;
        try {
            membership = authApi.findWorkspacesForUser(actorId).stream()
                    .filter(ws -> workspaceId.equals(ws.id()))
                    .findFirst();
        } catch (RuntimeException ex) {
            throw GitCiReadException.unavailable();
        }
        if (membership.isEmpty()) {
            throw GitCiReadException.workspaceNotFound();
        }
        String role = membership.get().role();
        if (role == null || !ADMIN_ROLES.contains(role.toUpperCase(java.util.Locale.ROOT))) {
            throw GitCiReadException.workspaceAdminRequired();
        }
        return actorId;
    }

    static void validatePage(int page, int size) {
        if (page < 0 || page > MAX_PAGE_INDEX || size < 1 || size > MAX_PAGE_SIZE) {
            throw GitCiReadException.validationFailed(
                    "page must be between 0 and " + MAX_PAGE_INDEX + " and size must be 1.." + MAX_PAGE_SIZE + ".");
        }
    }

    static String normalizeEventType(String eventType) {
        if (eventType == null || eventType.isBlank()) {
            return null;
        }
        String trimmed = eventType.trim();
        if (!ALLOWED_EVENT_TYPES.contains(trimmed)) {
            throw GitCiReadException.validationFailed(
                    "eventType must be one of git.commit_linked, git.pr_opened, git.pr_merged.");
        }
        return trimmed;
    }

    static int resolveRequeueLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_REQUEUE_LIMIT;
        }
        if (limit < 1 || limit > MAX_REQUEUE_LIMIT) {
            throw GitCiReadException.validationFailed(
                    "limit must be between 1 and " + MAX_REQUEUE_LIMIT + ".");
        }
        return limit;
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static String outcomeFor(GitCiReadException ex) {
        return switch (ex.status().value()) {
            case 400 -> "invalid";
            case 401, 403, 404 -> "denied";
            case 429 -> "rate_limited";
            default -> "error";
        };
    }

    private void recordMetric(String action, String outcome) {
        try {
            metrics.counter("devflow.gitci.outbox.ops.requests",
                    "action", action, "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Observability failure must never interfere with ops response.
        }
    }

    private static void restoreMdcUser(String previous) {
        if (previous == null) {
            MDC.remove("userId");
        } else {
            MDC.put("userId", previous);
        }
    }
}
