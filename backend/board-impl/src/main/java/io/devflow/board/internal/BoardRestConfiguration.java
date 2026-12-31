package io.devflow.board.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.internal.entity.AccountCleanupJobEntity;
import io.devflow.board.internal.entity.AttachmentDeletionOutboxEntity;
import io.devflow.board.api.BoardMutationMessage;
import io.devflow.board.internal.entity.BoardAuditEntity;
import io.devflow.board.internal.entity.BoardAutomationExecutionEntity;
import io.devflow.board.internal.entity.BoardAutomationRuleEntity;
import io.devflow.board.internal.entity.BoardCustomFieldEntity;
import io.devflow.board.internal.entity.BoardDraftSaveReceiptEntity;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.BoardFilterPresetEntity;
import io.devflow.board.internal.entity.BoardPlanReceiptEntity;
import io.devflow.board.internal.entity.BoardRecurringTaskEntity;
import io.devflow.board.internal.entity.BoardRecurringTaskRunEntity;
import io.devflow.board.internal.entity.BoardTaskTemplateEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.CommentEntity;
import io.devflow.board.internal.entity.CommentMentionEntity;
import io.devflow.board.internal.entity.SprintEntity;
import io.devflow.board.internal.entity.TaskAssigneeEntity;
import io.devflow.board.internal.entity.TaskAttachmentEntity;
import io.devflow.board.internal.entity.TaskChecklistItemEntity;
import io.devflow.board.internal.entity.TaskCommentReactionEntity;
import io.devflow.board.internal.entity.TaskCustomFieldValueEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskLabelEntity;
import io.devflow.board.internal.entity.TaskLabelMappingEntity;
import io.devflow.board.internal.entity.TaskLinkEntity;
import io.devflow.board.internal.entity.TaskStatusTransitionEntity;
import io.devflow.board.internal.entity.TaskWatcherEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.common.config.JpaAuditingConfig;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.TaskReferencesRemovedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.DefaultTransactionStatus;

/** Assembly for split REST. The monolith continues to discover its own beans. */
@Import({
        JpaAuditingConfig.class, BoardJacksonConfiguration.class, BoardApiControllerAdvice.class,
        BoardWebConfiguration.class, BoardApiMetricsInterceptor.class, BoardRequestCorrelationFilter.class,
        TaskRequestSizeLimitFilter.class, ColumnController.class, TaskController.class,
        BoardAnalyticsController.class, BoardPresenceController.class, TaskDiscoveryController.class,
        BoardLabelController.class, TaskLinkController.class, BoardCustomFieldController.class,
        BoardFilterPresetController.class, BoardTaskTemplateController.class, TaskChecklistController.class,
        SprintController.class, BacklogController.class, BoardScheduleController.class,
        TaskCommentReactionController.class, TaskWatcherController.class, TaskWatcherService.class,
        BoardManagementService.class, TaskManagementService.class, BoardAnalyticsService.class,
        BoardPresenceService.class, TaskDiscoveryService.class, TaskCommentService.class,
        TaskCommentReactionService.class, TaskMoveExecutor.class, BoardAuditService.class,
        BoardLabelService.class, TaskLinkService.class, BoardCustomFieldService.class,
        BoardFilterPresetService.class, BoardTaskTemplateService.class, TaskChecklistService.class,
        BoardAutomationController.class, BoardAutomationService.class,
        BoardBulkActionController.class, BoardBulkActionService.class,
        BoardAutomationEngine.class, SprintService.class, BacklogService.class, BacklogTaskAssembler.class,
        BoardScheduleService.class, BoardReportsController.class, BoardReportsService.class,
        BoardExportController.class, BoardExportService.class, BoardPdfExporter.class, BoardCsvExporter.class,
        BoardRecurringTaskController.class, BoardRecurringTaskService.class, BoardRecurringTaskScheduler.class,
        BoardDraftSaveService.class, PlannedTasksController.class, PlannedTasksService.class,
        WorkspaceMembershipPermissionService.class, BoardWorkspaceWriteFence.class,
        AuthenticatedActorProvider.class, UserWriteLock.class, TaskMutationRequestGuard.class,
        BoardRateLimiter.class, BoardAnalyticsRateLimiter.class, BoardDiscoveryRateLimiter.class, BoardLabelRateLimiter.class,
        BoardTaskMutationMetrics.class, BoardDiscoveryMetrics.class, BoardSubscriptionRegistry.class,
        BoardLabelMetrics.class, TaskLinkMetrics.class, BoardCustomFieldAndExportMetrics.class,
        BoardListAndBulkMetrics.class, TaskChecklistMetrics.class, BoardAutomationMetrics.class,
        TaskLabelReader.class, TaskAssigneeReader.class, TaskLinkReader.class,
        TaskChecklistReader.class, TaskAttachmentReader.class, BoardAttachmentConfiguration.class
})
@ImportAutoConfiguration({HibernateJpaAutoConfiguration.class, PropertyPlaceholderAutoConfiguration.class})
@EnableTransactionManagement(proxyTargetClass = true)
@EnableJpaRepositories(basePackageClasses = BoardRepository.class,
        excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern =
                "(?!.*\\.(AccountCleanupJob|AttachmentDeletionOutbox|Board(Audit|AutomationExecution|AutomationRule|CustomField|DraftSaveReceipt|FilterPreset"
                + "|PlanReceipt|RecurringTask|RecurringTaskRun|TaskTemplate)?|Column|Comment|CommentMention|Sprint|Task(Assignee"
                + "|Attachment|ChecklistItem|CommentReaction|CustomFieldValue|Label|LabelMapping|Link|StatusTransition"
                + "|Watcher)?)Repository$).*"))
