package io.devflow.split.ai;

import io.devflow.ai.internal.taskhelp.TaskSummaryStore;
import io.devflow.split.transport.RemovedTasks;
import java.util.List;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The shared task summaries in AI's own database. */
public final class AiTaskSummaries {
    private AiTaskSummaries() {
    }

    /** Nothing is stored about a removed task or an erased workspace, and a running removal is waited for. */
    public static TaskSummaryStore store(Supplier<DataSource> data) {
        return new TaskSummaryStore(data, () -> new TransactionTemplate(new DataSourceTransactionManager(data.get())),
                (workspaceId, taskId) -> Boolean.TRUE.equals(new JdbcTemplate(data.get())
                        .execute((ConnectionCallback<Boolean>) conn ->
                                RemovedTasks.lock(conn, workspaceId, List.of(taskId)).isEmpty())));
    }
}
