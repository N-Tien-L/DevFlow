package io.devflow.auth.internal.workspace;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuditActorKind;
import io.devflow.auth.api.AuditEventSource;
import io.devflow.auth.api.AuditLogItem;
import io.devflow.auth.api.AuditLogPageResponse;
import io.devflow.auth.internal.entity.WorkspaceSecurityAuditEventEntity;
import io.devflow.auth.internal.exception.AuditExportBusyException;
import io.devflow.auth.internal.exception.AuditExportLimitExceededException;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.exception.InvalidAuditFilterException;
import io.devflow.auth.internal.exception.InvalidExportFormatException;
import io.devflow.auth.internal.exception.InvalidExportParameterException;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.support.UuidOrder;
import io.devflow.board.api.BoardAuditActorKind;
import io.devflow.board.api.BoardAuditProjectionItem;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import io.devflow.common.event.DeletedUser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unified Auth/Board workspace audit list, merge and bounded export (T-064).
 */
@Service
public class WorkspaceAuditService {

    public static final int PAGE_SIZE = 50;
    public static final int MAX_PAGE = 199;
    public static final int BATCH_SIZE = 500;
    public static final int MAX_EXPORT_ROWS = 10_000;
    public static final int MAX_EXPORT_BYTES = 8 * 1024 * 1024;
    public static final int MAX_GLOBAL_EXPORTS = 4;

    public static final Set<String> AUTH_ACTIONS = Set.of(
            "WORKSPACE_SETTINGS_UPDATED",
            "WORKSPACE_MEMBER_ROLE_CHANGED",
            "WORKSPACE_MEMBER_REMOVED",
            "WORKSPACE_OWNERSHIP_TRANSFERRED",
            "WORKSPACE_INVITATION_CREATED",
            "WORKSPACE_INVITATION_REVOKED",
            "WORKSPACE_INVITATION_ACCEPTED");

    public static final Set<String> BOARD_ACTIONS = Set.of(
            "BOARD_CREATED", "BOARD_UPDATED", "BOARD_ARCHIVED", "BOARD_RESTORED", "BOARD_DELETED",
            "COLUMN_CREATED", "COLUMN_UPDATED", "COLUMN_DELETED", "COLUMN_REORDERED",
            "TASK_CREATED", "TASK_UPDATED", "TASK_ARCHIVED", "TASK_RESTORED", "TASK_DELETED",
            "TASK_REORDERED", "TASK_MOVED", "TASK_LINK_CREATED", "TASK_LINK_DELETED",
            "TASK_COMMENT_EDITED", "TASK_COMMENT_DELETED");

    /**
     * Deep list pages and exports that may read remote Board rows at once, up to {@link #MAX_EXPORT_ROWS} each. No
     * database connection is taken before such a read, so the pool does not limit the memory for them.
     */
    static final int MAX_REMOTE_DEEP_READS = 4;
    /** Two and not one, because a page that somebody already left can still be read for a moment. */
    static final int MAX_REMOTE_DEEP_READS_PER_USER = 2;
    private static final long DEEP_READ_WAIT_MS = 500;

    private static final Logger log = LoggerFactory.getLogger(WorkspaceAuditService.class);

    private final WorkspaceSecurityAuditEventRepository securityAuditRepository;
    private final BoardAuditSource boardAuditSource;
    private final WorkspaceAccessService accessService;
    private final RateLimiterService rateLimiterService;
    private final PlatformTransactionManager transactionManager;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Set<UUID> activeExports = ConcurrentHashMap.newKeySet();
    private final Semaphore globalExportSlots = new Semaphore(MAX_GLOBAL_EXPORTS);
    private final DeepReads remoteDeepReads = new DeepReads();

