package io.devflow.auth.internal;

import io.devflow.auth.internal.antiabuse.EmailDomainProperties;
import io.devflow.auth.internal.antiabuse.EmailDomainValidator;
import io.devflow.auth.internal.antiabuse.JndiMxLookup;
import io.devflow.auth.internal.antiabuse.TurnstileProperties;
import io.devflow.auth.internal.antiabuse.TurnstileService;
import io.devflow.auth.internal.entity.AccountDeletionAuditEntity;
import io.devflow.auth.internal.entity.MfaFactorEntity;
import io.devflow.auth.internal.entity.OAuthFlowEntity;
import io.devflow.auth.internal.entity.OAuthMobileCompletionEntity;
import io.devflow.auth.internal.entity.PersonalAccessTokenEntity;
import io.devflow.auth.internal.entity.RefreshTokenEntity;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.UserIdentityEntity;
import io.devflow.auth.internal.entity.VerificationTokenEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceErasureReceiptEntity;
import io.devflow.auth.internal.entity.WorkspaceInvitationEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.entity.WorkspaceSecurityAuditEventEntity;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.exception.GlobalExceptionHandler;
import io.devflow.auth.internal.mfa.MfaRestConfiguration;
import io.devflow.auth.internal.oauth.GitHubIdentityService;
import io.devflow.auth.internal.oauth.GitHubOAuthCallbackService;
import io.devflow.auth.internal.oauth.GitHubOAuthClient;
import io.devflow.auth.internal.oauth.GitHubOAuthProperties;
import io.devflow.auth.internal.oauth.GitHubOAuthStartupCheck;
import io.devflow.auth.internal.oauth.GitHubSignInService;
import io.devflow.auth.internal.oauth.MobileOAuthCompletionService;
import io.devflow.auth.internal.oauth.MobileOAuthProperties;
import io.devflow.auth.internal.oauth.OAuthFlowService;
import io.devflow.auth.internal.oauth.OAuthGrantService;
import io.devflow.auth.internal.passwordreset.PasswordResetEmailListener;
import io.devflow.auth.internal.passwordreset.PasswordResetEmailSender;
import io.devflow.auth.internal.passwordreset.PasswordResetProperties;
import io.devflow.auth.internal.pat.PersonalAccessTokenCodec;
import io.devflow.auth.internal.pat.PersonalAccessTokenProperties;
import io.devflow.auth.internal.repository.AccountDeletionAuditRepository;
import io.devflow.auth.internal.repository.MfaFactorRepository;
import io.devflow.auth.internal.repository.OAuthFlowRepository;
import io.devflow.auth.internal.repository.OAuthMobileCompletionRepository;
import io.devflow.auth.internal.repository.PersonalAccessTokenRepository;
import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.VerificationTokenRepository;
import io.devflow.auth.internal.repository.WorkspaceErasureReceiptRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.JwtProperties;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.RefreshTokenCleanupJob;
import io.devflow.auth.internal.security.SessionRevocationService;
import io.devflow.auth.internal.security.WebMvcConfig;
import io.devflow.auth.internal.support.AuthMailExecutor;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.AuthProfileProperties;
import io.devflow.auth.internal.verification.ExistingAccountEmailListener;
import io.devflow.auth.internal.verification.ExistingAccountEmailSender;
import io.devflow.auth.internal.verification.VerificationCleanupJob;
import io.devflow.auth.internal.verification.VerificationEmailListener;
import io.devflow.auth.internal.verification.VerificationEmailSender;
import io.devflow.auth.internal.verification.VerificationProperties;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import io.devflow.auth.internal.workspace.InvitationEmailListener;
import io.devflow.auth.internal.workspace.InvitationEmailSender;
import io.devflow.auth.internal.workspace.WorkspaceAccessService;
import io.devflow.auth.internal.workspace.WorkspaceAuditController;
import io.devflow.auth.internal.workspace.WorkspaceAuditService;
import io.devflow.auth.internal.workspace.WorkspaceAuditWriter;
import io.devflow.auth.internal.workspace.WorkspaceDeletionController;
import io.devflow.auth.internal.workspace.WorkspaceDeletionService;
import io.devflow.auth.internal.workspace.WorkspaceErasureReceiptCleanupJob;
import io.devflow.auth.internal.workspace.WorkspaceLifecycleLock;
import io.devflow.auth.internal.workspace.WorkspaceProperties;
import io.devflow.auth.internal.workspace.WorkspaceSettingsController;
import io.devflow.auth.internal.workspace.WorkspaceSettingsReadController;
import io.devflow.auth.internal.workspace.WorkspaceSettingsReader;
import io.devflow.auth.internal.workspace.WorkspaceSettingsService;
import io.devflow.common.config.JpaAuditingConfig;
import io.github.resilience4j.springboot3.circuitbreaker.autoconfigure.CircuitBreakerAutoConfiguration;
import io.github.resilience4j.springboot3.retry.autoconfigure.RetryAutoConfiguration;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

