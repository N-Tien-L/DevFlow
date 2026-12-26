package io.devflow.split.gitci;

import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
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
 * <p>Verifies board and remote repository IDs, encrypts the matching webhook secret with AES-256-GCM,
 * keeps signed webhook ingestion OFF until explicit post-verification enablement, and produces zero
 * imported git/CI data or outbox rows.
 */
public final class GitCiOfflineBindingCommand {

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
        String logicalKey = "repo:" + remoteRepoId.trim();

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
                            conn.commit();
                            return new GitCiBindingResult(
                                    existingId, workspaceId, boardId, remoteRepoId.trim(), signedIngestionEnabled);
                        }
                    }
                }

                String ciphertext = encryptSecret(plaintextWebhookSecret, aes256Key);
                UUID repositoryId;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO repositories (
                            workspace_id, provider, remote_repo_id, name, repository_url,
                            board_id, webhook_secret_ciphertext, webhook_secret_key_version
                        ) VALUES (?, 'GITHUB', ?, ?, ?, ?, ?, 1)
                        RETURNING id
                        """)) {
                    ps.setObject(1, workspaceId);
                    ps.setString(2, remoteRepoId.trim());
                    ps.setString(3, repoName.trim());
                    ps.setString(4, repoUrl.trim());
                    ps.setObject(5, boardId);
                    ps.setString(6, ciphertext);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        repositoryId = rs.getObject(1, UUID.class);
                    }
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
                    ps.setString(5, remoteRepoId.trim());
                    ps.setString(6, op);
                    ps.executeUpdate();
                }

                conn.commit();
                return new GitCiBindingResult(
                        repositoryId, workspaceId, boardId, remoteRepoId.trim(), signedIngestionEnabled);
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public boolean isSignedIngestionEnabled() {
        return signedIngestionEnabled;
    }

    /**
     * Enables signed webhook ingestion ONLY after all zero-side-effect fixture verification checks pass.
     */
    public void enableSignedIngestionAfterVerification(boolean zeroSideEffectsVerified) {
        if (!zeroSideEffectsVerified) {
            throw new IllegalStateException("Cannot enable signed ingestion before fixture verification passes");
        }
        this.signedIngestionEnabled = true;
    }

    private static String encryptSecret(String plaintext, byte[] key) {
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return "v1:" + Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(encrypted);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to encrypt webhook secret", ex);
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
