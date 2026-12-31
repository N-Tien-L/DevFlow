package io.devflow.ai.internal.taskhelp;

import io.devflow.ai.internal.AiWorkspaceWriteDeniedException;
import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.board.api.BoardApi;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The store of the shared summaries as the monolith has it. The AI service builds its own. */
@Configuration(proxyBeanMethods = false)
public class MonolithTaskHelp {

    @Bean
    TaskSummaryStore taskSummaryStore(DataSource data, ObjectProvider<PlatformTransactionManager> manager,
            AiWorkspaceWriteFence workspaces, ObjectProvider<BoardApi> board) {
        return new TaskSummaryStore(() -> data, () -> new TransactionTemplate(manager.getObject()),
                (workspaceId, taskId) -> {
                    try {
                        workspaces.require(workspaceId);
                    } catch (AiWorkspaceWriteDeniedException deleted) {
                        return false;
                    }
                    return board.getObject().findTaskContext(taskId).isPresent();
                });
    }
}
