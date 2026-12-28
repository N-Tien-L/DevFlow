package io.devflow.auth.internal.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import io.devflow.auth.internal.antiabuse.EmailDomainValidator;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.UserIdentityEntity;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.VerificationTokenRepository;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class RestrictedGitHubSignInTest {
    private static final Instant NOW = Instant.parse("2026-12-25T04:05:06Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String EMAIL = "oauth-prebound@example.test";
    private static final long GITHUB_ID = 424242;

    @Autowired private UserRepository users;
    @Autowired private UserIdentityRepository identities;
    @Autowired private VerificationTokenRepository tokens;

    private final GitHubOAuthProperties properties = new GitHubOAuthProperties();
    private final EmailDomainValidator emailValidator = mock(EmailDomainValidator.class);
    private OAuthGrantService grants;
    private GitHubSignInService signIn;

    @BeforeEach
    void setUp() {
        grants = new OAuthGrantService(tokens, new VerificationTokenGenerator(), properties, CLOCK);
        signIn = new GitHubSignInService(users, identities, emailValidator, grants, CLOCK, properties);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restrictedSignInRefusesMatchingEmailWithADifferentGitHubId(boolean mobile) {
        properties.setRestrictedPrebindingOnly(true);
        link(user(true), GITHUB_ID + 1);
        long grantsBefore = tokens.count();
        long identitiesBefore = identities.count();
        assertRestrictedDenial(mobile);
        assertThat(tokens.count()).isEqualTo(grantsBefore);
        assertThat(identities.count()).isEqualTo(identitiesBefore);
        verifyNoInteractions(emailValidator);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restrictedSignInRefusesAutoProvisioningAndLeavesUnverifiedSignupInPlace(boolean mobile) {
        properties.setRestrictedPrebindingOnly(true);
        long usersBefore = users.count();
        assertRestrictedDenial(mobile);
        assertThat(users.count()).isEqualTo(usersBefore);
        UserEntity pending = user(false);
        assertRestrictedDenial(mobile);
        assertThat(users.findByEmail(EMAIL).orElseThrow().getId()).isEqualTo(pending.getId());
        verifyNoInteractions(emailValidator);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restrictedSignInRefusesLinkedButInactiveAccountBeforeRefreshingIdentity(boolean mobile) {
        properties.setRestrictedPrebindingOnly(true);
        UserIdentityEntity identity = link(user(false), GITHUB_ID);
        assertRestrictedDenial(mobile);
        assertThat(identity.getLastSignInAt()).isNull();
        assertThat(identity.getUser().isActive()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restrictedSignInPermitsAnActiveExactPrebinding(boolean mobile) {
        properties.setRestrictedPrebindingOnly(true);
        UserEntity owner = user(true);
        link(owner, GITHUB_ID);
        GitHubProfile differentEmail = new GitHubProfile(GITHUB_ID, "github-user", "GitHub User", null,
                List.of("other@example.test"), "other@example.test");
        GitHubSignInService.SignInResult result = signIn(differentEmail, mobile, "binding");
        assertThat(result.outcome()).isEqualTo("signed_in");
        assertThat(grants.findHandoffOwner(result.handoffCode(), "binding", mobile)).contains(owner.getId());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void monolithDefaultStillCreatesAnActiveAccount(boolean mobile) {
        assertThat(properties.isRestrictedPrebindingOnly()).isFalse();
        GitHubSignInService.SignInResult result = signIn(profile(), mobile, "binding");
        assertThat(result.outcome()).isEqualTo("created");
        assertThat(users.findById(result.userId()).orElseThrow().isActive()).isTrue();
        assertThat(identities.findByProviderAndProviderUserId(IdentityProvider.GITHUB, Long.toString(GITHUB_ID)))
                .isPresent();
    }

    /** The other sign-in commits after this one looked for the identity and before it looks for the email. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aConcurrentFirstSignInWithTheSameGitHubAccountSignsIn(boolean mobile) {
        UserEntity owner = user(true);
        link(owner, GITHUB_ID);
        UserIdentityRepository racing = mock(UserIdentityRepository.class, delegatesTo(identities));
        doReturn(Optional.empty())
                .doAnswer(call -> identities.findByProviderAndProviderUserId(call.getArgument(0), call.getArgument(1)))
                .when(racing).findByProviderAndProviderUserId(IdentityProvider.GITHUB, Long.toString(GITHUB_ID));
        signIn = new GitHubSignInService(users, racing, emailValidator, grants, CLOCK, properties);

        GitHubSignInService.SignInResult result = signIn(profile(), mobile, "binding");

        assertThat(result.outcome()).isEqualTo("signed_in");
        assertThat(result.userId()).isEqualTo(owner.getId());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anActiveAccountWithTheEmailOfAnUnlinkedGitHubAccountIsStillRefused(boolean mobile) {
        link(user(true), GITHUB_ID + 1);
        assertRestrictedDenial(mobile);
    }

    @Test
    void preboundMobileGrantRequiresCorrectS256BindingAndCannotCrossChannelsOrReplay() {
        properties.setRestrictedPrebindingOnly(true);
        UserEntity owner = user(true);
        link(owner, GITHUB_ID);
        String verifier = "correct".repeat(7);
        String challenge = OAuthFlowService.challenge(verifier);
        String wrongChallenge = OAuthFlowService.challenge("different".repeat(6));
        String mobileCode = signIn.signInMobile(profile(), challenge).handoffCode();
        String webCode = signIn.signIn(profile(), challenge).handoffCode();

        assertThat(grants.findHandoffOwner(mobileCode, wrongChallenge, true)).isEmpty();
        assertThat(grants.findHandoffOwner(mobileCode, challenge, false)).isEmpty();
        assertThat(grants.findHandoffOwner(webCode, challenge, true)).isEmpty();
        assertThat(grants.consumeHandoff(mobileCode, wrongChallenge, owner.getId(), true)).isFalse();
        assertThat(grants.consumeHandoff(mobileCode, challenge, owner.getId(), false)).isFalse();
        assertThat(grants.consumeHandoff(mobileCode, challenge, owner.getId(), true)).isTrue();
        assertThat(grants.consumeHandoff(mobileCode, challenge, owner.getId(), true)).isFalse();
        assertThat(grants.consumeHandoff(webCode, challenge, owner.getId(), false)).isTrue();
    }

    private void assertRestrictedDenial(boolean mobile) {
        assertThatExceptionOfType(OAuthFailure.class)
                .isThrownBy(() -> signIn(profile(), mobile, "binding"))
                .withMessage(OAuthFailure.LINK_REQUIRED);
    }

    private GitHubSignInService.SignInResult signIn(GitHubProfile profile, boolean mobile, String binding) {
        return mobile ? signIn.signInMobile(profile, binding) : signIn.signIn(profile, binding);
    }

    private UserEntity user(boolean active) {
        UserEntity user = new UserEntity(EMAIL, null, "Prebound user");
        if (active) {
            user.activate(NOW);
        }
        return users.saveAndFlush(user);
    }

    private UserIdentityEntity link(UserEntity user, long id) {
        return identities.saveAndFlush(new UserIdentityEntity(user, IdentityProvider.GITHUB, Long.toString(id),
                "github-user", NOW));
    }

    private static GitHubProfile profile() {
        return new GitHubProfile(GITHUB_ID, "github-user", "GitHub User", null, List.of(EMAIL), EMAIL);
    }
}