/** Split Auth allowlist. The comparison app continues to discover its own components. */
@Import({AuthController.class, AuthService.class, AuthMetrics.class, BrowserSessionController.class,
        BrowserSessionService.class, PasswordChangeService.class, WorkspaceSettingsReadController.class,
        WorkspaceSettingsReader.class, GitHubOAuthController.class, GitHubOAuthCallbackService.class,
        GitHubIdentityMutationController.class, GitHubOAuthClient.class, GitHubOAuthStartupCheck.class, GitHubIdentityService.class,
        OAuthFlowService.class, OAuthGrantService.class, MobileOAuthCompletionService.class,
        MfaRestConfiguration.class, JpaAuditingConfig.class, RateLimiterService.class, WebMvcConfig.class, GlobalExceptionHandler.class,
        TurnstileService.class, VerificationTokenGenerator.class, RefreshTokenCleanupJob.class,
        AccountLifecycleController.class, RegistrationService.class, PasswordResetService.class,
        SessionRevocationService.class, EmailDomainValidator.class, JndiMxLookup.class,
        AuthMailConfiguration.class, AuthMailExecutor.class,
        VerificationEmailSender.class, VerificationEmailListener.class,
        ExistingAccountEmailSender.class, ExistingAccountEmailListener.class,
        PasswordResetEmailSender.class, PasswordResetEmailListener.class, VerificationCleanupJob.class,
        // Also maps the closed member and ownership routes. The owner filter refuses them.
        WorkspaceController.class, WorkspaceService.class, WorkspaceInvitationService.class,
        WorkspaceSettingsController.class, WorkspaceSettingsService.class, WorkspaceAccessService.class,
        WorkspaceLifecycleLock.class, WorkspaceAuditWriter.class,
        WorkspaceAuditController.class, WorkspaceAuditService.class,
        WorkspaceDeletionController.class, WorkspaceDeletionService.class, WorkspaceErasureReceiptCleanupJob.class,
        AccountDeletionController.class, AccountDeletionService.class,
        InvitationEmailSender.class, InvitationEmailListener.class,
        PersonalAccessTokenController.class, PersonalAccessTokenService.class, PersonalAccessTokenCodec.class})
@ImportAutoConfiguration({HibernateJpaAutoConfiguration.class, AopAutoConfiguration.class,
        CircuitBreakerAutoConfiguration.class, RetryAutoConfiguration.class})
@EnableConfigurationProperties({JwtProperties.class, RateLimitProperties.class, AuthProfileProperties.class,
        TurnstileProperties.class, VerificationProperties.class, GitHubOAuthProperties.class,
        MobileOAuthProperties.class, PasswordResetProperties.class, EmailDomainProperties.class,
        WorkspaceProperties.class, PersonalAccessTokenProperties.class})
