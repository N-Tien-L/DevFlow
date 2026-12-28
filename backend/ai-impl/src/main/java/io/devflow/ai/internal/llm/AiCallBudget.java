package io.devflow.ai.internal.llm;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CancellationException;

/**
 * The provider calls one request may pay for, across the transport retry, output repair and the structured
 * output fallback. It is bound to the request thread. Without an open budget, as in the monolith, nothing is
 * limited here.
 */
public final class AiCallBudget implements AutoCloseable {

    private static final ThreadLocal<AiCallBudget> CURRENT = new ThreadLocal<>();

    private final Instant latestStart;
    private int calls;
    private boolean answered;

    private AiCallBudget(int calls, Instant latestStart) {
        this.calls = calls;
        this.latestStart = latestStart;
    }

    /**
     * @param calls       most provider calls
     * @param deadline    when the answer must be ready
     * @param callTimeout longest a single call may take; none starts that could end after the deadline
     */
    public static AiCallBudget open(int calls, Instant deadline, Duration callTimeout) {
        AiCallBudget budget = new AiCallBudget(calls, deadline.minus(callTimeout));
        CURRENT.set(budget);
        return budget;
    }

    @Override
    public void close() {
        CURRENT.remove();
    }

    /** Whether the request on this thread has a budget and may not call the provider any more. */
    public static boolean spent() {
        AiCallBudget budget = CURRENT.get();
        return budget != null && (budget.calls <= 0 || Instant.now().isAfter(budget.latestStart));
    }

    /** Takes one call, or refuses it. */
    static void acquire() {
        AiCallBudget budget = CURRENT.get();
        if (budget == null) {
            return;
        }
        if (spent()) {
            throw new Exhausted(budget.answered);
        }
        budget.calls--;
    }

    static void answered() {
        AiCallBudget budget = CURRENT.get();
        if (budget != null) {
            budget.answered = true;
        }
    }

    /**
     * Whether another call may follow this failure. Only a connection that never opened and most error statuses
     * prove that nothing is running or paid for. A read timeout can look like any broken connection: after the
     * headers it is a plain {@code IOException: closed}. So every other transport failure ends the budget, and so does
     * a 504, which only says that the front of the provider stopped waiting.
     */
    static boolean permitsRetryAfter(Throwable failure) {
        AiCallBudget budget = CURRENT.get();
        if (budget == null) {
            return true;
        }
        boolean broken = false;
        boolean connected = true;
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 20; depth++, cause = cause.getCause()) {
            broken |= cause instanceof IOException || cause instanceof CancellationException
                    || cause instanceof ProviderResponseErrorHandler.TransientProviderException refused && refused.status() == 504;
            connected &= !(cause instanceof HttpConnectTimeoutException || cause instanceof ConnectException);
        }
        if (broken && connected) {
            budget.calls = 0;
        }
        return budget.calls > 0 && !Instant.now().isAfter(budget.latestStart);
    }

    /** No call is left. {@code answered} tells whether the provider answered any earlier one. */
    static final class Exhausted extends RuntimeException {
        private final boolean answered;

        private Exhausted(boolean answered) {
            super("no provider call left for this request");
            this.answered = answered;
        }

        boolean answered() {
            return answered;
        }
    }
}
