package io.devflow.split.auth;

import static io.devflow.split.contract.auth.AuthDecisionStatus.*;
import static io.devflow.split.contract.auth.CredentialKind.*;
import static io.devflow.split.contract.auth.InternalCallerOperation.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.internal.pat.PersonalAccessTokenCodec;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.route.RouteTransport;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class SplitAuthJdbcSessionVerifierTest {
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static final Instant NOW = Instant.parse("2026-12-25T04:05:06Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Duration GRACE = Duration.ofSeconds(30);
    private static final PersonalAccessTokenCodec PAT_CODEC =
            new PersonalAccessTokenCodec(new VerificationTokenGenerator());

    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;

    private UUID owner;
    private UUID otherUser;
    private AsymmetricSplitJwtVerifier jwt;
    private LiveInternalAuthDecisionService decisions;

    @BeforeAll
    static void startDatabase() {
        POSTGRES.start();
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Flyway.configure().dataSource(dataSource).defaultSchema("history").load().migrate();
    }

    @AfterAll
    static void stopDatabase() {
        POSTGRES.stop();
    }

    @BeforeEach
    void setUp() throws Exception {
        owner = insertUser("ACTIVE");
        otherUser = insertUser("ACTIVE");
        jwt = new AsymmetricSplitJwtVerifier(CLOCK, "jdbc-test", KeyPairGenerator.getInstance("Ed25519").generateKeyPair());
        decisions = new LiveInternalAuthDecisionService(jwt, new SplitAuthJdbcSessionVerifier(dataSource, GRACE, Set.of(owner)),
                () -> true, CLOCK);
    }

    @Test
    void singleFamilyRevocationIsImmediateAndScopedToTheOwner() {
        UUID family = insertFamily(owner, null);
        UUID otherFamily = insertFamily(owner, null);
        String token = issue(owner, family, 2);
        String otherToken = issue(owner, otherFamily, 2);
        assertThat(verifySession(token).status()).isEqualTo(ALLOW);

        decisions.revokeSessionFamily(otherUser, family);
        assertThat(verifySession(token).status()).isEqualTo(ALLOW);

        decisions.revokeSessionFamily(owner, family);
        assertThat(verifySession(token).problemCode()).isEqualTo(AuthDecisionResponse.CODE_SESSION_REVOKED);
        assertThat(verifySession(otherToken).status()).isEqualTo(ALLOW);
    }

    @Test
    void revokeAllTakesEffectAcrossExistingDecisionsAndLeavesOtherUsersLive() {
        String first = issue(owner, insertFamily(owner, null), 2);
        String second = issue(owner, insertFamily(owner, null), 2);
        String other = issue(otherUser, insertFamily(otherUser, null), 2);
        AuthDecisionResponse initial = verifySession(first);
        assertThat(initial.status()).isEqualTo(ALLOW);
        assertThat(initial.cacheable()).isFalse();
        assertThat(initial.expiresAt()).isEqualTo(NOW.plusSeconds(2));
        assertThat(verifySession(second).status()).isEqualTo(ALLOW);

        decisions.revokeAllUserSessions(owner);
        assertThat(verifySession(first).status()).isEqualTo(DENY_REVOKED);
        assertThat(verifySession(second).status()).isEqualTo(DENY_REVOKED);
        assertThat(verifySession(other).status()).isEqualTo(ALLOW);
    }

    @Test
    void passwordChangeTokenVersionTakesEffectWithNoCacheLag() {
        String token = issue(owner, insertFamily(owner, null), 2);
        assertThat(verifySession(token).status()).isEqualTo(ALLOW);
        jdbc.update("UPDATE public.users SET token_version = 3 WHERE id = ?", owner);
        assertThat(verifySession(token).status()).isEqualTo(DENY_REVOKED);
    }

    @Test
    void revokeOthersLeavesOnlyTheCallerFamilyLive() {
        UUID retained = insertFamily(owner, null);
        String current = issue(owner, retained, 2);
        String other = issue(owner, insertFamily(owner, null), 2);
        assertThat(verifySession(other).status()).isEqualTo(ALLOW);
        jdbc.update("UPDATE public.refresh_tokens SET revoked_at = ? WHERE user_id = ? AND family_id <> ?",
                utc(NOW), owner, retained);
        assertThat(verifySession(other).status()).isEqualTo(DENY_REVOKED);
        assertThat(verifySession(current).status()).isEqualTo(ALLOW);
    }

    @Test
    void recognizesOnlyUnexpiredRefreshTokensWithinRotationGrace() {
        UUID recent = insertFamily(owner, NOW.minus(GRACE));
        UUID old = insertFamily(owner, NOW.minus(GRACE).minusSeconds(1));
        assertThat(verifySession(issue(owner, recent, 2)).status()).isEqualTo(ALLOW);
        assertThat(verifySession(issue(owner, old, 2)).status()).isEqualTo(DENY_REVOKED);

        jdbc.update("UPDATE public.refresh_tokens SET expires_at = ? WHERE family_id = ?", utc(NOW), recent);
        assertThat(verifySession(issue(owner, recent, 2)).status()).isEqualTo(DENY_REVOKED);
    }

    @Test
    void aValidSignatureCannotSupplySomebodyElsesFamilyOrAnInactiveAccount() {
        UUID family = insertFamily(owner, null);
        assertThat(verifySession(issue(otherUser, family, 2)).status()).isEqualTo(DENY_REVOKED);
        assertThat(verifySession(issue(owner, UUID.randomUUID(), 2)).status()).isEqualTo(DENY_REVOKED);
        jdbc.update("UPDATE public.users SET status = 'PENDING_VERIFICATION' WHERE id = ?", owner);
        assertThat(verifySession(issue(owner, family, 2)).status()).isEqualTo(DENY_REVOKED);
    }

    @Test
    void membershipUsesVerifiedActorAndIsScopedToTheRequestedWorkspace() {
        UUID permitted = insertWorkspace(owner);
        UUID forbidden = insertWorkspace(otherUser);
        jdbc.update("INSERT INTO public.workspace_members (user_id, workspace_id) VALUES (?, ?)", owner, permitted);
        jdbc.update("INSERT INTO public.workspace_members (user_id, workspace_id) VALUES (?, ?)", otherUser, forbidden);
        String token = issue(owner, insertFamily(owner, null), 2);

        AuthDecisionRequest request = request("board", AUTH_CHECK_WRITE_ACCESS, RouteTransport.REST, ACCESS_JWT,
                token, permitted);
        AuthDecisionResponse allow = decisions.evaluate(request);
        assertThat(allow.status()).isEqualTo(ALLOW);
        assertThat(allow.actorUserId()).isEqualTo(owner);
        assertThat(allow.boundAssertionId()).isEqualTo(request.assertionId());
        assertThat(allow.boundCallerService()).isEqualTo("board");
        assertThat(allow.workspaceId()).isEqualTo(permitted);

        assertThat(decisions.evaluate(request("board", AUTH_CHECK_WRITE_ACCESS, RouteTransport.REST, ACCESS_JWT,
                token, forbidden)).status()).isEqualTo(DENY_FORBIDDEN);
        assertThat(decisions.evaluate(request("board", AUTH_CHECK_WRITE_ACCESS, RouteTransport.REST, ACCESS_JWT,
                token, null)).status()).isEqualTo(DENY_FORBIDDEN);
    }

    @Test
    void onlyActiveExactGitHubIdentityIsPreboundRegardlessOfEmail() {
        String email = jdbc.queryForObject("SELECT email FROM public.users WHERE id = ?", String.class, owner);
        long id = Math.max(1, UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE);
        jdbc.update("""
                INSERT INTO public.user_identities (user_id, provider, provider_user_id, linked_at)
                VALUES (?, 'GITHUB', ?, ?)
                """, owner, Long.toString(id), utc(NOW));

        assertThat(decisions.isPreboundOAuthIdentityAllowed(id, "unrelated@example.test")).isTrue();
        assertThat(decisions.isPreboundOAuthIdentityAllowed(-1, email)).isFalse();
        assertThat(decisions.isPreboundOAuthIdentityAllowed(id == 1 ? 2 : 1, email)).isFalse();
        jdbc.update("UPDATE public.users SET status = 'PENDING_VERIFICATION' WHERE id = ?", owner);
        assertThat(decisions.isPreboundOAuthIdentityAllowed(id, email)).isFalse();
    }

    @Test
    void mcpRequiresAnApprovedOwnerAndChecksDigestExpiryAndRevocationLive() {
        String valid = insertPat(owner, NOW.plusSeconds(60));
        String expired = insertPat(owner, NOW);
        String unapproved = insertPat(otherUser, NOW.plusSeconds(60));
        AuthDecisionResponse before = verifyPat(valid);
        assertThat(before.status()).isEqualTo(ALLOW);
        assertThat(before.actorUserId()).isEqualTo(owner);
        assertThat(before.sessionId()).isNull();
        String invalidSecret = valid.substring(0, 16) + (valid.substring(16).equals("z".repeat(43))
                ? "y".repeat(43) : "z".repeat(43));
        assertThat(verifyPat(invalidSecret).status()).isEqualTo(DENY_INVALID_IDENTITY);
        assertThat(verifyPat(expired).status()).isEqualTo(DENY_INVALID_IDENTITY);
        assertThat(verifyPat(unapproved).status()).isEqualTo(DENY_INVALID_IDENTITY);
        jdbc.update("UPDATE public.personal_access_tokens SET revoked_at = ? WHERE token_prefix = ?",
                utc(NOW), PAT_CODEC.publicPrefix(valid).orElseThrow());
        assertThat(verifyPat(valid).status()).isEqualTo(DENY_INVALID_IDENTITY);
    }

    private AuthDecisionResponse verifySession(String token) {
        return decisions.evaluate(request("gateway", AUTH_VERIFY_SESSION, RouteTransport.REST, ACCESS_JWT, token, null));
    }

    private AuthDecisionResponse verifyPat(String token) {
        return decisions.evaluate(request("ai", AUTH_VERIFY_PAT_MCP, RouteTransport.MCP, PERSONAL_ACCESS_TOKEN, token, null));
    }

    private String issue(UUID user, UUID sid, int version) {
        return jwt.issueAccessToken(user, null, version, sid, NOW);
    }

    private static UUID insertUser(String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO public.users (id, email, full_name, status, token_version) VALUES (?, ?, ?, ?, 2)",
                id, id + "@example.test", "Test actor", status);
        return id;
    }

    private static UUID insertFamily(UUID userId, Instant usedAt) {
        UUID family = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.refresh_tokens
                    (id, family_id, user_id, created_at, expires_at, used_at, session_token_version)
                VALUES (?, ?, ?, ?, ?, ?, 2)
                """, UUID.randomUUID(), family, userId, utc(NOW.minusSeconds(60)), utc(NOW.plusSeconds(60)),
                usedAt == null ? null : utc(usedAt));
        return family;
    }

    private static UUID insertWorkspace(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO public.workspaces (id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                id, "Test workspace", id.toString(), owner);
        return id;
    }

    private static String insertPat(UUID userId, Instant expiresAt) {
        PersonalAccessTokenCodec.GeneratedToken token = PAT_CODEC.generate();
        jdbc.update("""
                INSERT INTO public.personal_access_tokens (user_id, name, token_prefix, token_hash, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, userId, "Test PAT", token.publicPrefix(), token.hash(), utc(NOW.minusSeconds(60)), utc(expiresAt));
        return token.raw();
    }

    private static OffsetDateTime utc(Instant now) {
        return now.atOffset(ZoneOffset.UTC);
    }

    private static AuthDecisionRequest request(String caller, InternalCallerOperation operation, RouteTransport transport,
                                               CredentialKind kind, String credential, UUID workspace) {
        return new AuthDecisionRequest(caller, operation, transport, kind, credential, workspace, "test",
                UUID.randomUUID(), NOW, NOW.plusSeconds(2), false);
    }
}
