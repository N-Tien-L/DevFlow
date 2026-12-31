package io.devflow.ai.internal.analysis;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The one thread that runs the poller, so one model call runs at a time per instance. */
public final class CiAnalysisWorker implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(CiAnalysisWorker.class);

    private final Thread thread;

    public CiAnalysisWorker(CiAnalysisPoller poller, Duration idle) {
        thread = Thread.ofPlatform().daemon(true).name("ai-ci-analysis").start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    if (poller.runOne()) {
                        continue;
                    }
                } catch (RuntimeException failure) {
                    log.warn("CI analysis step failed exceptionType={}", failure.getClass().getSimpleName());
                }
                try {
                    Thread.sleep(idle);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        });
    }

    @Override
    public void close() {
        thread.interrupt();
        try {
            thread.join(Duration.ofSeconds(5));
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }
}
