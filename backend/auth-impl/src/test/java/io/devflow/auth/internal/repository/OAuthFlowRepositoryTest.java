package io.devflow.auth.internal.repository;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.OAuthFlowEntity;
import io.devflow.auth.internal.entity.OAuthIntent;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.UserIdentityEntity;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;

/** OAuth flow and identity persistence (T-049). */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OAuthFlowRepositoryTest {

    @Autowired
    private OAuthFlowRepository flowRepository;

    @Autowired
    private UserIdentityRepository identityRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TestEntityManager entityManager;

    private final Instant now = Instant.parse("2026-12-01T10:00:00Z");

    @Test
    @DisplayName("A live flow is consumed exactly once; an expired one never")
    void consumeIsSingleUseAndRespectsExpiry() {
        OAuthFlowEntity live = flow("a", now.plus(Duration.ofMinutes(10)));
        OAuthFlowEntity expired = flow("b", now.minusSeconds(1));

        assertThat(flowRepository.consume(live.getId(), now)).isEqualTo(1);
        assertThat(flowRepository.consume(live.getId(), now)).isZero();
        assertThat(flowRepository.consume(expired.getId(), now)).isZero();
        // The PKCE verifier is forgotten once the flow is consumed.
        assertThat(flowRepository.findByStateHash(hash("a")).orElseThrow().getCodeVerifier()).isEqualTo("-");
    }

    @Test
    @DisplayName("Purge removes flows expired or consumed before the cutoff and keeps live ones")
    void purgeRemovesOnlyStaleFlows() {
        OAuthFlowEntity live = flow("live", now.plus(Duration.ofMinutes(10)));
        flow("expired", now.minus(Duration.ofHours(2)));
        OAuthFlowEntity consumed = flow("consumed", now.plus(Duration.ofMinutes(10)));
        flowRepository.consume(consumed.getId(), now.minus(Duration.ofHours(2)));

        int purged = flowRepository.deleteStaleFlows(now.minus(Duration.ofHours(1)));

        assertThat(purged).isEqualTo(2);
        assertThat(flowRepository.findAll()).extracting(OAuthFlowEntity::getId).containsExactly(live.getId());
    }

    @Test
    @DisplayName("Verified-email lookup and resolution by GitHub id use the user's own identity")
    void identityLookups() {
        UserEntity user = entityManager.persistAndFlush(new UserEntity("me@example.test", null, "Me"));
        UserIdentityEntity identity = new UserIdentityEntity(user, IdentityProvider.GITHUB, "4242", "me", now);
        identity.refresh("me", List.of("work@example.test"), now);
        entityManager.persistAndFlush(identity);
        entityManager.clear();

        assertThat(identityRepository.hasVerifiedEmail(user.getId(), IdentityProvider.GITHUB, "work@example.test"))
                .isTrue();
        assertThat(identityRepository.hasVerifiedEmail(user.getId(), IdentityProvider.GITHUB, "other@example.test"))
                .isFalse();
        assertThat(identityRepository.findUserIdByProviderAndProviderUserId(IdentityProvider.GITHUB, "4242"))
                .contains(user.getId());
    }

    @Test
    @DisplayName("Deleting the user removes its identity, emails and flows")
    void userDeletionCascades() {
        UserEntity user = entityManager.persistAndFlush(new UserEntity("gone@example.test", null, "Gone"));
        UserIdentityEntity identity = new UserIdentityEntity(user, IdentityProvider.GITHUB, "99", "gone", now);
        identity.refresh("gone", List.of("gone@example.test"), now);
        entityManager.persistAndFlush(identity);
        entityManager.persistAndFlush(new OAuthFlowEntity(hash("link"), hash("bind"), OAuthIntent.LINK, user,
                "verifier", now.plus(Duration.ofMinutes(10))));
        entityManager.clear();

        userRepository.deleteAccount(user.getId());

        assertThat(identityRepository.count()).isZero();
        assertThat(flowRepository.count()).isZero();
        assertThat(entityManager.getEntityManager()
                .createNativeQuery("SELECT COUNT(*) FROM user_identity_emails").getSingleResult())
                .isEqualTo(0L);
    }

    private OAuthFlowEntity flow(String state, Instant expiresAt) {
        return entityManager.persistAndFlush(new OAuthFlowEntity(hash(state), hash("bind-" + state),
                OAuthIntent.LOGIN, null, "verifier-" + state, expiresAt));
    }

    private static String hash(String value) {
        String hex = Integer.toHexString(value.hashCode());
        return (hex + "0".repeat(64)).substring(0, 64);
    }
}
