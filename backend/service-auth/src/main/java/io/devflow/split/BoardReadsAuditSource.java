package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.UuidOrder;
import io.devflow.auth.internal.workspace.BoardAuditSource;
import io.devflow.board.api.BoardAuditProjectionItem;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** The Board rows of the combined audit log in split Auth: signed reads of up to 500 rows each. */
final class BoardReadsAuditSource implements BoardAuditSource {

    private static final Logger log = LoggerFactory.getLogger(BoardReadsAuditSource.class);
    private static final ObjectMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule())
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    /** One page, also when an export still has most of its budget. */
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(2);
    /** Time left for Auth to read its own rows, or to answer when Board does not. */
    private static final Duration ANSWER_MARGIN = Duration.ofMillis(400);

    private final ScopedReads reads;
    private final Supplier<Instant> requestDeadline;
    private final AuthMetrics metrics;

    BoardReadsAuditSource(ScopedReads reads, Supplier<Instant> requestDeadline, AuthMetrics metrics) {
        this.reads = reads;
        this.requestDeadline = requestDeadline;
        this.metrics = metrics;
    }

    @Override
    public boolean remote() {
        return true;
    }

    @Override
    public WorkspaceAuditSlice read(WorkspaceAuditSliceQuery query) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Auth must not call Board inside a transaction");
        }
        Duration left = Duration.between(Instant.now(), requestDeadline.get()).minus(ANSWER_MARGIN);
        if (!left.isPositive()) {
            throw unavailable("no time left");
        }
        Answer answer;
        try {
            answer = JSON.readValue(reads.get("board", resource(query),
                    left.compareTo(LONGEST_WAIT) < 0 ? left : LONGEST_WAIT), Answer.class);
        } catch (IllegalStateException failed) {
            throw unavailable("no answer");
        } catch (JsonProcessingException malformed) {
            throw unavailable("unexpected answer");
        }
        // A page that promises more rows but has none would end the list early.
        if (answer == null || answer.items() == null || answer.items().size() > query.limit()
                || answer.items().contains(null) || answer.items().isEmpty() && answer.hasMore()) {
            throw unavailable("unexpected answer");
        }
        // A repeated row would look like a list that is right.
        Instant time = query.beforeOccurredAt();
        UUID id = query.beforeLocalId();
        for (BoardAuditProjectionItem row : answer.items()) {
            int order = time == null ? -1 : row.occurredAt().compareTo(time);
            if (order > 0 || order == 0 && UuidOrder.compareUnsigned(row.localId(), id) >= 0) {
                throw unavailable("rows out of order");
            }
            time = row.occurredAt();
            id = row.localId();
        }
        return new WorkspaceAuditSlice(answer.items(), answer.hasMore());
    }

    private static String resource(WorkspaceAuditSliceQuery query) {
        return String.join("/", "audit-slice", query.workspaceId().toString(), argument(query.actorId()),
                argument(query.action()), micros(query.from()), micros(query.to()), micros(query.cutoff()),
                micros(query.beforeOccurredAt()), argument(query.beforeLocalId()), Integer.toString(query.limit()));
    }

    private static String argument(Object value) {
        return value == null ? ScopedReads.NO_FILTER : value.toString();
    }

    /**
     * Rounds down to the resolution of the stored rows; the merge compares the exact bounds again. No row is older
     * than 1970 or newer than 2200, so bounds beyond that select the same rows.
     */
    private static String micros(Instant bound) {
        if (bound == null) {
            return ScopedReads.NO_FILTER;
        }
        Instant latest = Instant.parse("2200-01-01T00:00:00Z");
        Instant at = bound.isBefore(Instant.EPOCH) ? Instant.EPOCH : bound.isAfter(latest) ? latest : bound;
        return Long.toString(ChronoUnit.MICROS.between(Instant.EPOCH, at));
    }

    private AuditSourceUnavailableException unavailable(String reason) {
        log.warn("The audit log could not be read from Board: {}", reason);
        metrics.auditSourceUnavailable();
        return new AuditSourceUnavailableException();
    }

    private record Answer(List<BoardAuditProjectionItem> items, boolean hasMore) {
    }
}
