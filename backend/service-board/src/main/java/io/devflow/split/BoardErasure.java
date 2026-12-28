package io.devflow.split;

import io.devflow.board.internal.AccountCleanupProcessor;
import io.devflow.split.ErasureCalls.Answer;
import io.devflow.split.transport.ErasedWorkspaces;
import java.sql.SQLException;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Erases a deleted workspace or account from Board with the rules of the monolith. Each board gets its own
 * transaction, so a large workspace never holds all of its rows at once. A call that stops half way is repeated.
 */
final class BoardErasure implements ApplicationListener<ContextRefreshedEvent> {
    /** The limit of the pool ends a request after two seconds, which is too short for a large board. */
    private static final int TIMEOUT_SECONDS = 25;

    /** Files are queued one by one, so a workspace with many of them needs more than one transaction. */
    static final int FILES = 2_000;

    private record Board(AccountCleanupProcessor rows, TransactionTemplate transactions) {}

    private final DataSource data;
    private final JdbcTemplate jdbc;
    private volatile Board board;

    BoardErasure(DataSource data) {
        this.data = data;
        this.jdbc = new JdbcTemplate(data);
    }

    /** The private port opens before the context is complete. */
    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        var context = event.getApplicationContext();
        if (context.getParent() != null) return;
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transactions.setTimeout(TIMEOUT_SECONDS);
        // Not a bean: its retry job serves the queue of the monolith, and here Auth repeats the calls.
        var rows = (AccountCleanupProcessor) context.getAutowireCapableBeanFactory().autowire(
                AccountCleanupProcessor.class, AutowireCapableBeanFactory.AUTOWIRE_CONSTRUCTOR, false);
        board = new Board(rows, transactions);
    }

    /** The files follow in the background. The answer is {@code PENDING} until storage has confirmed all of them. */
    Answer workspace(UUID workspace) throws SQLException {
        ErasedWorkspaces.inTransaction(data, conn -> ErasedWorkspaces.remember(conn, workspace));
        var files = new int[1];
        do {
            run(rows -> files[0] = rows.eraseFilesSynchronously(workspace, FILES));
        } while (files[0] > 0);
        for (UUID id : jdbc.queryForList("SELECT id FROM boards WHERE workspace_id = ? ORDER BY id", UUID.class, workspace)) {
            run(rows -> rows.eraseBoardSynchronously(workspace, id));
        }
        run(rows -> {
            rows.eraseWorkspaceSynchronously(workspace);
            jdbc.update("DELETE FROM board_git_event_receipts WHERE workspace_id = ?", workspace);
        });
        ErasedWorkspaces.forgetEvents(data, workspace, ErasedWorkspaces.CONSUMED, ErasedWorkspaces.PRODUCED);
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM attachment_deletion_outbox WHERE workspace_id = ?)", Boolean.class,
                workspace)) ? Answer.PENDING : Answer.ERASED;
    }

    Answer user(UUID user) {
        run(rows -> rows.eraseUserSynchronously(user));
        return Answer.ERASED;
    }

    private void run(Consumer<AccountCleanupProcessor> work) {
        var ready = board;
        if (ready == null) throw new IllegalStateException("Board is still starting");
        ready.transactions().executeWithoutResult(status -> work.accept(ready.rows()));
    }
}