@EnableJpaRepositories(basePackageClasses = UserRepository.class,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = {
                UserRepository.class, UserIdentityRepository.class, WorkspaceRepository.class,
                WorkspaceMemberRepository.class, RefreshTokenRepository.class, VerificationTokenRepository.class,
                OAuthFlowRepository.class, OAuthMobileCompletionRepository.class, MfaFactorRepository.class,
                PersonalAccessTokenRepository.class,
                WorkspaceInvitationRepository.class, WorkspaceSecurityAuditEventRepository.class,
                WorkspaceErasureReceiptRepository.class, AccountDeletionAuditRepository.class
        }))
@EnableTransactionManagement(proxyTargetClass = true)
@EnableScheduling
public class AuthRestConfiguration {

    @FunctionalInterface
    public interface CommitDeadline {
        void requireOpen();
    }

    @Bean
    JpaTransactionManager transactionManager(EntityManagerFactory entities, CommitDeadline deadline) {
        var manager = new JpaTransactionManager(entities) {
            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                deadline.requireOpen();
                try {
                    super.doBegin(transaction, definition);
                } catch (CannotCreateTransactionException unavailable) {
                    throw new AuthProblemException(HttpStatus.SERVICE_UNAVAILABLE, "DATABASE_BUSY",
                            "The database is temporarily unavailable. Try again shortly.");
                }
            }

            @Override
            protected void prepareForCommit(DefaultTransactionStatus status) {
                if (!status.isNewTransaction()) {
                    return;
                }
                deadline.requireOpen();
                var session = EntityManagerFactoryUtils.getTransactionalEntityManager(entities);
                if (session != null && !status.isReadOnly()) {
                    try {
                        session.flush();
                    } catch (RuntimeException failure) {
                        throw DataAccessUtils.translateIfNecessary(failure, getJpaDialect());
                    }
                }
                // Flushing can wait for a row lock. Recheck before committing.
                deadline.requireOpen();
            }
        };
        manager.setDefaultTimeout(10);
        return manager;
    }

    @Bean
    TransactionTemplate authTransactionOperations(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }

    @Bean
    PersistenceManagedTypes authManagedEntities() {
        return PersistenceManagedTypes.of(Arrays.stream(new Class<?>[]{
                UserEntity.class, UserIdentityEntity.class, WorkspaceEntity.class, WorkspaceMemberEntity.class,
                RefreshTokenEntity.class, PersonalAccessTokenEntity.class, VerificationTokenEntity.class,
                OAuthFlowEntity.class, OAuthMobileCompletionEntity.class, MfaFactorEntity.class,
                WorkspaceInvitationEntity.class, WorkspaceSecurityAuditEventEntity.class,
                WorkspaceErasureReceiptEntity.class, AccountDeletionAuditEntity.class
        }).map(Class::getName).toArray(String[]::new));
    }

    @Bean
    HibernatePropertiesCustomizer authSchemaValidation() {
        return properties -> properties.put("hibernate.hbm2ddl.auto", "validate");
    }

    @Bean
    JdbcTemplate authJdbc(DataSource source) {
        var jdbc = new JdbcTemplate(source);
        jdbc.setQueryTimeout(2);
        return jdbc;
    }

    @Bean
    ThreadPoolTaskScheduler authTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("split-auth-cleanup-");
        return scheduler;
    }

    @Bean
    PasswordEncoder authPasswordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    RestClient.Builder authRestClient() {
        return RestClient.builder();
    }

    @Bean
    GitHubSignInService githubSignInService(UserRepository users, UserIdentityRepository identities,
                                           EmailDomainValidator emails, OAuthGrantService grants, Clock clock,
                                           GitHubOAuthProperties oauth, MobileOAuthProperties mobile) {
        if (!List.of("devflow://oauth/github/callback").equals(mobile.getAllowedRedirectUris())) {
            throw new IllegalStateException("Split Auth requires the registered DevFlow mobile OAuth redirect");
        }
        // The web link follows the monolith. The mobile link keeps the stricter rule it has had in the split.
        mobile.setLinkRequiresAccountEmail(true);
        return new GitHubSignInService(users, identities, emails, grants, clock, oauth);
    }
}
