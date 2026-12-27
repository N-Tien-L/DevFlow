package io.devflow.split.board;

/**
 * Thread-scoped guard preventing synchronous cross-service HTTP calls while a local
 * Board write transaction is active (T-085 design.md §2, tasks.md 5.3).
 */
public final class WriteTransactionNetworkGuard {

    private static final ThreadLocal<Integer> WRITE_TX_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Boolean> NETWORK_VIOLATION = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private WriteTransactionNetworkGuard() {
    }

    public static boolean isWriteTransactionActive() {
        return WRITE_TX_DEPTH.get() > 0;
    }

    public static Scope enterWriteTransaction() {
        int current = WRITE_TX_DEPTH.get();
        if (current == 0) {
            NETWORK_VIOLATION.set(Boolean.FALSE);
        }
        WRITE_TX_DEPTH.set(current + 1);
        return new Scope();
    }

    /**
     * Fails fast when a synchronous network adapter is invoked inside an active Board write transaction.
     */
    public static void assertNoActiveWriteTransaction(String operation) {
        if (isWriteTransactionActive()) {
            NETWORK_VIOLATION.set(Boolean.TRUE);
            throw new IllegalStateException(
                    "Synchronous network call forbidden inside Board write transaction: " + operation);
        }
    }

    public static boolean wasNetworkCallAttemptedInCurrentTx() {
        return Boolean.TRUE.equals(NETWORK_VIOLATION.get());
    }

    public static final class Scope implements AutoCloseable {
        private boolean closed;

        private Scope() {
        }

        public boolean networkCallAttempted() {
            return Boolean.TRUE.equals(NETWORK_VIOLATION.get());
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            int remaining = WRITE_TX_DEPTH.get() - 1;
            if (remaining <= 0) {
                WRITE_TX_DEPTH.remove();
                NETWORK_VIOLATION.remove();
            } else {
                WRITE_TX_DEPTH.set(remaining);
            }
        }
    }
}