    public WorkspaceAuditService(
            WorkspaceSecurityAuditEventRepository securityAuditRepository,
            BoardAuditSource boardAuditSource,
            WorkspaceAccessService accessService,
            RateLimiterService rateLimiterService,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper,
            Clock clock) {
        this.securityAuditRepository = securityAuditRepository;
        this.boardAuditSource = boardAuditSource;
        this.accessService = accessService;
        this.rateLimiterService = rateLimiterService;
        this.transactionManager = transactionManager;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public AuditLogPageResponse list(
            UUID actorId,
            String workspaceIdRaw,
            String sourceRaw,
            String actorRaw,
            String actionRaw,
            String fromRaw,
            String toRaw,
            String cutoffRaw,
            String pageRaw) {
        rateLimiterService.checkRateLimit(RateLimitProperties.AUDIT_LOG_LIST, actorId.toString());
        UUID workspaceId = parseWorkspaceId(workspaceIdRaw);
        accessService.requireAdminAccess(actorId, workspaceId);
        AuditFilter filter = parseFilter(workspaceId, sourceRaw, actorRaw, actionRaw, fromRaw, toRaw, cutoffRaw);
        int page = parsePage(pageRaw);

        int offset = page * PAGE_SIZE;
        int maxRows = offset + PAGE_SIZE + 1;
        if (maxRows <= BATCH_SIZE || !boardAuditSource.remote() || !needsBoard(filter)) {
            return readPage(filter, page, maxRows);
        }
        if (!remoteDeepReads.acquire(actorId)) {
            throw new AuthProblemException(HttpStatus.SERVICE_UNAVAILABLE, "AUDIT_LOG_BUSY",
                    "The audit log is busy. Please retry shortly.");
        }
        try {
            return readPage(filter, page, maxRows);
        } finally {
            remoteDeepReads.release(actorId);
        }
    }

    /** The slots for deep pages and exports. One user never holds all of them. */
    private static final class DeepReads {
        private final ReentrantLock lock = new ReentrantLock();
        private final Condition released = lock.newCondition();
        private final Map<UUID, Integer> byUser = new HashMap<>();
        private int total;

        boolean acquire(UUID user) {
            long left = TimeUnit.MILLISECONDS.toNanos(DEEP_READ_WAIT_MS);
            lock.lock();
            try {
                while (total == MAX_REMOTE_DEEP_READS
                        || byUser.getOrDefault(user, 0) == MAX_REMOTE_DEEP_READS_PER_USER) {
                    if (left <= 0) {
                        return false;
                    }
                    left = released.awaitNanos(left);
                }
                total++;
                byUser.merge(user, 1, Integer::sum);
                return true;
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return false;
            } finally {
                lock.unlock();
            }
        }

        void release(UUID user) {
            lock.lock();
            try {
                total--;
                byUser.computeIfPresent(user, (id, held) -> held == 1 ? null : held - 1);
                // Not everybody who waits can use the slot, so all of them look.
                released.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    private AuditLogPageResponse readPage(AuditFilter filter, int page, int maxRows) {
        int offset = page * PAGE_SIZE;
        BoardCursor boardRows = boardRows(filter, maxRows);
        List<AuditEntry> merged = repeatableReadTemplate().execute(status -> merge(filter, boardRows, maxRows));
        if (merged == null) {
            merged = List.of();
        }
        List<AuditLogItem> items = merged.stream()
                .skip(offset)
                .limit(PAGE_SIZE)
                .map(AuditEntry::item)
                .toList();
        boolean hasNext = page < MAX_PAGE && merged.size() > offset + PAGE_SIZE;
        boolean pageLimitReached = page == MAX_PAGE && merged.size() > offset + PAGE_SIZE;
        return new AuditLogPageResponse(items, page, PAGE_SIZE, hasNext, pageLimitReached, filter.cutoff());
    }

    public ExportBuffer export(
            UUID actorId,
            String workspaceIdRaw,
            String formatRaw,
            String sourceRaw,
            String actorRaw,
            String actionRaw,
            String fromRaw,
            String toRaw,
            String cutoffRaw,
            String pageRaw) {
        rateLimiterService.checkRateLimit(RateLimitProperties.AUDIT_LOG_EXPORT, actorId.toString());
        UUID workspaceId = parseWorkspaceId(workspaceIdRaw);
        accessService.requireAdminAccess(actorId, workspaceId);
        if (pageRaw != null) {
            throw new InvalidExportParameterException("The page parameter is not supported on export.");
        }
        String format = validateFormat(formatRaw);
        AuditFilter filter = parseFilter(workspaceId, sourceRaw, actorRaw, actionRaw, fromRaw, toRaw, cutoffRaw);

        if (!activeExports.add(actorId)) {
            throw new AuditExportBusyException(HttpStatus.TOO_MANY_REQUESTS,
                    "An audit export is already in progress for this user.", 1L);
        }
        boolean globalHeld = false;
        try {
            globalHeld = globalExportSlots.tryAcquire();
            if (!globalHeld) {
                throw new AuditExportBusyException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Audit export capacity is temporarily full. Please retry shortly.", 5L);
            }
            PreparedExport prepared = prepareExportInSlot(actorId, filter, format);
            recheckLiveAccess(actorId, workspaceId);
            final boolean releaseGlobal = globalHeld;
            AtomicBoolean released = new AtomicBoolean(false);
            return new ExportBuffer(prepared.content(), prepared.contentType(), prepared.filename(), () -> {
                if (released.compareAndSet(false, true)) {
                    if (releaseGlobal) {
                        globalExportSlots.release();
                    }
                    activeExports.remove(actorId);
                }
            });
        } catch (RuntimeException | Error ex) {
            if (globalHeld) {
                globalExportSlots.release();
            }
            activeExports.remove(actorId);
            throw ex;
        }
    }

    /** The finished file is much smaller than its rows, so the slot is free again before it is sent. */
    private PreparedExport prepareExportInSlot(UUID actorId, AuditFilter filter, String format) {
        if (!boardAuditSource.remote() || !needsBoard(filter)) {
            return prepareExport(filter, format);
        }
        if (!remoteDeepReads.acquire(actorId)) {
            throw new AuditExportBusyException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Audit export capacity is temporarily full. Please retry shortly.", 5L);
        }
        try {
            return prepareExport(filter, format);
        } finally {
            remoteDeepReads.release(actorId);
        }
    }

    private PreparedExport prepareExport(AuditFilter filter, String format) {
        BoardCursor boardRows = boardRows(filter, MAX_EXPORT_ROWS + 1);
        PreparedExport prepared = repeatableReadTemplate().execute(status -> {
            List<AuditEntry> rows = merge(filter, boardRows, MAX_EXPORT_ROWS + 1);
            if (rows == null) {
                rows = List.of();
            }
            if (rows.size() > MAX_EXPORT_ROWS) {
                throw new AuditExportLimitExceededException("Audit export exceeds the 10,000 row limit.");
            }
            return serializeExport(format, rows);
        });
        if (prepared == null) {
            throw new IllegalStateException("Audit export preparation returned no result");
        }
        return prepared;
    }

    private void recheckLiveAccess(UUID actorId, UUID workspaceId) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setReadOnly(true);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.execute(status -> {
            accessService.requireAdminAccess(actorId, workspaceId);
            return null;
        });
    }

    private TransactionTemplate repeatableReadTemplate() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setReadOnly(true);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return tx;
    }

    private PreparedExport serializeExport(String format, List<AuditEntry> rows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if ("csv".equals(format)) {
            writeChecked(out, (AuditCsvSanitizer.HEADER + "\r\n").getBytes(StandardCharsets.UTF_8));
            for (AuditEntry entry : rows) {
                AuditLogItem item = entry.item();
                List<String> fields = sortedFields(item.changedFields());
                String row = AuditCsvSanitizer.encodeRow(List.of(
                        item.id(),
                        item.occurredAt().toString(),
                        item.source().name(),
                        item.action(),
                        item.resourceType(),
                        item.resourceId() == null ? "" : item.resourceId().toString(),
                        item.actorKind().name(),
                        item.actorId() == null ? "" : item.actorId().toString(),
                        String.join(";", fields)));
                writeChecked(out, row.getBytes(StandardCharsets.UTF_8));
            }
            return new PreparedExport(out.toByteArray(), "text/csv; charset=UTF-8", "workspace-audit.csv");
        }
        writeChecked(out, "[".getBytes(StandardCharsets.UTF_8));
        boolean first = true;
        for (AuditEntry entry : rows) {
            try {
                byte[] itemBytes = objectMapper.writeValueAsBytes(entry.item());
                if (!first) {
                    writeChecked(out, ",".getBytes(StandardCharsets.UTF_8));
                }
                first = false;
                writeChecked(out, itemBytes);
            } catch (IOException ex) {
                throw new IllegalStateException("Could not serialize audit export item", ex);
            }
        }
        writeChecked(out, "]".getBytes(StandardCharsets.UTF_8));
        return new PreparedExport(out.toByteArray(), "application/json; charset=UTF-8", "workspace-audit.json");
    }

    private static void writeChecked(ByteArrayOutputStream out, byte[] bytes) {
        if ((long) out.size() + bytes.length > MAX_EXPORT_BYTES) {
            throw new AuditExportLimitExceededException("Audit export exceeds the 8 MiB UTF-8 limit.");
        }
        out.write(bytes, 0, bytes.length);
    }

    private static boolean needsBoard(AuditFilter filter) {
        return filter.source() != AuditEventSource.AUTH
                && (filter.action() == null || BOARD_ACTIONS.contains(filter.action()));
    }

    /** The Board side of the merge, or {@code null} if the filter excludes Board. Call it outside a transaction. */
    private BoardCursor boardRows(AuditFilter filter, int maxRows) {
        if (!needsBoard(filter)) {
            return null;
        }
        BoardCursor cursor = new BoardCursor(filter, maxRows);
        if (boardAuditSource.remote()) {
            cursor.readAll();
        }
        return cursor;
    }

    private List<AuditEntry> merge(AuditFilter filter, BoardCursor boardCursor, int maxRows) {
        boolean authEnabled = filter.source() != AuditEventSource.BOARD
                && (filter.action() == null || AUTH_ACTIONS.contains(filter.action()));
        AuthCursor authCursor = authEnabled ? new AuthCursor(filter, maxRows) : null;
        List<AuditEntry> result = new ArrayList<>(Math.min(maxRows, 1024));
        while (result.size() < maxRows) {
            AuditEntry auth = authCursor == null ? null : authCursor.peek();
            AuditEntry board = boardCursor == null ? null : boardCursor.peek();
            if (auth == null && board == null) {
                break;
            }
            AuditEntry chosen;
            if (auth == null) {
                chosen = board;
            } else if (board == null) {
                chosen = auth;
            } else {
                chosen = compareEntries(auth, board) <= 0 ? auth : board;
            }
            if (chosen == auth) {
                authCursor.consume();
            } else {
                boardCursor.consume();
            }
            result.add(chosen);
        }
        return result;
    }

    private static int compareEntries(AuditEntry left, AuditEntry right) {
        int byTime = right.item().occurredAt().compareTo(left.item().occurredAt());
        if (byTime != 0) {
            return byTime;
        }
        int bySource = left.item().source().compareTo(right.item().source());
        if (bySource != 0) {
            return bySource;
        }
        return UuidOrder.compareUnsigned(right.localId(), left.localId());
    }

    private UUID parseWorkspaceId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidAuditFilterException("workspaceId is required.");
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw new InvalidAuditFilterException("workspaceId must be a valid UUID.");
        }
    }

