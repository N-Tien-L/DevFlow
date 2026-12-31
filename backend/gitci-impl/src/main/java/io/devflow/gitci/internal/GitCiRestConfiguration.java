package io.devflow.gitci.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Set;
import javax.sql.DataSource;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.DefaultTransactionStatus;

/** The authenticated split REST assembly. Private ingestion and relay run independently. */
@Import({GitCiReadController.class, GitHubRepositoryOnboardingController.class, TaskPullRequestController.class,
        GitCiReadControllerAdvice.class, GitCiReadService.class, TaskPullRequestService.class, GitCiTaskSummaryQuery.class,
        GitCiReadRateLimiter.class, WorkspaceWriteFence.class, CiFailureClusterController.class,
        CiFailureClusterReadService.class, CiFailureClusterStore.class, CiClusterDatabase.class,
        CiFailureResolutionController.class, CiFailureResolutionStore.class, CiTeamController.class,
        CiTeamReadStore.class,
        GitOutboxOpsController.class, GitOutboxOpsService.class, GitOutboxOpsRateLimiter.class})
@ImportAutoConfiguration(PropertyPlaceholderAutoConfiguration.class)
@EnableConfigurationProperties({RepositoryOnboardingProperties.class, GitHubPullRequestAppProperties.class})
@EnableTransactionManagement(proxyTargetClass = true)
public class GitCiRestConfiguration {
    @FunctionalInterface
    public interface RequestDeadline {
        /** {@link Instant#MAX} outside a request. */
        Instant expiresAt();

        default void requireOpen() {
            if (!Instant.now().isBefore(expiresAt())) throw GitCiReadException.unavailable();
        }
    }

    @FunctionalInterface
    public interface RepositoryKey {
        String base64();
    }

    @FunctionalInterface
    public interface PublicReceiver {
        boolean available();
    }

    @Bean
    JdbcTemplate gitCiRestJdbc(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(3);
        return jdbc;
    }

    @Bean
    JdbcTransactionManager transactionManager(DataSource dataSource, RequestDeadline deadline) {
        var manager = new JdbcTransactionManager(dataSource) {
            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                deadline.requireOpen();
                try {
                    super.doBegin(transaction, definition);
                } catch (CannotCreateTransactionException exhausted) {
                    throw GitCiReadException.unavailable();
                }
            }

            @Override
            protected void prepareForCommit(DefaultTransactionStatus status) {
                deadline.requireOpen();
            }
        };
        manager.setDefaultTimeout(6);
        return manager;
    }

    @Bean
    @ConditionalOnMissingBean(GitHubPullRequestReader.class)
    GitHubPullRequestReader gitHubPullRequestReader(GitHubPullRequestAppProperties properties, ObjectMapper json,
            MeterRegistry meters) {
        return new GitHubPullRequestReader(properties, json, meters);
    }

    @Bean
    GitHubRepositoryOnboardingService gitHubRepositoryOnboardingService(JdbcTemplate jdbc,
            PlatformTransactionManager transactions, AuthApi auth, BoardApi board, GitCiReadRateLimiter limits,
            RepositoryKey key, RepositoryOnboardingProperties properties, MeterRegistry meters,
            WorkspaceWriteFence fence, PublicReceiver receiver) {
        var secret = new RepositorySecretProperties();
        secret.setKey(key.base64());
        return new GitHubRepositoryOnboardingService(jdbc, transactions, auth, board, limits,
                new RepositorySecretCipher(secret), properties, meters, fence, new GitHubWebhookProperties(),
                receiver::available);
    }

    /**
     * The cleanups delete by age, or what nothing uses. They run without a request, and Auth may not be called inside their
     * transaction, so they do not ask it for write access.
     */
    @Bean
    GitHubWebhookReceiptCleanup gitHubWebhookReceiptCleanup(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        // The settings of the monolith's receiver do not apply here, and receipts exist in every split stack.
        var receipts = new GitHubWebhookProperties();
        receipts.setEnabled(true);
        return new GitHubWebhookReceiptCleanup(jdbc, receipts, transactions,
                WorkspaceWriteFence.legacyBackwardCompatible());
    }

    @Bean
    GitHubDeliveryAttemptCleanup gitHubDeliveryAttemptCleanup(JdbcTemplate jdbc,
            PlatformTransactionManager transactions) {
        return new GitHubDeliveryAttemptCleanup(jdbc, new RepositorySecretProperties(), transactions,
                WorkspaceWriteFence.legacyBackwardCompatible());
    }

    @Bean
    GitCiRetentionJobs gitCiRetentionJobs(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            ApplicationEventPublisher events, MeterRegistry meters, CiClusterDatabase database) {
        return new GitCiRetentionJobs(jdbc, transactions, events, meters, database);
    }

    @Bean
    GitOutboxRequeue gitOutboxRequeue(JdbcTemplate jdbc, WorkspaceWriteFence fence, MeterRegistry meters) {
        return new SplitGitOutboxRequeue(jdbc, fence, meters);
    }

    /** The private worker looks for jobs every second by itself. */
    @Bean
    CiClusterQueue ciClusterQueue() {
        return new CiClusterQueue() {
            @Override public boolean enabled() { return true; }
            @Override public void wake() { }
        };
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static StaticMethodMatcherPointcutAdvisor gitCiReadDeadline(ObjectProvider<RequestDeadline> deadline) {
        MethodInterceptor advice = invocation -> {
            Object result = invocation.proceed();
            deadline.getObject().requireOpen();
            return result;
        };
        Set<String> repositoryReads = Set.of("list", "test");
        Set<String> teamReads = Set.of("status", "groups");
        return new StaticMethodMatcherPointcutAdvisor(advice) {
            @Override
            public boolean matches(Method method, Class<?> type) {
                if (!method.getDeclaringClass().equals(type)) return false;
                return type == GitCiReadController.class || type == TaskPullRequestController.class
                        || type == CiFailureClusterController.class && method.getName().equals("list")
                        || type == CiFailureResolutionController.class && method.getName().equals("read")
                        || type == CiTeamController.class && teamReads.contains(method.getName())
                        || type == GitOutboxOpsController.class && method.getName().equals("listFailed")
                        || type == GitHubRepositoryOnboardingController.class && repositoryReads.contains(method.getName());
            }
        };
    }
}
