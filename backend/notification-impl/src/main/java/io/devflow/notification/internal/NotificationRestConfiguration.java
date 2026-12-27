package io.devflow.notification.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.micrometer.core.instrument.MeterRegistry;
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
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicit entry point for the split Notification owner. The monolith's component scan ignores it. */
@Import({NotificationController.class, NotificationDeviceController.class, NotificationDeviceService.class,
        NotificationExceptionHandler.class, NotificationRateLimiter.class, NotificationRepository.class,
        NotificationPreferenceStore.class, NotificationEmailStore.class, NotificationDeviceCleanup.class,
        NotificationWorkspaceWriteFence.class})
@ImportAutoConfiguration(HibernateJpaAutoConfiguration.class)
@EnableConfigurationProperties({NotificationProperties.class, NotificationPushProperties.class})
@EnableJpaRepositories(basePackageClasses = NotificationDeviceTokenRepository.class,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                classes = NotificationDeviceTokenRepository.class))
@EnableTransactionManagement(proxyTargetClass = true)
@EnableScheduling
public class NotificationRestConfiguration {
    @FunctionalInterface
    public interface WorkspaceBoardReads {
        BoardApi inWorkspace(UUID workspace);
    }

    @FunctionalInterface
    public interface WorkspaceWriteAccess {
        Instant require(UUID user, UUID workspace);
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
        jdbc.setQueryTimeout(2);
        return jdbc;
    }

    @Bean
    NotificationService notificationService(NotificationRepository repository, MeterRegistry meters,
            PlatformTransactionManager transactionManager, NotificationPreferenceStore preferences,
            NotificationEmailStore outbox, Clock clock, NotificationWorkspaceWriteFence fence) {
        var noRealtimeBroker = new SimpMessagingTemplate((message, timeout) -> true);
        return new NotificationService(repository, noRealtimeBroker, meters, transactionManager, preferences,
                outbox, null, clock, fence, ExpoPushDispatcher.noop());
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
        writeTransaction.setTimeout(5);
        return new NotificationSettingsController(settings,
                user -> { throw new NotificationException(404, "Notification digest preview is closed."); }, limiter,
                (user, target) -> settings.muteStatusWithPreflight(user, target, readTransaction),
                (user, target, muted) -> settings.muteWithPreflight(
                        user, target, muted, writeTransaction, writeAccess::require));
    }
}