    private AuditFilter parseFilter(
            UUID workspaceId,
            String sourceRaw,
            String actorRaw,
            String actionRaw,
            String fromRaw,
            String toRaw,
            String cutoffRaw) {
        AuditEventSource source = null;
        if (sourceRaw != null) {
            try {
                source = AuditEventSource.valueOf(sourceRaw);
            } catch (IllegalArgumentException ex) {
                throw new InvalidAuditFilterException("source must be AUTH or BOARD.");
            }
        }
        UUID actorId = null;
        if (actorRaw != null) {
            try {
                actorId = UUID.fromString(actorRaw);
            } catch (IllegalArgumentException ex) {
                throw new InvalidAuditFilterException("actor must be a valid UUID.");
            }
        }
        String action = null;
        if (actionRaw != null) {
            if (!AUTH_ACTIONS.contains(actionRaw) && !BOARD_ACTIONS.contains(actionRaw)) {
                throw new InvalidAuditFilterException("action is not allowlisted.");
            }
            action = actionRaw;
        }
        Instant from = parseInstant(fromRaw, "from");
        Instant to = parseInstant(toRaw, "to");
        Instant now = clock.instant();
        Instant cutoff = cutoffRaw == null
                ? now.truncatedTo(ChronoUnit.MICROS)
                : parseInstant(cutoffRaw, "cutoff").truncatedTo(ChronoUnit.MICROS);
        if (cutoff.isAfter(now.plusSeconds(5))) {
            throw new InvalidAuditFilterException("cutoff is too far in the future.");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new InvalidAuditFilterException("from must not be after to.");
        }
        if (from != null && from.isAfter(cutoff)) {
            throw new InvalidAuditFilterException("from must not be after cutoff.");
        }
        return new AuditFilter(workspaceId, source, actorId, action, from, to, cutoff);
    }

