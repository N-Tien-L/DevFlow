package io.devflow.notification.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicit entry point for the split Notification owner. The monolith's component scan ignores it. */
@Import({NotificationDeviceController.class,
        NotificationExceptionHandler.class, NotificationRateLimiter.class, NotificationRepository.class,
        NotificationPreferenceStore.class, NotificationEmailStore.class, NotificationDeviceCleanup.class,
        NotificationWorkspaceWriteFence.class, ExpoPushClient.class, ExpoPushDispatcher.class})
@ImportAutoConfiguration(HibernateJpaAutoConfiguration.class)
@EnableConfigurationProperties({NotificationProperties.class, NotificationPushProperties.class})
@EnableJpaRepositories(basePackageClasses = NotificationDeviceTokenRepository.class,
        excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                pattern = "(?!.*\\.NotificationDeviceTokenRepository$).*"))
@EnableTransactionManagement(proxyTargetClass = true)
@EnableScheduling
public class NotificationRestConfiguration {
    private static final int TRANSACTION_SECONDS = 2;

    @FunctionalInterface
    public interface WorkspaceBoardReads {
        BoardApi inWorkspace(UUID workspace);
    }

    @FunctionalInterface
    public interface WorkspaceWriteAccess {
        Instant require(UUID user, UUID workspace);
    }

    /** Throws when the current request may no longer commit or answer. Work outside a request is not limited. */
    @FunctionalInterface
    public interface CommitDeadline {
        void requireOpen();
    }

    /**
     * Once the decision expires the gateway has already answered 503. A late write must not commit and a late
     * read must not return data. Pending changes are flushed first, because a flush can wait for row locks.
     */
    @Bean
    JpaTransactionManager transactionManager(EntityManagerFactory entities, CommitDeadline deadline) {
        var manager = new JpaTransactionManager(entities) {
            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                try {
                    super.doBegin(transaction, definition);
                } catch (CannotCreateTransactionException exhausted) {
                    throw new NotificationException(503, "Notification data is unavailable.", 5L);
                }
            }

            @Override
            protected void prepareForCommit(DefaultTransactionStatus status) {
                if (!status.isNewTransaction()) {
                    return;
                }
                var session = EntityManagerFactoryUtils.getTransactionalEntityManager(entities);
                if (session != null && !status.isReadOnly()) {
                    try {
                        session.flush();
                    } catch (RuntimeException failure) {
                        throw DataAccessUtils.translateIfNecessary(failure, getJpaDialect());
                    }
                }
                deadline.requireOpen();
            }
        };
        manager.setDefaultTimeout(TRANSACTION_SECONDS);
        return manager;
    }

    @Bean
    ThreadPoolTaskScheduler notificationTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("notification-cleanup-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(5);
        return scheduler;
    }

    @Bean
    ThreadPoolTaskExecutor notificationPushExecutor() {
        return new NotificationConfiguration().notificationPushExecutor();
    }

    @Bean
    NotificationDelivery notificationDelivery(ExpoPushDispatcher dispatcher) {
        return new NotificationDelivery(dispatcher);
    }

    @Bean
    PersistenceManagedTypes notificationManagedTypes() {
        return PersistenceManagedTypes.of(NotificationDeviceTokenEntity.class.getName());
    }

    @Bean
    HibernatePropertiesCustomizer notificationSchemaValidation() {
        return properties -> properties.put("hibernate.hbm2ddl.auto", "validate");
    }

    @Bean
    @ConditionalOnMissingBean(Clock.class)
    Clock notificationClock() {
        return Clock.systemUTC();
    }

    @Bean
    JdbcTemplate notificationJdbcTemplate(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(TRANSACTION_SECONDS);
        return jdbc;
    }

    @Bean
    NotificationController notificationController(NotificationRepository repository, AuthApi auth,
            PlatformTransactionManager transactionManager, NotificationRateLimiter limiter) {
        return new NotificationController(
                new AuthorizedNotificationInbox(repository, auth, transactionManager), limiter);
    }

    @Bean
    NotificationDeviceService notificationDeviceService(NotificationDeviceTokenRepository repository,
            NotificationPushProperties properties, PlatformTransactionManager transactionManager, Clock clock,
            JdbcTemplate jdbc) {
        return new NotificationDeviceService(repository, properties, transactionManager, clock,
                key -> jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", row -> { }, key));
    }

    @Bean
    NotificationSettingsService notificationSettingsService(NotificationPreferenceStore preferences,
            NotificationEmailStore outbox, AuthApi auth, WorkspaceBoardReads board, Clock clock,
            NotificationWorkspaceWriteFence fence) {
        return new NotificationSettingsService(preferences, outbox, auth, board::inWorkspace, clock, fence);
    }

    @Bean
    NotificationSettingsController notificationSettingsController(NotificationSettingsService settings,
            NotificationRateLimiter limiter, PlatformTransactionManager transactionManager, WorkspaceWriteAccess writeAccess) {
        var readTransaction = new TransactionTemplate(transactionManager);
        readTransaction.setReadOnly(true);
        readTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var writeTransaction = new TransactionTemplate(transactionManager);
        return new NotificationSettingsController(settings,
                user -> { throw new NotificationException(404, "Notification digest preview is closed."); }, limiter,
                (user, workspace) -> settings.listMutesWithPreflight(user, workspace, readTransaction),
                (user, target) -> settings.muteStatusWithPreflight(user, target, readTransaction),
                (user, target, muted) -> settings.muteWithPreflight(
                        user, target, muted, writeTransaction, writeAccess::require));
    }
}
