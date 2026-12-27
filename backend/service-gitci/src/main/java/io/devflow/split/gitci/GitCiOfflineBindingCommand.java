package io.devflow.split.gitci;

import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;

/**
 * T-085 D4 Task 6.4: Offline owner-local fixture command for verified GitCI repository binding.
 *
 * <p>Uses the canonical {@code RepositorySecretCipher} envelope format:
 * {@code v1:<keyVersion>:<base64url-nopad(12-byte-nonce || ciphertext+16-byte-tag)>} with
 * {@code repositoryId} UTF-8 bytes as GCM AAD, verifies stored ownership on rerun, and keeps
 * signed webhook ingestion OFF until explicit post-verification enablement.
 */
public final class GitCiOfflineBindingCommand {

    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_VERSION = 1;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final DataSource gitciDataSource;
    private volatile boolean signedIngestionEnabled = false;

    public record GitCiBindingResult(
            UUID repositoryId,
            UUID workspaceId,
            UUID boardId,
            String remoteRepoId,
            boolean signedIngestionEnabled) {
    }

    public GitCiOfflineBindingCommand(DataSource gitciDataSource) {
        this.gitciDataSource = gitciDataSource;
    }

    public GitCiBindingResult execute(
            FixtureRunRequest request,
            UUID workspaceId,
            UUID boardId,
            String remoteRepoId,
            String repoName,
            String repoUrl,
            String plaintextWebhookSecret,
            byte[] aes256Key) throws SQLException {
        validateRequest(request);
        if (workspaceId == null || boardId == null || remoteRepoId == null || remoteRepoId.isBlank()) {
            throw new IllegalArgumentException("Verified workspaceId, boardId, and remoteRepoId are required");
        }
        if (plaintextWebhookSecret == null || plaintextWebhookSecret.isBlank()) {
            throw new IllegalArgumentException("Webhook secret is required");
        }
        if (aes256Key == null || aes256Key.length != 32) {
            throw new IllegalArgumentException("32-byte AES-256 encryption key is required");
        }

        String env = request.environment().name();
        String ver = request.fixtureVersion();
        String op = request.operatorId();
        String trimmedRemote = remoteRepoId.trim();
        String logicalKey = "repo:" + trimmedRemote;

        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT resource_id FROM split_fixture_idempotency
                        WHERE environment = ? AND fixture_version = ? AND logical_key = ?
                        """)) {
                    ps.setString(1, env);
                    ps.setString(2, ver);
                    ps.setString(3, logicalKey);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            UUID existingId = rs.getObject(1, UUID.class);
                            verifyStoredBinding(conn, existingId, workspaceId, boardId, trimmedRemote,
                                    plaintextWebhookSecret, aes256Key);
                            conn.commit();
                            return new GitCiBindingResult(
                                    existingId, workspaceId, boardId, trimmedRemote, signedIngestionEnabled);
                        }
                    }
                }

                UUID repositoryId = UUID.randomUUID();
                String ciphertext = encryptCanonicalEnvelope(repositoryId, plaintextWebhookSecret, aes256Key);
                if (!plaintextWebhookSecret.equals(decryptCanonicalEnvelope(repositoryId, ciphertext, aes256Key))) {
                    throw new IllegalStateException("Canonical webhook secret round-trip verification failed");
                }

                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO repositories (
                            id, workspace_id, provider, remote_repo_id, name, repository_url,
                            board_id, webhook_secret_ciphertext, webhook_secret_key_version
                        ) VALUES (?, ?, 'GITHUB', ?, ?, ?, ?, ?, ?)
                        """)) {
                    ps.setObject(1, repositoryId);
                    ps.setObject(2, workspaceId);
                    ps.setString(3, trimmedRemote);
                    ps.setString(4, repoName.trim());
                    ps.setString(5, repoUrl.trim());
                    ps.setObject(6, boardId);
                    ps.setString(7, ciphertext);
                    ps.setInt(8, KEY_VERSION);
                    ps.executeUpdate();
                }

                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO split_fixture_idempotency (
                            environment, fixture_version, logical_key, resource_id, resource_key, operator_id
                        ) VALUES (?, ?, ?, ?, ?, ?)
                        """)) {
                    ps.setString(1, env);
                    ps.setString(2, ver);
                    ps.setString(3, logicalKey);
                    ps.setObject(4, repositoryId);
                    ps.setString(5, trimmedRemote);
                    ps.setString(6, op);
                    ps.executeUpdate();
                }

                conn.commit();
                return new GitCiBindingResult(
                        repositoryId, workspaceId, boardId, trimmedRemote, signedIngestionEnabled);
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private static void verifyStoredBinding(
            Connection conn, UUID repositoryId, UUID expectedWorkspaceId, UUID expectedBoardId,
            String expectedRemoteId, String expectedSecret, byte[] key)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT workspace_id, board_id, remote_repo_id, webhook_secret_ciphertext
                FROM repositories WHERE id = ? FOR SHARE
                """)) {
            ps.setObject(1, repositoryId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("Fixture drift: stored repository missing for " + repositoryId);
                }
                UUID storedWs = rs.getObject(1, UUID.class);
                UUID storedBoard = rs.getObject(2, UUID.class);
                String storedRemote = rs.getString(3);
                if (!expectedWorkspaceId.equals(storedWs)
                        || !expectedBoardId.equals(storedBoard)
                        || !expectedRemoteId.equals(storedRemote)) {
                    throw new IllegalStateException("Fixture ownership conflict detected on repository " + repositoryId);
                }
                String decrypted;
                try {
                    decrypted = decryptCanonicalEnvelope(repositoryId, rs.getString(4), key);
                } catch (IllegalArgumentException | IllegalStateException ex) {
                    throw new IllegalStateException("Fixture webhook secret cannot be verified for repository " + repositoryId);
                }
                if (!expectedSecret.equals(decrypted)) {
                    throw new IllegalStateException("Fixture webhook secret drift detected on repository " + repositoryId);
                }
            }
        }
    }

    public boolean isSignedIngestionEnabled() {
        return signedIngestionEnabled;
    }

    public void enableSignedIngestionAfterVerification(boolean zeroSideEffectsVerified) {
        if (!zeroSideEffectsVerified) {
            throw new IllegalStateException("Cannot enable signed ingestion before fixture verification passes");
        }
        this.signedIngestionEnabled = true;
    }

    /**
     * Canonical {@code RepositorySecretCipher} format:
     * {@code v1:<keyVersion>:<base64url-nopad(nonce || ciphertext+tag)>} with {@code repositoryId} as GCM AAD.
     */
    public static String encryptCanonicalEnvelope(UUID repositoryId, String plaintext, byte[] key) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(repositoryId.toString().getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            ByteBuffer envelope = ByteBuffer.allocate(nonce.length + sealed.length);
            envelope.put(nonce).put(sealed);
            return "v1:" + KEY_VERSION + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(envelope.array());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to encrypt canonical repository webhook secret", ex);
        }
    }

    public static String decryptCanonicalEnvelope(UUID repositoryId, String envelope, byte[] key) {
        try {
            String[] parts = envelope.split(":", 3);
            if (parts.length != 3 || !"v1".equals(parts[0]) || Integer.parseInt(parts[1]) != KEY_VERSION) {
                throw new IllegalArgumentException("Unsupported secret envelope version");
            }
            byte[] raw = Base64.getUrlDecoder().decode(parts[2]);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(raw).equals(parts[2])) {
                throw new IllegalArgumentException("Non-canonical base64url encoding");
            }
            byte[] nonce = new byte[NONCE_BYTES];
            System.arraycopy(raw, 0, nonce, 0, NONCE_BYTES);
            byte[] sealed = new byte[raw.length - NONCE_BYTES];
            System.arraycopy(raw, NONCE_BYTES, sealed, 0, sealed.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(repositoryId.toString().getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(sealed), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to decrypt canonical repository webhook secret", ex);
        }
    }

    private static void validateRequest(FixtureRunRequest req) {
        if (req == null || !req.environment().isAllowedForFixtures()) {
            throw new IllegalStateException("Fixture refused: environment not allowed");
        }
        if (req.invocationMode() != FixtureInvocationMode.OFFLINE_OPERATOR_CLI) {
            throw new IllegalStateException("Fixture refused: only OFFLINE_OPERATOR_CLI is permitted");
        }
        if (req.clientSuppressionFlagPresent()) {
            throw new IllegalStateException("Fixture refused: client suppression flag is forbidden");
        }
        if (req.targetIdentifier().isBlank() || !req.allowlistedTargets().contains(req.targetIdentifier())) {
            throw new IllegalStateException("Fixture refused: target not in allowlist");
        }
        if (req.operatorId().isBlank() || req.fixtureVersion().isBlank()) {
            throw new IllegalArgumentException("Fixture refused: operatorId and fixtureVersion are required");
        }
    }
}