    private static Instant parseInstant(String raw, String name) {
        if (raw == null) {
            return null;
        }
        try {
            return Instant.parse(raw);
        } catch (Exception ex) {
            throw new InvalidAuditFilterException(name + " must be an ISO-8601 UTC instant.");
        }
    }

    private static int parsePage(String raw) {
        if (raw == null) {
            return 0;
        }
        int page;
        try {
            page = Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new InvalidAuditFilterException("page must be between 0 and 199.");
        }
        if (page < 0 || page > MAX_PAGE) {
            throw new InvalidAuditFilterException("page must be between 0 and 199.");
        }
        return page;
    }

    private static String validateFormat(String raw) {
        if (raw == null) {
            throw new InvalidExportFormatException("format must be csv or json.");
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (!"csv".equals(lower) && !"json".equals(lower)) {
            throw new InvalidExportFormatException("format must be csv or json.");
        }
        return lower;
    }

    private List<String> parseChangedFields(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("[")) {
            try {
                List<String> parsed = objectMapper.readValue(trimmed, new TypeReference<List<String>>() {});
                return sortedFields(parsed);
            } catch (Exception ignored) {
                // fall through to comma-separated parsing
            }
        }
        List<String> values = new ArrayList<>();
        for (String part : trimmed.split(",")) {
            if (!part.isBlank()) {
                values.add(part.trim());
            }
        }
        return sortedFields(values);
    }

