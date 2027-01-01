package io.devflow.ai.internal.analysis;

import io.devflow.ai.internal.AiWorkspaceWriteDeniedException;
import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.fix.SuggestedFixGenerator;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.board.api.BoardApi;
import io.devflow.gitci.api.CiFailureContext;
import io.devflow.gitci.api.CiFailureEvidence;
import io.devflow.gitci.api.GitCiApi;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.jdbc.support.MetaDataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The parts of the stored analyses that differ between the runners, as the monolith has them. */
@Configuration(proxyBeanMethods = false)
public class MonolithCiAnalysis {

    @Bean
    CiAnalysisStore ciAnalysisStore(DataSource data, ObjectProvider<PlatformTransactionManager> manager) {
        return new CiAnalysisStore(() -> data, () -> new TransactionTemplate(manager.getObject()));
    }

    /** Listeners after commit run once the state is committed. */
    @Bean
    CiAnalysisEvents ciAnalysisEvents(ApplicationEventPublisher publisher) {
        return publisher::publishEvent;
    }

    @Bean
    CiAnalysisFence ciAnalysisFence(AiWorkspaceWriteFence writeFence) {
        return workspaceId -> {
            try {
                writeFence.require(workspaceId);
                return true;
            } catch (AiWorkspaceWriteDeniedException deleted) {
                return false;
            }
        };
    }

    @Bean
    CiAnalysisSources ciAnalysisSources(ObjectProvider<GitCiApi> gitCi, ObjectProvider<BoardApi> board) {
        return new CiAnalysisSources() {
            @Override
            public Optional<CiFailureContext> context(UUID workspaceId, UUID pipelineId) {
                return gitCi.getObject().findFailureContext(workspaceId, pipelineId);
            }

            @Override
            public Optional<CiFailureEvidence> evidence(UUID workspaceId, UUID pipelineId) {
                return gitCi.getObject().findFailureEvidence(workspaceId, pipelineId);
            }

            @Override
            public Optional<TaskText> task(UUID workspaceId, UUID taskId) {
                return board.getObject().findTask(taskId)
                        .filter(task -> workspaceId.equals(task.projectId()))
                        .map(task -> new TaskText(task.title(), task.status()));
            }
        };
    }

    /** The claims need PostgreSQL, so there is no poller on the in-memory database of some tests. */
    @Bean
    SmartInitializingSingleton ciAnalysisStarter(DataSource data, ObjectProvider<CiAnalysisStore> store,
            ObjectProvider<CiAnalysisSources> sources, ObjectProvider<AiChatGateway> gateway,
            ObjectProvider<CiAnalysisEvents> events, ObjectProvider<CiAnalysisFence> fence, AiProperties properties,
            ObjectProvider<MeterRegistry> meters, CiAnalysisWorkerHolder holder) {
        return () -> {
            if (!properties.getAutoAnalysis().isWorker() || !postgres(data)) {
                return;
            }
            var poller = new CiAnalysisPoller(store.getObject(), sources.getObject(),
                    new SuggestedFixGenerator(gateway.getObject(), properties), events.getObject(),
                    fence.getObject(), properties, meters.getIfAvailable(SimpleMeterRegistry::new), Clock.systemUTC());
            holder.worker = new CiAnalysisWorker(poller, properties.getAutoAnalysis().getPollInterval());
        };
    }

    @Bean
    CiAnalysisWorkerHolder ciAnalysisWorkerHolder(DataSource data) {
        return new CiAnalysisWorkerHolder();
    }

    /** Stops the worker before the data source closes. */
    static final class CiAnalysisWorkerHolder implements AutoCloseable {
        private volatile CiAnalysisWorker worker;

        @Override
        public void close() {
            if (worker != null) {
                worker.close();
            }
        }
    }

    private static boolean postgres(DataSource data) {
        try {
            return "PostgreSQL".equals(JdbcUtils.extractDatabaseMetaData(data,
                    metaData -> metaData.getDatabaseProductName()));
        } catch (MetaDataAccessException | RuntimeException unavailable) {
            return false;
        }
    }
}
