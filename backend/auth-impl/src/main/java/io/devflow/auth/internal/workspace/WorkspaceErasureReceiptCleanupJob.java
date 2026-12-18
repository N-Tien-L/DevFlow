package io.devflow.auth.internal.workspace;

import io.devflow.auth.internal.repository.WorkspaceErasureReceiptRepository;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bounded scheduled purge of expired 90-day workspace erasure receipts (T-064).
 */
@Component
public class WorkspaceErasureReceiptCleanupJob {

    static final int BATCH_SIZE = 500;
    static final int MAX_BATCHES_PER_RUN = 20;

    private static final Logger log = LoggerFactory.getLogger(WorkspaceErasureReceiptCleanupJob.class);

    private final WorkspaceErasureReceiptRepository receiptRepository;
    private final Clock clock;

    public WorkspaceErasureReceiptCleanupJob(
            WorkspaceErasureReceiptRepository receiptRepository, Clock clock) {
        this.receiptRepository = receiptRepository;
        this.clock = clock;
    }

    @Scheduled(cron = "${devflow.workspace.erasure-receipt-purge-cron:0 0 4 * * *}", zone = "UTC")
    @Transactional
    public int purge() {
        Instant now = clock.instant();
        int total = 0;
        for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
            int deleted = receiptRepository.deleteExpiredBatch(now, BATCH_SIZE);
            total += deleted;
            if (deleted < BATCH_SIZE) {
                break;
            }
        }
        if (total > 0) {
            log.info("Purged {} expired workspace erasure receipts", total);
        }
        return total;
    }
}
