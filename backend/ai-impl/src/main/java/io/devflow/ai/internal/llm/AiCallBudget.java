package io.devflow.ai.internal.llm;

import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;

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

    /** Takes one call, or refuses it. */
    static void acquire() {
        AiCallBudget budget = CURRENT.get();
        if (budget == null) {
            return;
        }
        if (budget.calls <= 0 || Instant.now().isAfter(budget.latestStart)) {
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
     * Whether another call may follow this failure. A request that timed out may already be paid for and may
     * still be running, so it ends the budget. A connect timeout sent nothing.
     */
    static boolean permitsRetryAfter(Throwable failure) {
        AiCallBudget budget = CURRENT.get();
        if (budget == null) {
            return true;
        }
        for (Throwable cause = failure; cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            if (cause instanceof HttpConnectTimeoutException) {
                break;
            }
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                budget.calls = 0;
                break;
            }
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