public class BoardRestConfiguration {
    private static final int TIMEOUT_SECONDS = 2;

    @FunctionalInterface
    public interface CommitDeadline {
        void requireOpen();
    }

    public interface TaskOutbox extends Consumer<DevFlowEvent> {
        /** {@code aggregateId} orders the event: the deleted task, or the board that is deleted with all its tasks. */
        void removed(UUID workspaceId, UUID aggregateId, UUID correlationId, TaskReferencesRemovedEvent event);
    }

    public interface MutationHints extends Consumer<BoardMutationMessage> {}

    @Bean
    BoardController splitBoardController(BoardManagementService service, BoardDraftSaveService drafts) {
        return new BoardController(service, drafts);
    }

    @Bean
    TaskEventPublisher taskEventPublisher(ApplicationEventPublisher publisher, ObjectProvider<MeterRegistry> meters,
            TaskOutbox outbox) {
        return new TaskEventPublisher(publisher, meters, outbox);
    }

    @Bean
    TaskReferenceLifecycle taskReferenceLifecycle(JdbcTemplate jdbc, TaskOutbox outbox) {
        return new TaskReferenceLifecycle(jdbc, (workspace, aggregate, event) ->
                outbox.removed(workspace, aggregate, BoardRequestContext.correlationId(), event));
    }

    /** For the private read of Auth, which runs outside a request and outside a transaction. */
    @Bean
    WorkspaceAuditSliceReader workspaceAuditSliceReader(EntityManagerFactory entities, ObjectMapper mapper) {
        return new WorkspaceAuditSliceReader(SharedEntityManagerCreator.createSharedEntityManager(entities), mapper,
                TIMEOUT_SECONDS * 1000);
    }

    @Bean
    BoardRealtimePublisher boardRealtimePublisher(MutationHints hints) {
        return new BoardRealtimePublisher(hints);
    }

    @Bean
    JdbcTemplate boardJdbcTemplate(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(TIMEOUT_SECONDS);
        return jdbc;
    }

    @Bean
    PersistenceManagedTypes boardManagedTypes() {
        Class<?>[] types = {
                AccountCleanupJobEntity.class,
                AttachmentDeletionOutboxEntity.class, BoardAuditEntity.class, BoardAutomationExecutionEntity.class, BoardAutomationRuleEntity.class,
                BoardCustomFieldEntity.class, BoardDraftSaveReceiptEntity.class, BoardEntity.class,
                BoardFilterPresetEntity.class, BoardPlanReceiptEntity.class, BoardRecurringTaskEntity.class,
                BoardRecurringTaskRunEntity.class,
                BoardTaskTemplateEntity.class, ColumnEntity.class, CommentEntity.class, CommentMentionEntity.class,
                SprintEntity.class, TaskAssigneeEntity.class, TaskAttachmentEntity.class,
                TaskChecklistItemEntity.class, TaskCommentReactionEntity.class, TaskCustomFieldValueEntity.class,
                TaskEntity.class, TaskLabelEntity.class, TaskLabelMappingEntity.class, TaskLinkEntity.class,
                TaskStatusTransitionEntity.class, TaskWatcherEntity.class
        };
        return PersistenceManagedTypes.of(Arrays.stream(types).map(Class::getName).toArray(String[]::new));
    }

    @Bean
    HibernatePropertiesCustomizer boardSchemaValidation() {
        return properties -> {
            properties.put("hibernate.hbm2ddl.auto", "validate");
            // Moving 50 cards rewrites the positions of the others about 1200 times, within the 2 s of one request.
            properties.put("hibernate.jdbc.batch_size", 50);
            properties.put("hibernate.order_updates", true);
        };
    }

    @Bean
    JpaTransactionManager transactionManager(EntityManagerFactory entities, CommitDeadline deadline) {
        var manager = new JpaTransactionManager(entities) {
            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                deadline.requireOpen();
                try {
                    super.doBegin(transaction, definition);
                } catch (CannotCreateTransactionException exhausted) {
                    throw BoardApiException.unavailable();
                }
            }

            @Override
            protected void prepareForCommit(DefaultTransactionStatus status) {
                if (!status.isNewTransaction()) return;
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
        manager.setDefaultTimeout(TIMEOUT_SECONDS);
        return manager;
    }
}