    private static List<String> sortedFields(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String value : raw) {
            if (value != null && !value.isBlank()) {
                unique.add(value.trim());
            }
        }
        List<String> sorted = new ArrayList<>(unique);
        sorted.sort(Comparator.naturalOrder());
        return List.copyOf(sorted);
    }

    private AuditEntry mapAuth(WorkspaceSecurityAuditEventEntity entity) {
        AuditActorKind actorKind;
        try {
            actorKind = AuditActorKind.valueOf(entity.getActorKind());
        } catch (Exception ex) {
            actorKind = AuditActorKind.USER;
        }
        UUID actorId = entity.getActorId();
        if (actorKind == AuditActorKind.DELETED_USER && actorId == null) {
            actorId = DeletedUser.ID;
        }
        AuditLogItem item = new AuditLogItem(
                "AUTH:" + entity.getId(),
                AuditEventSource.AUTH,
                entity.getAction(),
                entity.getResourceType(),
                entity.getResourceId(),
                actorKind,
                actorId,
                parseChangedFields(entity.getChangedFields()),
                entity.getCreatedAt());
        return new AuditEntry(entity.getId(), item);
    }

    private AuditEntry mapBoard(BoardAuditProjectionItem entity) {
        AuditActorKind actorKind = switch (entity.actorKind()) {
            case USER -> AuditActorKind.USER;
            case DELETED_USER -> AuditActorKind.DELETED_USER;
            case SYSTEM_GIT -> AuditActorKind.SYSTEM_GIT;
        };
        UUID actorId = entity.actorId();
        if (actorKind == AuditActorKind.SYSTEM_GIT) {
            actorId = null;
        } else if (actorKind == AuditActorKind.DELETED_USER && actorId == null) {
            actorId = DeletedUser.ID;
        }
        AuditLogItem item = new AuditLogItem(
                "BOARD:" + entity.localId(),
                AuditEventSource.BOARD,
                entity.action(),
                entity.resourceType(),
                entity.resourceId(),
                actorKind,
                actorId,
                sortedFields(entity.changedFields()),
                entity.occurredAt());
        return new AuditEntry(entity.localId(), item);
    }

    private final class AuthCursor {
        private final AuditFilter filter;
        private final int maxTotal;
        private List<WorkspaceSecurityAuditEventEntity> batch = List.of();
        private int index;
        private int fetched;
        private boolean hasMore = true;
        private Instant lastOccurredAt;
        private UUID lastLocalId;

        private AuthCursor(AuditFilter filter, int maxTotal) {
            this.filter = filter;
            this.maxTotal = maxTotal;
        }

        private AuditEntry peek() {
            while (true) {
                if (index < batch.size()) {
                    return mapAuth(batch.get(index));
                }
                if (!loadNext()) {
                    return null;
                }
            }
        }

        private void consume() {
            if (index < batch.size()) {
                index++;
            }
        }

        private boolean loadNext() {
            if (!hasMore || fetched >= maxTotal) {
                return false;
            }
            int limit = Math.min(BATCH_SIZE, maxTotal - fetched);
            boolean actorFilter = filter.actorId() != null;
            boolean deletedActor = actorFilter && DeletedUser.ID.equals(filter.actorId());
            List<WorkspaceSecurityAuditEventEntity> rows = securityAuditRepository.findAuditBatch(
                    filter.workspaceId(),
                    actorFilter,
                    filter.actorId(),
                    deletedActor,
                    filter.action(),
                    filter.from(),
                    filter.to(),
                    filter.cutoff(),
                    lastOccurredAt,
                    lastLocalId,
                    PageRequest.of(0, limit));
            if (rows == null || rows.isEmpty()) {
                hasMore = false;
                return false;
            }
            batch = rows;
            index = 0;
            fetched += rows.size();
            WorkspaceSecurityAuditEventEntity last = rows.get(rows.size() - 1);
            lastOccurredAt = last.getCreatedAt().truncatedTo(ChronoUnit.MICROS);
            lastLocalId = last.getId();
            hasMore = rows.size() == limit && fetched < maxTotal;
            return true;
        }
    }

    private final class BoardCursor {
        private final AuditFilter filter;
        private final int maxTotal;
        private List<BoardAuditProjectionItem> batch = List.of();
        private int index;
        private int fetched;
        private boolean hasMore = true;
        private Instant lastOccurredAt;
        private UUID lastLocalId;

        private BoardCursor(AuditFilter filter, int maxTotal) {
            this.filter = filter;
            this.maxTotal = maxTotal;
        }

        private AuditEntry peek() {
            while (true) {
                while (index < batch.size()) {
                    BoardAuditProjectionItem candidate = batch.get(index);
                    if (accepts(candidate)) {
                        return mapBoard(candidate);
                    }
                    index++;
                }
                if (!loadNext()) {
                    return null;
                }
            }
        }

        private void consume() {
            if (index < batch.size()) {
                index++;
            }
        }

        /** Reads every row the merge can need, so that {@link #peek} calls Board no more. */
        private void readAll() {
            List<BoardAuditProjectionItem> all = new ArrayList<>();
            while (loadNext()) {
                all.addAll(batch);
            }
            batch = all;
            index = 0;
        }

        private boolean accepts(BoardAuditProjectionItem item) {
            if (filter.action() != null && !filter.action().equals(item.action())) {
                return false;
            }
            if (filter.from() != null && item.occurredAt().isBefore(filter.from())) {
                return false;
            }
            if (filter.to() != null && item.occurredAt().isAfter(filter.to())) {
                return false;
            }
            if (item.occurredAt().isAfter(filter.cutoff())) {
                return false;
            }
            if (filter.actorId() != null) {
                if (item.actorKind() == BoardAuditActorKind.SYSTEM_GIT) {
                    return false;
                }
                if (DeletedUser.ID.equals(filter.actorId())) {
                    return item.actorKind() == BoardAuditActorKind.DELETED_USER;
                }
                return item.actorKind() == BoardAuditActorKind.USER
                        && filter.actorId().equals(item.actorId());
            }
            return true;
        }

        private boolean loadNext() {
            if (!hasMore || fetched >= maxTotal) {
                return false;
            }
            int limit = Math.min(BATCH_SIZE, maxTotal - fetched);
            String boardAction = filter.action() != null && BOARD_ACTIONS.contains(filter.action())
                    ? filter.action()
                    : null;
            WorkspaceAuditSlice slice = boardAuditSource.read(new WorkspaceAuditSliceQuery(
                    filter.workspaceId(),
                    filter.actorId(),
                    boardAction,
                    filter.from(),
                    filter.to(),
                    filter.cutoff(),
                    lastOccurredAt,
                    lastLocalId,
                    limit));
            if (slice == null || slice.items() == null || slice.items().isEmpty()) {
                hasMore = false;
                return false;
            }
            batch = slice.items();
            index = 0;
            fetched += batch.size();
            BoardAuditProjectionItem last = batch.get(batch.size() - 1);
            lastOccurredAt = last.occurredAt().truncatedTo(ChronoUnit.MICROS);
            lastLocalId = last.localId();
            hasMore = slice.hasMore() && fetched < maxTotal;
            return true;
        }
    }

    private record AuditFilter(
            UUID workspaceId,
            AuditEventSource source,
            UUID actorId,
            String action,
            Instant from,
            Instant to,
            Instant cutoff) {
    }

    private record AuditEntry(UUID localId, AuditLogItem item) {
        private AuditEntry {
            Objects.requireNonNull(localId, "localId must not be null");
            Objects.requireNonNull(item, "item must not be null");
        }
    }

    private record PreparedExport(byte[] content, String contentType, String filename) {
    }

    /** Buffered export lease: release admission slots only after the response has been written. */
    public static final class ExportBuffer implements AutoCloseable {
        private final byte[] content;
        private final String contentType;
        private final String filename;
        private final Runnable onClose;

        private ExportBuffer(byte[] content, String contentType, String filename, Runnable onClose) {
            this.content = content;
            this.contentType = contentType;
            this.filename = filename;
            this.onClose = onClose;
        }

        public byte[] content() {
            return content;
        }

        public String contentType() {
            return contentType;
        }

        public String filename() {
            return filename;
        }

        @Override
        public void close() {
            onClose.run();
        }
    }
}
