package io.devflow.split.fixture;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureKey;
import io.devflow.split.contract.fixture.FixtureParticipantManifest;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Deterministic ID-only bootstrap blueprint for Auth fixtures (design.md §6).
 *
 * <p>Never holds passwords, tokens, MFA secrets, refresh tokens, or session credentials.
 */
public record AuthBootstrapPlan(
        String environmentSlug,
        String targetIdentifier,
        String fixtureVersionKey,
        String operatorId,
        UUID operatorAuditId,
        UUID workspaceAId,
        UUID workspaceBId,
        UUID ownerUserId,
        UUID memberUserId,
        UUID outsiderUserId,
        UUID ownerMemberRowId,
        UUID memberMemberRowId,
        UUID outsiderMemberRowId,
        UUID ownerIdentityRowId,
        UUID memberIdentityRowId,
        UUID workspaceAAuditRowId,
        UUID workspaceBAuditRowId,
        String workspaceASlug,
        String workspaceBSlug,
        String ownerEmail,
        String memberEmail,
        String outsiderEmail,
        long ownerGitHubId,
        long memberGitHubId,
        String ownerGitHubLogin,
        String memberGitHubLogin,
        Map<FixtureKey, UUID> idempotencyKeys,
        String targetDigest,
        String versionDigest,
        String operatorDigest
) {
    public static final String STEP_WORKSPACE_A = "workspace-a";
    public static final String STEP_WORKSPACE_B = "workspace-b";
    public static final String STEP_USER_OWNER = "user-owner";
    public static final String STEP_USER_MEMBER = "user-member";
    public static final String STEP_USER_OUTSIDER = "user-outsider";
    public static final String STEP_GITHUB_OWNER = "github-owner";
    public static final String STEP_GITHUB_MEMBER = "github-member";

    /** Logical step order matching the documented bootstrap specification. */
    public static final List<String> LOGICAL_STEP_ORDER = List.of(
            STEP_WORKSPACE_A,
            STEP_WORKSPACE_B,
            STEP_USER_OWNER,
            STEP_USER_MEMBER,
            STEP_USER_OUTSIDER,
            STEP_GITHUB_OWNER,
            STEP_GITHUB_MEMBER
    );

    /**
     * Foreign-key-safe execution order for PostgreSQL ({@code workspaces.owner_id -> users.id},
     * {@code user_identities.user_id -> users.id}).
     */
    public static final List<String> JDBC_STEP_ORDER = List.of(
            STEP_USER_OWNER,
            STEP_USER_MEMBER,
            STEP_USER_OUTSIDER,
            STEP_WORKSPACE_A,
            STEP_WORKSPACE_B,
            STEP_GITHUB_OWNER,
            STEP_GITHUB_MEMBER
    );

    private static final long SYNTHETIC_GITHUB_ID_BASE = 900_000_000_000L;
    private static final long SYNTHETIC_GITHUB_ID_SPAN = 99_999_999_999L;
    private static final HexFormat HEX = HexFormat.of();

    public static AuthBootstrapPlan forRequest(FixtureRunRequest request) {
        return forRequest(request, System.getenv());
    }

    static AuthBootstrapPlan forRequest(FixtureRunRequest request, Map<String, String> environment) {
        String envSlug = request.environment().name().toLowerCase(Locale.ROOT);
        String target = request.targetIdentifier();
        String versionKey = request.fixtureVersion().toLowerCase(Locale.ROOT);
        String operatorId = request.operatorId();

        String targetScope = envSlug + "\0" + target;
        String versionScope = targetScope + "\0" + versionKey;

        String targetDigest = sha256Hex(targetScope);
        String versionDigest = sha256Hex(versionKey);
        String operatorDigest = sha256Hex(operatorId);
        String shortTarget = targetDigest.substring(0, 12);

        UUID workspaceAId = deriveUuid("entity:" + versionScope + ":" + STEP_WORKSPACE_A);
        UUID workspaceBId = deriveUuid("entity:" + versionScope + ":" + STEP_WORKSPACE_B);
        UUID ownerUserId = deriveUuid("entity:" + versionScope + ":" + STEP_USER_OWNER);
        UUID memberUserId = deriveUuid("entity:" + versionScope + ":" + STEP_USER_MEMBER);
        UUID outsiderUserId = deriveUuid("entity:" + versionScope + ":" + STEP_USER_OUTSIDER);
        UUID ownerIdentityRowId = deriveUuid("entity:" + versionScope + ":" + STEP_GITHUB_OWNER);
        UUID memberIdentityRowId = deriveUuid("entity:" + versionScope + ":" + STEP_GITHUB_MEMBER);

        UUID ownerMemberRowId = deriveUuid("member:" + versionScope + ":ws-a:owner");
        UUID memberMemberRowId = deriveUuid("member:" + versionScope + ":ws-a:member");
        UUID outsiderMemberRowId = deriveUuid("member:" + versionScope + ":ws-b:outsider");
        UUID workspaceAAuditRowId = deriveUuid("audit:" + versionScope + ":" + STEP_WORKSPACE_A);
        UUID workspaceBAuditRowId = deriveUuid("audit:" + versionScope + ":" + STEP_WORKSPACE_B);
        UUID operatorAuditId = deriveUuid("operator:" + operatorId);

        String configuredOwnerId = environment.get("FIXTURE_GITHUB_OWNER_ID");
        String configuredMemberId = environment.get("FIXTURE_GITHUB_MEMBER_ID");
        boolean localDefaults = request.environment() == FixtureEnvironment.LOCAL_ISOLATED
                && configuredOwnerId == null && configuredMemberId == null;
        long ownerGitHubId = localDefaults ? deriveSyntheticGitHubId("gh:" + targetScope + ":owner")
                : requireGitHubId(configuredOwnerId, "FIXTURE_GITHUB_OWNER_ID");
        long memberGitHubId = localDefaults ? deriveSyntheticGitHubId("gh:" + targetScope + ":member")
                : requireGitHubId(configuredMemberId, "FIXTURE_GITHUB_MEMBER_ID");
        if (memberGitHubId == ownerGitHubId) {
            if (!localDefaults) {
                throw new IllegalArgumentException("Fixture GitHub provider IDs must be distinct");
            }
            memberGitHubId = SYNTHETIC_GITHUB_ID_BASE + ((memberGitHubId - SYNTHETIC_GITHUB_ID_BASE + 1) % SYNTHETIC_GITHUB_ID_SPAN);
        }

        Map<FixtureKey, UUID> keys = new LinkedHashMap<>();
        keys.put(new FixtureKey(envSlug, versionKey, STEP_WORKSPACE_A), workspaceAId);
        keys.put(new FixtureKey(envSlug, versionKey, STEP_WORKSPACE_B), workspaceBId);
        keys.put(new FixtureKey(envSlug, versionKey, STEP_USER_OWNER), ownerUserId);
        keys.put(new FixtureKey(envSlug, versionKey, STEP_USER_MEMBER), memberUserId);
        keys.put(new FixtureKey(envSlug, versionKey, STEP_USER_OUTSIDER), outsiderUserId);
        keys.put(new FixtureKey(envSlug, versionKey, STEP_GITHUB_OWNER), ownerIdentityRowId);
        keys.put(new FixtureKey(envSlug, versionKey, STEP_GITHUB_MEMBER), memberIdentityRowId);

        return new AuthBootstrapPlan(
                envSlug,
                target,
                versionKey,
                operatorId,
                operatorAuditId,
                workspaceAId,
                workspaceBId,
                ownerUserId,
                memberUserId,
                outsiderUserId,
                ownerMemberRowId,
                memberMemberRowId,
                outsiderMemberRowId,
                ownerIdentityRowId,
                memberIdentityRowId,
                workspaceAAuditRowId,
                workspaceBAuditRowId,
                "fixture-ws-a-" + shortTarget,
                "fixture-ws-b-" + shortTarget,
                "owner+" + shortTarget + "@fixture.devflow.local",
                "member+" + shortTarget + "@fixture.devflow.local",
                "outsider+" + shortTarget + "@fixture.devflow.local",
                ownerGitHubId,
                memberGitHubId,
                "fixture-gh-owner-" + shortTarget,
                "fixture-gh-member-" + shortTarget,
                Map.copyOf(keys),
                targetDigest,
                versionDigest,
                operatorDigest
        );
    }

    private static long requireGitHubId(String value, String setting) {
        try {
            if (value != null && value.strip().matches("[1-9][0-9]*")) {
                return Long.parseLong(value.strip());
            }
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(setting + " must be a positive GitHub provider ID");
        }
        throw new IllegalArgumentException(setting + " must be a positive GitHub provider ID");
    }

    public FixtureParticipantManifest toManifest() {
        Map<UUID, Long> preboundGitHubIds = new LinkedHashMap<>();
        preboundGitHubIds.put(ownerUserId, ownerGitHubId);
        preboundGitHubIds.put(memberUserId, memberGitHubId);
        return new FixtureParticipantManifest(
                workspaceAId,
                workspaceBId,
                ownerUserId,
                memberUserId,
                outsiderUserId,
                Map.copyOf(preboundGitHubIds),
                idempotencyKeys,
                true,
                0,
                0,
                0
        );
    }

    /**
     * Privacy-safe, non-PII ownership claim string persisted in
     * {@code workspace_security_audit_events.changed_fields}.
     */
    public String auditClaimFields(String step) {
        return "fixture_bootstrap"
                + ",env=" + environmentSlug
                + ",step=" + step
                + ",target_digest=" + targetDigest
                + ",version_digest=" + versionDigest
                + ",operator_digest=" + operatorDigest;
    }

    public static String targetClaimKey(FixtureEnvironment environment, String targetIdentifier) {
        return environment.name().toLowerCase(Locale.ROOT) + ":" + targetIdentifier.toLowerCase(Locale.ROOT);
    }

    public static String normalizeStep(String step) {
        if (step == null || step.isBlank()) {
            return null;
        }
        return step.trim().toLowerCase(Locale.ROOT);
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", impossible);
        }
    }

    private static UUID deriveUuid(String seed) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(seed.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer = ByteBuffer.wrap(hash);
            long msb = buffer.getLong();
            long lsb = buffer.getLong();
            // Set RFC 4122 version 5 (name-based) and variant bits for clean canonical UUIDs.
            msb = (msb & 0xffffffffffff0fffL) | 0x0000000000005000L;
            lsb = (lsb & 0x3fffffffffffffffL) | 0x8000000000000000L;
            return new UUID(msb, lsb);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", impossible);
        }
    }

    private static long deriveSyntheticGitHubId(String seed) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(seed.getBytes(StandardCharsets.UTF_8));
            long raw = ByteBuffer.wrap(hash).getLong() & Long.MAX_VALUE;
            return SYNTHETIC_GITHUB_ID_BASE + (raw % SYNTHETIC_GITHUB_ID_SPAN);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", impossible);
        }
    }
}
