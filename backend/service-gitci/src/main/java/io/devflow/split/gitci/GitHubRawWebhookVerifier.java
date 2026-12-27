package io.devflow.split.gitci;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

/**
 * T-085 D5 Task 7.1/7.2: Raw-bytes GitHub webhook HMAC-SHA256 verifier using the canonical
 * {@code RepositorySecretCipher} AES-GCM envelope format ({@code v1:<keyVersion>:<b64url>}).
 *
 * <p>Verifies headers, content-type, payload size, constant-time HMAC over exact raw bytes
 * (current secret + non-expired previous secret), strict JSON syntax, and {@code repository.id}
 * match against the bound repository before any domain write occurs.
 */
public final class GitHubRawWebhookVerifier {

    public static final int DEFAULT_MAX_BODY_BYTES = 1 << 20;
    private static final Pattern DELIVERY_ID_PATTERN = Pattern.compile("^[A-Za-z0-9-]{1,128}$");
    private static final Pattern EVENT_NAME_PATTERN = Pattern.compile("^[a-z0-9_]{1,64}$");
    private static final Pattern SIGNATURE_PATTERN = Pattern.compile("^sha256=[0-9a-f]{64}$");
    private static final ObjectMapper STRICT_MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final DataSource gitciDataSource;
    private final byte[] aes256Key;
    private final int maxBodyBytes;

    public record VerifiedRepository(
            UUID repositoryId,
            UUID workspaceId,
            UUID boardId,
            /** Null until a signed ping supplies it. */
            String remoteRepoId,
            String repoName,
            Instant connectionUpdatedAt) {
    }

    public record VerificationResult(
            boolean ok,
            int httpStatus,
            String problemCode,
            String detail,
            VerifiedRepository repository,
            JsonNode payload,
            String payloadSha256,
            boolean signed) {

        /** The sender is unknown. */
        static VerificationResult fail(int status, String code, String detail) {
            return new VerificationResult(false, status, code, detail, null, null, null, false);
        }

        /** The signature is valid, but the request is not. */
        static VerificationResult invalid(int status, String code, String detail) {
            return new VerificationResult(false, status, code, detail, null, null, null, true);
        }

        static VerificationResult success(VerifiedRepository repo, JsonNode payload, String sha256) {
            return new VerificationResult(true, 200, null, null, repo, payload, sha256, true);
        }
    }

    public GitHubRawWebhookVerifier(DataSource gitciDataSource, byte[] aes256Key) {
        this(gitciDataSource, aes256Key, DEFAULT_MAX_BODY_BYTES);
    }

    public GitHubRawWebhookVerifier(DataSource gitciDataSource, byte[] aes256Key, int maxBodyBytes) {
        if (aes256Key == null || aes256Key.length != 32) {
            throw new IllegalArgumentException("32-byte AES-256 encryption key is required");
        }
        this.gitciDataSource = gitciDataSource;
        this.aes256Key = aes256Key.clone();
        this.maxBodyBytes = maxBodyBytes;
    }

