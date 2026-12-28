package io.devflow.auth.internal.oauth;

import io.devflow.auth.internal.antiabuse.EmailDomainValidator;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.UserIdentityEntity;
import io.devflow.auth.internal.entity.UserStatus;
import io.devflow.auth.internal.exception.EmailDomainRejectedException;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.support.InputSanitizer;
import io.devflow.auth.internal.support.LogMasking;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * What a successful GitHub round trip does to DevFlow accounts (T-049, design D4 and D6). Each method runs in one
 * transaction with no GitHub call inside it; the caller retries once on a unique-constraint race.
 */
@Service
public class GitHubSignInService {

    private static final Logger log = LoggerFactory.getLogger(GitHubSignInService.class);
    private static final int MAX_FULL_NAME = 255;

    private final UserRepository userRepository;
    private final UserIdentityRepository identityRepository;
    private final EmailDomainValidator emailDomainValidator;
    private final OAuthGrantService grantService;
    private final Clock clock;
    private final GitHubOAuthProperties properties;

    public GitHubSignInService(UserRepository userRepository, UserIdentityRepository identityRepository,
                               EmailDomainValidator emailDomainValidator, OAuthGrantService grantService,
                               Clock clock, GitHubOAuthProperties properties) {
        this.userRepository = userRepository;
        this.identityRepository = identityRepository;
        this.emailDomainValidator = emailDomainValidator;
        this.grantService = grantService;
        this.clock = clock;
        this.properties = properties;
    }

    /** Result of a LOGIN callback: the metric outcome and the raw handoff code for the SPA. */
    public record SignInResult(UUID userId, String outcome, String handoffCode) {
        @Override
        public String toString() {
            return "SignInResult[userId=" + userId + ", outcome=" + outcome + ", handoffCode=***]";
        }
    }

    /**
     * LOGIN (web): sign in the linked user, or create an ACTIVE password-less account; never links an existing account.
     *
     * @throws OAuthFailure {@code GITHUB_EMAIL_UNVERIFIED}, {@code EMAIL_DOMAIN_REJECTED},
     *                      {@code GITHUB_ACCOUNT_LINK_REQUIRED}
     */
    @Transactional(noRollbackFor = OAuthFailure.class)
    public SignInResult signIn(GitHubProfile profile, String handoffBinding) {
        return signInInternal(profile, false, handoffBinding);
    }

    /**
     * LOGIN (mobile PKCE): same account resolution as web, issuing an {@code OAUTH_MOBILE_HANDOFF} grant bound to
     * {@code pkceCodeChallenge}.
     */
    @Transactional(noRollbackFor = OAuthFailure.class)
    public SignInResult signInMobile(GitHubProfile profile, String pkceCodeChallenge) {
        return signInInternal(profile, true, pkceCodeChallenge);
    }

    private SignInResult signInInternal(GitHubProfile profile, boolean mobile, String bindingOrChallenge) {
        Instant now = clock.instant();

        // 1. The link, not the email, identifies a returning user.
        Optional<UserIdentityEntity> linked =
                identityRepository.findByProviderAndProviderUserId(IdentityProvider.GITHUB, profile.idAsString());
        if (properties.isRestrictedPrebindingOnly()
                && (profile.id() <= 0 || linked.filter(identity -> identity.getUser().isActive()).isEmpty())) {
            throw new OAuthFailure(OAuthFailure.LINK_REQUIRED, "link_required");
        }
        if (linked.isPresent()) {
            return signInLinked(linked.get(), profile, mobile, bindingOrChallenge, now);
        }

        // 2. A new account needs a verified email.
        String primary = profile.primaryVerifiedEmail();
        if (primary == null || profile.verifiedEmails().isEmpty()) {
            throw new OAuthFailure(OAuthFailure.EMAIL_UNVERIFIED, "email_unverified");
        }

        // 3. Never link silently: an existing active account may belong to whoever registered that address.
        List<UserEntity> existing = userRepository.findAllByEmailIn(profile.verifiedEmails());
        if (existing.stream().anyMatch(UserEntity::isActive)) {
            // A concurrent first sign-in with this GitHub account can commit between the two lookups.
            linked = identityRepository.findByProviderAndProviderUserId(IdentityProvider.GITHUB, profile.idAsString());
            if (linked.isPresent()) {
                return signInLinked(linked.get(), profile, mobile, bindingOrChallenge, now);
            }
            log.info("GitHub sign-in refused: a verified email ({}) belongs to an existing account",
                    LogMasking.maskEmail(existing.stream().filter(UserEntity::isActive).findFirst()
                            .map(UserEntity::getEmail).orElse(null)));
            throw new OAuthFailure(OAuthFailure.LINK_REQUIRED, "link_required");
        }

        // 5 (before 4, so a rejected domain deletes nothing). GitHub proved the mailbox: no MX lookup.
        if (isDisposable(primary)) {
            throw new OAuthFailure(OAuthFailure.EMAIL_DOMAIN_REJECTED, "email_domain_rejected");
        }

        // 4. A never-verified sign-up with the primary email is replaced: nobody proved ownership of it.
        existing.stream()
                .filter(user -> user.getStatus() == UserStatus.PENDING_VERIFICATION && primary.equals(user.getEmail()))
                .findFirst()
                .ifPresent(pending -> {
                    // Conditional: if the owner verified the address meanwhile, nothing is deleted, the insert below
                    // hits the unique email, and the caller's retry refuses with LINK_REQUIRED.
                    if (userRepository.deletePendingAccount(pending.getId()) == 1) {
                        log.info("Replaced never-verified sign-up {} with a GitHub account", pending.getId());
                    }
                });

        UserEntity user = new UserEntity(primary, null, displayName(profile), profile.avatarUrl());
        user.activate(now);
        user = userRepository.saveAndFlush(user);
        UserIdentityEntity identity = new UserIdentityEntity(user, IdentityProvider.GITHUB, profile.idAsString(),
                profile.login(), now);
        identity.refresh(profile.login(), profile.verifiedEmails(), now);
        identityRepository.saveAndFlush(identity);
        log.info("Created user {} ({}) from GitHub sign-in", user.getId(), LogMasking.maskEmail(primary));
        String code = mobile
                ? grantService.issueMobileHandoff(user, bindingOrChallenge)
                : grantService.issueHandoff(user, bindingOrChallenge);
        return new SignInResult(user.getId(), "created", code);
    }

