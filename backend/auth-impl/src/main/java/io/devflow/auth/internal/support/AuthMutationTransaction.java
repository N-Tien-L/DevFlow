package io.devflow.auth.internal.support;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

/** Keeps retryable statement failures distinct from lost commit acknowledgments. */
public final class AuthMutationTransaction {

    private AuthMutationTransaction() {}

    public static <T> T execute(TransactionOperations transactions, TransactionCallback<T> work) {
        var bodyCompleted = new AtomicBoolean();
        try {
            return transactions.execute(status -> {
                T result = work.doInTransaction(status);
                bodyCompleted.set(true);
                return result;
            });
        } catch (RuntimeException failure) {
            if (classify(failure, bodyCompleted.get()) == Outcome.INDETERMINATE) {
                // The pool-exhaustion resolver runs ahead of module advice and inspects the cause chain.
                throw new IndeterminateCommitException();
            }
            throw failure;
        }
    }

    public static boolean isRetryable(Throwable failure) {
        return classify(failure, false) == Outcome.RETRYABLE;
    }

    private static Outcome classify(Throwable failure, boolean committing) {
        boolean timeout = false;
        boolean connectionFailure = false;
        for (int depth = 0; failure != null && depth < 32; depth++, failure = failure.getCause()) {
            timeout |= failure instanceof QueryTimeoutException
                    || failure instanceof jakarta.persistence.QueryTimeoutException;
            connectionFailure |= failure instanceof CannotGetJdbcConnectionException
                    || failure instanceof SQLTransientConnectionException;
            if (!(failure instanceof SQLException sql) || sql.getSQLState() == null) {
                continue;
            }
            String state = sql.getSQLState();
            if ("08007".equals(state) || (committing && state.startsWith("08"))) {
                return Outcome.INDETERMINATE;
            }
            return switch (state) {
                case "40001", "40P01", "55P03" -> Outcome.RETRYABLE;
                case "57014", "57P01" -> committing ? Outcome.INDETERMINATE : Outcome.RETRYABLE;
                case "08001", "08003", "08006" -> Outcome.RETRYABLE;
                default -> Outcome.OTHER;
            };
        }
        if (committing && (connectionFailure || timeout)) {
            return Outcome.INDETERMINATE;
        }
        return timeout ? Outcome.RETRYABLE : Outcome.OTHER;
    }

    private enum Outcome { RETRYABLE, INDETERMINATE, OTHER }

    private static final class IndeterminateCommitException extends TransactionException {
        IndeterminateCommitException() {
            super("Auth transaction outcome could not be confirmed");
        }
    }
}