    public VerificationResult verify(
            UUID repositoryId,
            String eventName,
            String deliveryId,
            String signature256,
            String contentType,
            byte[] rawBody,
            Instant now) throws SQLException {
        if (!isJsonMediaType(contentType)) {
            return VerificationResult.fail(415, "WEBHOOK_UNSUPPORTED_MEDIA",
                    "Content-Type must be application/json with an optional UTF-8 charset");
        }
        if (rawBody == null || rawBody.length == 0) {
            return VerificationResult.fail(400, "WEBHOOK_INVALID_PAYLOAD", "Webhook body is required");
        }
        if (rawBody.length > maxBodyBytes) {
            return VerificationResult.fail(413, "WEBHOOK_TOO_LARGE", "Webhook payload exceeds maximum size");
        }
        if (repositoryId == null || signature256 == null
                || !SIGNATURE_PATTERN.matcher(signature256.toLowerCase(Locale.ROOT)).matches()) {
            return VerificationResult.fail(401, "WEBHOOK_UNAUTHORIZED", "Webhook signature verification failed");
        }

        StoredRepositorySecrets repo = loadRepositorySecrets(repositoryId);
        if (repo == null || repo.currentCiphertext() == null) {
            return VerificationResult.fail(401, "WEBHOOK_UNAUTHORIZED", "Webhook signature verification failed");
        }

        boolean signatureValid = matchesSecret(repositoryId, repo.currentCiphertext(), rawBody, signature256);
        if (!signatureValid && repo.previousCiphertext() != null
                && repo.previousValidUntil() != null && now.isBefore(repo.previousValidUntil())) {
            signatureValid = matchesSecret(repositoryId, repo.previousCiphertext(), rawBody, signature256);
        }
        if (!signatureValid) {
            return VerificationResult.fail(401, "WEBHOOK_UNAUTHORIZED", "Webhook signature verification failed");
        }

        if (!hasValidHeaders(eventName, deliveryId)) {
            return VerificationResult.invalid(400, "WEBHOOK_INVALID_HEADER",
                    "Invalid X-GitHub-Event or X-GitHub-Delivery header");
        }
        JsonNode payload;
        try {
            payload = STRICT_MAPPER.readTree(rawBody);
        } catch (Exception ex) {
            return VerificationResult.invalid(400, "WEBHOOK_INVALID_PAYLOAD", "Malformed JSON webhook payload");
        }
        if (payload == null || !payload.isObject()) {
            return VerificationResult.invalid(400, "WEBHOOK_INVALID_PAYLOAD", "Webhook payload must be a JSON object");
        }

        JsonNode repoIdNode = payload.path("repository").path("id");
        // A new or reconnected repository has no GitHub ID yet. Only a signed ping may supply it.
        boolean expected = repoIdNode.isIntegralNumber() && repoIdNode.canConvertToLong() && repoIdNode.longValue() > 0
                && (repo.remoteRepoId() == null ? "ping".equals(eventName)
                        : Long.toString(repoIdNode.longValue()).equals(repo.remoteRepoId()));
        if (!expected) {
            return VerificationResult.invalid(401, "WEBHOOK_UNAUTHORIZED", "Webhook repository mismatch");
        }

        return VerificationResult.success(
                new VerifiedRepository(
                        repo.repositoryId(), repo.workspaceId(), repo.boardId(),
                        repo.remoteRepoId(), repo.repoName(), repo.connectionUpdatedAt()),
                payload,
                sha256Hex(rawBody));
    }

    static boolean hasValidHeaders(String eventName, String deliveryId) {
        return deliveryId != null && DELIVERY_ID_PATTERN.matcher(deliveryId).matches()
                && eventName != null && EVENT_NAME_PATTERN.matcher(eventName).matches();
    }

    private static boolean isJsonMediaType(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            MediaType type = MediaType.parseMediaType(contentType);
            return "application".equals(type.getType()) && "json".equals(type.getSubtype())
                    && (type.getCharset() == null || StandardCharsets.UTF_8.equals(type.getCharset()));
        } catch (InvalidMediaTypeException ex) {
            return false;
        }
    }

    private boolean matchesSecret(UUID repositoryId, String ciphertext, byte[] rawBody, String signatureHeader) {
        try {
            String plaintextSecret = GitCiOfflineBindingCommand.decryptCanonicalEnvelope(
                    repositoryId, ciphertext, aes256Key);
            String expected = signHmacSha256(rawBody, plaintextSecret);
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    signatureHeader.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static String signHmacSha256(byte[] rawBody, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal(rawBody));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256", ex);
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private record StoredRepositorySecrets(
            UUID repositoryId,
            UUID workspaceId,
            UUID boardId,
            String remoteRepoId,
            String repoName,
            String currentCiphertext,
            String previousCiphertext,
            Instant previousValidUntil,
            Instant connectionUpdatedAt) {
    }

    private StoredRepositorySecrets loadRepositorySecrets(UUID repositoryId) throws SQLException {
        try (Connection conn = gitciDataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("""
                        SELECT id, workspace_id, board_id, remote_repo_id, name,
                               webhook_secret_ciphertext, previous_webhook_secret_ciphertext, previous_secret_valid_until,
                               updated_at
                        FROM repositories
                        WHERE id = ? AND disconnected_at IS NULL
                        """)) {
            ps.setObject(1, repositoryId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Timestamp prevUntil = rs.getTimestamp(8);
                return new StoredRepositorySecrets(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getString(7),
                        prevUntil == null ? null : prevUntil.toInstant(),
                        rs.getTimestamp(9).toInstant());
            }
        }
    }
}