    private SignInResult signInLinked(UserIdentityEntity identity, GitHubProfile profile, boolean mobile,
                                      String bindingOrChallenge, Instant now) {
        identity.refresh(profile.login(), profile.verifiedEmails(), now);
        UserEntity user = identity.getUser();
        log.info("User {} signed in with GitHub", user.getId());
        String code = mobile
                ? grantService.issueMobileHandoff(user, bindingOrChallenge)
                : grantService.issueHandoff(user, bindingOrChallenge);
        return new SignInResult(user.getId(), "signed_in", code);
    }

    /**
     * LINK: attaches the GitHub account to the signed-in user who started the flow.
     *
     * @param requireAccountEmail also refuse a GitHub account without the user's email among its verified ones
     * @throws OAuthFailure {@code GITHUB_ALREADY_LINKED}, {@code GITHUB_IDENTITY_IN_USE},
     *                      {@code GITHUB_EMAIL_UNVERIFIED}
     */
    @Transactional(noRollbackFor = OAuthFailure.class)
    public void link(UUID userId, GitHubProfile profile, boolean requireAccountEmail) {
        Instant now = clock.instant();
        UserEntity user = userRepository.findByIdForUpdate(userId).orElseThrow(OAuthFailure::stateInvalid);

        Optional<UserIdentityEntity> byGitHub =
                identityRepository.findByProviderAndProviderUserId(IdentityProvider.GITHUB, profile.idAsString());
        if (byGitHub.isPresent() && !byGitHub.get().getUser().getId().equals(userId)) {
            throw new OAuthFailure(OAuthFailure.IDENTITY_IN_USE, "identity_in_use");
        }
        Optional<UserIdentityEntity> own = identityRepository.findByUserIdAndProvider(userId, IdentityProvider.GITHUB);
        if (own.isPresent()) {
            if (own.get().getProviderUserId().equals(profile.idAsString())) {
                // Same account linked again (e.g. a second tab): just refresh the snapshot.
                own.get().refresh(profile.login(), profile.verifiedEmails(), now);
                return;
            }
            throw new OAuthFailure(OAuthFailure.ALREADY_LINKED, "already_linked");
        }

        // Mobile links in the split only: a stolen session must not add a stranger's GitHub account as a login.
        if ((requireAccountEmail || properties.isRestrictedPrebindingOnly())
                && !profile.verifiedEmails().contains(InputSanitizer.normalizeEmail(user.getEmail()))) {
            throw new OAuthFailure(OAuthFailure.EMAIL_UNVERIFIED, "email_unverified");
        }

        UserIdentityEntity identity = new UserIdentityEntity(user, IdentityProvider.GITHUB, profile.idAsString(),
                profile.login(), now);
        identity.refresh(profile.login(), profile.verifiedEmails(), now);
        identityRepository.saveAndFlush(identity);
        if ((user.getAvatarUrl() == null || user.getAvatarUrl().isBlank())
                && profile.avatarUrl() != null && !profile.avatarUrl().isBlank()) {
            user.setAvatarUrl(profile.avatarUrl());
        }
        log.info("User {} linked a GitHub account", userId);
    }

    /**
     * REAUTH: issues a re-authentication grant if the GitHub account is the one linked to the user.
     *
     * @throws OAuthFailure {@code REAUTHENTICATION_FAILED}
     */
    @Transactional(noRollbackFor = OAuthFailure.class)
    public String reauthenticate(UUID userId, GitHubProfile profile) {
        UserIdentityEntity identity = identityRepository.findByUserIdAndProvider(userId, IdentityProvider.GITHUB)
                .filter(own -> own.getProviderUserId().equals(profile.idAsString()))
                .orElseThrow(() -> new OAuthFailure(OAuthFailure.REAUTHENTICATION_FAILED, "reauthentication_failed"));
        identity.refresh(profile.login(), profile.verifiedEmails(), clock.instant());
        return grantService.issueReauth(identity.getUser());
    }

    /** A domain IDN cannot encode (empty or over-long label) is refused like a disposable one. */
    private boolean isDisposable(String email) {
        try {
            return emailDomainValidator.isDisposable(email);
        } catch (EmailDomainRejectedException malformed) {
            return true;
        }
    }

    private static String displayName(GitHubProfile profile) {
        String name = InputSanitizer.sanitizeDisplayName(profile.name());
        if (!StringUtils.hasText(name)) {
            name = profile.login();
        }
        return name.length() > MAX_FULL_NAME ? name.substring(0, MAX_FULL_NAME) : name;
    }
}
