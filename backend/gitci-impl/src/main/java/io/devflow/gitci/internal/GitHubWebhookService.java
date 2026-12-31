package io.devflow.gitci.internal;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class GitHubWebhookService {
    private static final Logger log = LoggerFactory.getLogger(GitHubWebhookService.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final TransactionTemplate attempts;
    private final GitHubWebhookProperties properties;
    private final RepositorySecretCipher cipher;
    private final GitHubWebhookSignatureVerifier verifier;
    private final Clock clock = Clock.systemUTC();
    private final GitHubIntegrationQuota quota = new GitHubIntegrationQuota();
    private final ObjectMapper mapper;
    private final GitWebhookIngestion ingestion;
    private final CiWorkflowIngestion workflows;
    private final MeterRegistry metrics;
    private final WorkspaceWriteFence writeFence;

    GitHubWebhookService(JdbcTemplate jdbc, PlatformTransactionManager manager, GitHubWebhookProperties properties,
                         RepositorySecretCipher cipher, GitWebhookIngestion ingestion, CiWorkflowIngestion workflows,
                         MeterRegistry metrics) {
        this(jdbc, manager, properties, cipher, ingestion, workflows, metrics,
                WorkspaceWriteFence.legacyBackwardCompatible());
    }

    @Autowired
    GitHubWebhookService(JdbcTemplate jdbc, PlatformTransactionManager manager, GitHubWebhookProperties properties,
                         RepositorySecretCipher cipher, GitWebhookIngestion ingestion, CiWorkflowIngestion workflows,
                         MeterRegistry metrics, WorkspaceWriteFence writeFence) {
        this.ingestion = ingestion;
        this.workflows = workflows;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setTimeout(6);
        this.attempts = new TransactionTemplate(manager);
        this.attempts.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.attempts.setTimeout(3);
        this.properties = properties;
        this.cipher = cipher;
        this.verifier = new GitHubWebhookSignatureVerifier(clock);
        this.metrics = metrics;
        this.writeFence = writeFence;
        JsonFactory factory = JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                        .maxStringLength(properties.getMaxBodyBytes()).maxNumberLength(64).build()).build();
        mapper = new ObjectMapper(factory).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    int receive(UUID id, String signature, String delivery, String event, byte[] body) {
        boolean verified = false;
        Binding binding = null;
        try {
            binding = loadBinding(id);
            KeyMaterial keys = resolveKeys(id, binding);
            if (!verifier.verify(body, signature, keys.current(), keys.previous(), keys.previousValidUntil()))
                throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
            verified = true;
            if (!quota.allow(id)) throw new WebhookFailure(429, "WEBHOOK_RATE_LIMITED");

            JsonNode root = parse(body);
            JsonNode remote = root.path("repository").path("id");
            if (!remote.isIntegralNumber() || remote.bigIntegerValue().signum() <= 0)
                throw new WebhookFailure(400, "WEBHOOK_INVALID_PAYLOAD");
            String remoteId = remote.bigIntegerValue().toString();
            if (binding.remoteId() != null && !binding.remoteId().equals(remoteId))
                throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
            if (!delivery.matches("[A-Za-z0-9-]{1,128}") || !event.matches("[a-z0-9_]{1,64}"))
                throw new WebhookFailure(400, "WEBHOOK_INVALID_HEADER");
            // Only a signed ping may bind a previously unknown provider repository id.
            if ((binding.remoteId() == null || binding.pingRequired()) && !event.equals("ping"))
                throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
            switch (event) {
                case "ping" -> {
                    if (!root.path("zen").isTextual() || !root.path("hook_id").isIntegralNumber())
                        throw new WebhookFailure(400, "WEBHOOK_INVALID_PAYLOAD");
                    if (binding.remoteId() == null && (!root.path("repository").path("full_name").isTextual()
                            || !binding.name().equalsIgnoreCase(root.path("repository").path("full_name").asText())))
                        throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
                }
                case "push" -> {
                    if (!root.path("ref").isTextual() || !root.path("commits").isArray()
                            || !root.path("after").isTextual())
                        throw new WebhookFailure(400, "WEBHOOK_INVALID_PAYLOAD");
                }
                case "pull_request", "workflow_run" -> {
                    if (!root.path("action").isTextual() || !root.path(event).isObject())
                        throw new WebhookFailure(400, "WEBHOOK_INVALID_PAYLOAD");
                }
                default -> {
                    recordAttemptSafely(binding, id, delivery, event, "PROCESSED");
                    return 204;
                }
            }
            String digest = digest(body);
            boolean workflow = event.equals("workflow_run");
            GitWebhookIngestion.Plan plan = workflow ? null : ingestion.prepare(event, root, remoteId);
            CiWorkflowIngestion.Attempt attempt = workflow ? workflows.prepare(root, remoteId) : null;
            Binding expected = binding;
            int result = transactions.execute(status ->
                    storeWebhook(id, expected, remoteId, delivery, digest, event, plan, attempt));
            // Health is written after the ingestion transaction commits: a health failure can never roll
            // back a delivery that was already accepted and persisted.
            recordAttemptSafely(binding, id, delivery, event, "PROCESSED");
            return result;
        } catch (WebhookFailure ex) {
            if (verified && ex.status != 429 && ex.status != 401)
                recordAttemptSafely(binding, id, delivery, event, "FAILED");
            throw ex;
        } catch (WorkspaceWriteDeniedException ex) {
            throw new WebhookFailure(503, "WEBHOOK_UNAVAILABLE");
        } catch (org.springframework.transaction.TransactionException | DataAccessException ex) {
            if (verified) recordAttemptSafely(binding, id, delivery, event, "FAILED");
            throw new WebhookFailure(503, "WEBHOOK_UNAVAILABLE");
        }
    }

    enum AppOutcome {
        INGESTED, DUPLICATE, IGNORED, PING, LIFECYCLE, UNVERIFIED
    }

    AppOutcome ingestApp(long installation, long remote, String delivery, String digest, String event, JsonNode root) {
        String remoteId = Long.toString(remote);
        boolean workflow = event.equals("workflow_run");
        GitWebhookIngestion.Plan plan = workflow ? null : ingestion.prepare(event, root, remoteId);
        CiWorkflowIngestion.Attempt attempt = workflow ? workflows.prepare(root, remoteId) : null;
        var candidates = appBindings(installation, remoteId, null);
        if (candidates.isEmpty()) return AppOutcome.IGNORED;
        AppBinding expected = candidates.getFirst();
        if (!quota.allow(expected.id())) throw new WebhookFailure(429, "WEBHOOK_RATE_LIMITED");
        try {
            return transactions.execute(status -> {
                limitLocks(jdbc);
                writeFence.require(expected.workspaceId());
                var locked = appBindings(installation, remoteId, expected.id());
                if (locked.isEmpty()) return AppOutcome.IGNORED;
                AppBinding actual = locked.getFirst();
                if (!actual.equals(expected)) return AppOutcome.IGNORED;
                boolean claimed = claimReceipt(actual.id(), delivery, digest, event);
                if (claimed) completeReceipt(actual.id(), actual.workspaceId(), actual.url(), delivery, event, plan, attempt);
                recordAttempt(actual.id(), delivery, event, "PROCESSED");
                return claimed ? AppOutcome.INGESTED : AppOutcome.DUPLICATE;
            });
        } catch (RuntimeException failure) {
            recordAppAttemptSafely(expected, delivery, event, "FAILED");
            throw failure;
        }
    }

    private List<AppBinding> appBindings(long installation, String remote, UUID lockId) {
        String query = """
                SELECT id, workspace_id, repository_url, binding_revision, installation_id, remote_repo_id
                FROM repositories
                WHERE provider='GITHUB' AND connection_mode='APP' AND app_access='ACTIVE'
                    AND installation_id=? AND remote_repo_id=?
                """;
        return jdbc.query(query + (lockId == null ? "" : " AND id=? FOR UPDATE"),
                (rs, n) -> new AppBinding(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getString(6)),
                lockId == null ? new Object[]{installation, remote} : new Object[]{installation, remote, lockId});
    }

    private record AppBinding(UUID id, UUID workspaceId, String url, long revision,
                              long installationId, String remoteId) {}

    static void limitLocks(JdbcTemplate jdbc) {
        jdbc.execute("SET LOCAL lock_timeout = '2s'");
        jdbc.execute("SET LOCAL statement_timeout = '4s'");
    }

    static String digest(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private Binding loadBinding(UUID id) {
        List<Binding> rows = manualBindings(id, false);
        if (rows.size() != 1 || !"GITHUB".equals(rows.get(0).provider()))
            throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
        return rows.get(0);
    }

    private List<Binding> manualBindings(UUID id, boolean lock) {
        return jdbc.query("SELECT workspace_id, provider, remote_repo_id, webhook_secret_ref, "
                        + "repository_url, board_id, name, webhook_secret_ciphertext, "
                        + "previous_webhook_secret_ciphertext, previous_secret_valid_until, manual_ping_required, binding_revision "
                        + "FROM repositories WHERE id = ? AND connection_mode='MANUAL'" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> new Binding(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getObject(6, UUID.class),
                        rs.getString(7),
                        rs.getString(8),
                        rs.getString(9),
                        toInstant(rs.getTimestamp(10)), rs.getBoolean(11), rs.getLong(12)), id);
    }

    private KeyMaterial resolveKeys(UUID id, Binding binding) {
        if (binding.ciphertext() != null) {
            try {
                String current = cipher.decrypt(id, binding.ciphertext());
                Instant until = binding.previousValidUntil();
                String previous = null;
                if (!binding.pingRequired() && binding.previousCiphertext() != null && until != null && clock.instant().isBefore(until)) {
                    previous = cipher.decrypt(id, binding.previousCiphertext());
                }
                return new KeyMaterial(current, previous, until);
            } catch (RepositorySecretException ex) {
                log.warn("GitHub webhook secret decryption failed repositoryId={} exceptionType={}",
                        id, ex.getClass().getSimpleName());
                metrics.counter("devflow.gitci.webhook.secret", "outcome", "decrypt_failed").increment();
                // Fail closed: never fall back to property keys once a database secret exists.
                throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
            }
        }
        GitHubWebhookProperties.Binding legacy = properties.getBindings().get(id);
        if (legacy == null || binding.reference() == null || !binding.reference().equals(legacy.getReference()))
            throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
        return new KeyMaterial(legacy.getCurrent(), legacy.getPrevious(), legacy.getPreviousValidUntil());
    }

    private int storeWebhook(UUID id, Binding expected, String providerRepositoryId, String delivery,
                             String digest, String event, GitWebhookIngestion.Plan plan,
                             CiWorkflowIngestion.Attempt attempt) {
        limitLocks(jdbc);
        writeFence.require(expected.workspaceId());
        List<Binding> rows = manualBindings(id, true);
        if (rows.size() != 1 || !rows.get(0).sameConnection(expected, providerRepositoryId))
            throw new WebhookFailure(503, "WEBHOOK_UNAVAILABLE");
        Binding actual = rows.get(0);
        if (actual.remoteId() != null && !actual.remoteId().equals(providerRepositoryId))
            throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");

        if (actual.pingRequired()) {
            if (!"ping".equals(event)) throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
            // A freshly authenticated ping can repeat a pre-upgrade payload. Keep receipt dedup intact.
            jdbc.update("UPDATE repositories SET manual_ping_required=false, updated_at=now() WHERE id=?", id);
        }
        if (!claimReceipt(id, delivery, digest, event)) return 204;
        if (actual.remoteId() == null) {
            if (!event.equals("ping")) throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
            int bound = jdbc.update("UPDATE repositories SET remote_repo_id = ?, updated_at = CURRENT_TIMESTAMP "
                    + "WHERE id = ? AND remote_repo_id IS NULL", providerRepositoryId, id);
            if (bound != 1) throw new WebhookFailure(503, "WEBHOOK_UNAVAILABLE");
        }
        completeReceipt(id, actual.workspaceId(), actual.url(), delivery, event, plan, attempt);
        return event.equals("ping") ? 200 : 204;
    }

    private boolean claimReceipt(UUID id, String delivery, String digest, String event) {
        int inserted = jdbc.update("INSERT INTO github_webhook_receipts "
                + "(repository_id, delivery_id, payload_sha256, event_name, status) VALUES (?, ?, ?, ?, 'PROCESSING') "
                + "ON CONFLICT DO NOTHING", id, delivery, digest, event);
        if (inserted == 0) {
            List<String> byDelivery = jdbc.query("SELECT payload_sha256 FROM github_webhook_receipts "
                    + "WHERE repository_id = ? AND delivery_id = ?", (rs, n) -> rs.getString(1), id, delivery);
            if (!byDelivery.isEmpty() && !byDelivery.get(0).equals(digest))
                throw new WebhookFailure(409, "WEBHOOK_DELIVERY_CONFLICT");
            Integer completed = jdbc.queryForObject("SELECT COUNT(*) FROM github_webhook_receipts "
                    + "WHERE repository_id = ? AND payload_sha256 = ? AND status = 'COMPLETED'", Integer.class, id, digest);
            if (completed == null || completed != 1) throw new WebhookFailure(503, "WEBHOOK_UNAVAILABLE");
            return false;
        }
        return true;
    }

    private void completeReceipt(UUID id, UUID workspace, String url, String delivery, String event,
                                 GitWebhookIngestion.Plan plan, CiWorkflowIngestion.Attempt attempt) {
        if (event.equals("workflow_run")) workflows.persist(id, workspace, attempt);
        else ingestion.persist(id, workspace, url, plan);
        jdbc.update("UPDATE github_webhook_receipts SET status = 'COMPLETED', completed_at = CURRENT_TIMESTAMP, "
                + "updated_at = CURRENT_TIMESTAMP WHERE repository_id = ? AND delivery_id = ?", id, delivery);
    }

    private void recordAttemptSafely(Binding expected, UUID id, String delivery, String event, String outcome) {
        try {
            attempts.executeWithoutResult(status -> {
                writeFence.require(expected.workspaceId());
                List<Binding> rows = manualBindings(id, true);
                if (rows.size() == 1 && rows.getFirst().revision() == expected.revision()
                        && rows.getFirst().workspaceId().equals(expected.workspaceId())) {
                    recordAttempt(id, delivery, event, outcome);
                }
            });
            metrics.counter("devflow.gitci.webhook.attempts", "outcome", outcome.toLowerCase(java.util.Locale.ROOT))
                    .increment();
        } catch (RuntimeException ex) {
            // Health is best effort: it must never turn a failed delivery into a different response.
            metrics.counter("devflow.gitci.webhook.attempts", "outcome", "record_failed").increment();
            log.warn("GitHub webhook delivery attempt could not be recorded repositoryId={} outcome={} "
                    + "exceptionType={}", id, outcome, ex.getClass().getSimpleName());
        }
    }

    private void recordAppAttemptSafely(AppBinding expected, String delivery, String event, String outcome) {
        try {
            attempts.executeWithoutResult(status -> {
                limitLocks(jdbc);
                writeFence.require(expected.workspaceId());
                List<AppBinding> rows = jdbc.query("""
                        SELECT id, workspace_id, repository_url, binding_revision, installation_id, remote_repo_id
                        FROM repositories
                        WHERE id=? AND workspace_id=? AND provider='GITHUB' AND connection_mode='APP'
                          AND installation_id=? AND remote_repo_id=? AND binding_revision=?
                        FOR UPDATE
                        """, (rs, n) -> new AppBinding(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getString(6)),
                        expected.id(), expected.workspaceId(), expected.installationId(),
                        expected.remoteId(), expected.revision());
                if (rows.size() == 1 && rows.getFirst().equals(expected)) {
                    recordAttempt(expected.id(), delivery, event, outcome);
                }
            });
            metrics.counter("devflow.gitci.app.webhook.attempts", "outcome",
                    outcome.toLowerCase(java.util.Locale.ROOT)).increment();
        } catch (RuntimeException ex) {
            metrics.counter("devflow.gitci.app.webhook.attempts", "outcome", "record_failed").increment();
            log.warn("GitHub App delivery attempt could not be recorded repositoryId={} outcome={} "
                    + "exceptionType={}", expected.id(), outcome, ex.getClass().getSimpleName());
        }
    }

    /**
     * Upserts one row per repository delivery. GitHub retries reuse the delivery id and therefore
     * never inflate the failure count.
     */
    private void recordAttempt(UUID id, String delivery, String event, String outcome) {
        if (delivery == null || !delivery.matches("[A-Za-z0-9-]{1,128}")
                || event == null || !event.matches("[a-z0-9_]{1,64}")) return;
        jdbc.update("INSERT INTO github_webhook_delivery_attempts "
                        + "(repository_id, delivery_id, event_name, outcome) VALUES (?, ?, ?, ?) "
                        + "ON CONFLICT (repository_id, delivery_id) DO UPDATE SET outcome = EXCLUDED.outcome, "
                        + "event_name = EXCLUDED.event_name, occurred_at = CURRENT_TIMESTAMP",
                id, delivery, event, outcome);
    }

    JsonNode parse(byte[] body) {
        try {
            if (body.length == 0 || (body.length >= 3 && body[0] == (byte) 0xef
                    && body[1] == (byte) 0xbb && body[2] == (byte) 0xbf)) throw new IllegalArgumentException();
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString();
            JsonNode result = mapper.readTree(text);
            if (result == null || !result.isObject()) throw new IllegalArgumentException();
            return result;
        } catch (Exception ex) {
            throw new WebhookFailure(400, "WEBHOOK_INVALID_PAYLOAD");
        }
    }

    private static Instant toInstant(java.sql.Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private record Binding(UUID workspaceId, String provider, String remoteId, String reference, String url,
                           UUID boardId, String name, String ciphertext, String previousCiphertext,
                           Instant previousValidUntil, boolean pingRequired, long revision) {
        boolean sameConnection(Binding other, String providerRepositoryId) {
            return workspaceId.equals(other.workspaceId) && provider.equals(other.provider)
                    && name.equals(other.name) && revision == other.revision
                    && java.util.Objects.equals(ciphertext, other.ciphertext)
                    && (remoteId == null || remoteId.equals(providerRepositoryId))
                    && (remoteId == null || remoteId.equals(other.remoteId));
        }
    }

    private record KeyMaterial(String current, String previous, Instant previousValidUntil) { }
}