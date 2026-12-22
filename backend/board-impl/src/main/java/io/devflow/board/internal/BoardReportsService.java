package io.devflow.board.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BurndownDayPoint;
import io.devflow.board.api.BurndownReportResponse;
import io.devflow.board.api.CfdDayPoint;
import io.devflow.board.api.CfdReportResponse;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.DurationHistogramBucket;
import io.devflow.board.api.DurationReportResponse;
import io.devflow.board.api.SprintStatus;
import io.devflow.board.api.WorkloadMemberItem;
import io.devflow.board.api.WorkloadReportResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Read-only SQL-aggregated service powering Cycle Time, Lead Time, Cumulative Flow (CFD),
 * Sprint Burndown, and Developer Workload reports.
 *
 * <p>Authentication, rate limiting, parameter validation, and workspace membership checks execute
 * before opening a bounded 5-second read-only transaction. Cross-module user name resolution via
 * {@link AuthApi} executes outside the board read transaction.
 */
@Service
public class BoardReportsService {

    static final int MIN_WINDOW_DAYS = 7;
    static final int MAX_WINDOW_DAYS = 90;
    static final int DEFAULT_MAX_TASKS = 5;
    static final int DEFAULT_MAX_POINTS = 13;
    static final int MAX_THRESHOLD_TASKS = 500;
    static final int MAX_THRESHOLD_POINTS = 1_000;
    private static final int MAX_BURNDOWN_SPAN_DAYS = 365;

    private final NamedParameterJdbcTemplate jdbc;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAnalyticsRateLimiter rateLimiter;
    private final AuthApi authApi;
    private final MeterRegistry metrics;
    private final TransactionTemplate readTx;
    private final Clock clock;

    @Autowired
    public BoardReportsService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            AuthApi authApi,
            MeterRegistry metrics,
            PlatformTransactionManager transactionManager,
            ObjectProvider<Clock> clockProvider) {
        this(jdbcTemplate, actorProvider, permissionService, rateLimiter, authApi, metrics,
                transactionManager, clockProvider.getIfAvailable(Clock::systemUTC));
    }

    BoardReportsService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            AuthApi authApi,
            MeterRegistry metrics,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.rateLimiter = rateLimiter;
        this.authApi = authApi;
        this.metrics = metrics;
        this.clock = clock;
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readTx.setTimeout(5);
    }

    public DurationReportResponse getCycleTime(UUID boardId, int days, UUID sprintId) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            validateWindowDays(days);
            requireAccessibleBoard(boardId, actorId);
            return readTx.execute(ignored -> computeCycleTime(boardId, days, sprintId));
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetrics("cycle_time", outcome, start);
        }
    }

    public DurationReportResponse getLeadTime(UUID boardId, int days, UUID sprintId) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            validateWindowDays(days);
            requireAccessibleBoard(boardId, actorId);
            return readTx.execute(ignored -> computeLeadTime(boardId, days, sprintId));
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetrics("lead_time", outcome, start);
        }
    }

    public CfdReportResponse getCfd(UUID boardId, int days, UUID sprintId) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            validateWindowDays(days);
            requireAccessibleBoard(boardId, actorId);
            return readTx.execute(ignored -> computeCfd(boardId, days, sprintId));
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetrics("cfd", outcome, start);
        }
    }

    public BurndownReportResponse getBurndown(UUID boardId, UUID sprintId) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            requireAccessibleBoard(boardId, actorId);
            return readTx.execute(ignored -> computeBurndown(boardId, sprintId));
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetrics("burndown", outcome, start);
        }
    }

    public WorkloadReportResponse getWorkload(UUID boardId, UUID sprintId, int maxTasks, int maxPoints) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            validateThresholds(maxTasks, maxPoints);
            requireAccessibleBoard(boardId, actorId);
            RawWorkloadResult raw = readTx.execute(ignored -> computeWorkload(boardId, sprintId, maxTasks, maxPoints));
            return enrichWorkloadNames(raw);
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetrics("workload", outcome, start);
        }
    }

    private DurationReportResponse computeCycleTime(UUID boardId, int days, UUID sprintId) {
        if (sprintId != null) {
            requireSprintOnBoard(boardId, sprintId);
        }
        Instant now = clock.instant();
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate firstDate = today.minusDays(days - 1L);
        Instant windowStart = firstDate.atStartOfDay(ZoneOffset.UTC).toInstant();

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("boardId", boardId)
                .addValue("windowStart", Timestamp.from(windowStart))
                .addValue("windowEnd", Timestamp.from(now));

        String sprintClause = "";
        if (sprintId != null) {
            sprintClause = " AND t.sprint_id = :sprintId ";
            params.addValue("sprintId", sprintId);
        }

        String sql = """
                WITH task_done AS (
                    SELECT tr.task_id, MAX(tr.occurred_at) AS done_at
                    FROM task_status_transitions tr
                    JOIN tasks t ON t.id = tr.task_id
                    JOIN columns c ON c.id = t.column_id
                    WHERE tr.board_id = :boardId
                      AND NOT t.is_archived
                      AND c.status_category = 'DONE'
                      AND tr.to_category = 'DONE'
                """ + sprintClause + """
                    GROUP BY tr.task_id
                    HAVING MAX(tr.occurred_at) >= :windowStart AND MAX(tr.occurred_at) <= :windowEnd
                ),
                task_started AS (
                    SELECT tr.task_id, MIN(tr.occurred_at) AS first_in_progress_at
                    FROM task_status_transitions tr
                    JOIN task_done d ON d.task_id = tr.task_id
                    WHERE tr.board_id = :boardId
                      AND tr.to_category = 'IN_PROGRESS'
                      AND tr.occurred_at <= d.done_at
                    GROUP BY tr.task_id
                )
                SELECT GREATEST(0.0, (EXTRACT(EPOCH FROM d.done_at) - EXTRACT(EPOCH FROM s.first_in_progress_at)) / 3600.0) AS hours
                FROM task_done d
                JOIN task_started s ON s.task_id = d.task_id
                ORDER BY hours ASC
                """;

        List<Double> hours = jdbc.query(sql, params, (rs, rowNum) -> rs.getDouble("hours"));
        return summarizeDurations(boardId, sprintId, now, days, hours);
    }

    private DurationReportResponse computeLeadTime(UUID boardId, int days, UUID sprintId) {
        if (sprintId != null) {
            requireSprintOnBoard(boardId, sprintId);
        }
        Instant now = clock.instant();
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate firstDate = today.minusDays(days - 1L);
        Instant windowStart = firstDate.atStartOfDay(ZoneOffset.UTC).toInstant();

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("boardId", boardId)
                .addValue("windowStart", Timestamp.from(windowStart))
                .addValue("windowEnd", Timestamp.from(now));

        String sprintClause = "";
        if (sprintId != null) {
            sprintClause = " AND t.sprint_id = :sprintId ";
            params.addValue("sprintId", sprintId);
        }

        String sql = """
                WITH task_done AS (
                    SELECT tr.task_id, MAX(tr.occurred_at) AS done_at
                    FROM task_status_transitions tr
                    JOIN tasks t ON t.id = tr.task_id
                    JOIN columns c ON c.id = t.column_id
                    WHERE tr.board_id = :boardId
                      AND NOT t.is_archived
                      AND c.status_category = 'DONE'
                      AND tr.to_category = 'DONE'
                """ + sprintClause + """
                    GROUP BY tr.task_id
                    HAVING MAX(tr.occurred_at) >= :windowStart AND MAX(tr.occurred_at) <= :windowEnd
                )
                SELECT GREATEST(0.0, (EXTRACT(EPOCH FROM d.done_at) - EXTRACT(EPOCH FROM t.created_at)) / 3600.0) AS hours
                FROM task_done d
                JOIN tasks t ON t.id = d.task_id
                ORDER BY hours ASC
                """;

        List<Double> hours = jdbc.query(sql, params, (rs, rowNum) -> rs.getDouble("hours"));
        return summarizeDurations(boardId, sprintId, now, days, hours);
    }

    private CfdReportResponse computeCfd(UUID boardId, int days, UUID sprintId) {
        if (sprintId != null) {
            requireSprintOnBoard(boardId, sprintId);
        }
        Instant now = clock.instant();
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate firstDate = today.minusDays(days - 1L);
        Instant windowStart = firstDate.atStartOfDay(ZoneOffset.UTC).toInstant();

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("boardId", boardId)
                .addValue("windowStart", Timestamp.from(windowStart))
                .addValue("windowEnd", Timestamp.from(now));

        String sprintClause = "";
        if (sprintId != null) {
            sprintClause = " AND t.sprint_id = :sprintId ";
            params.addValue("sprintId", sprintId);
        }

        Map<UUID, ColumnStatusCategory> stateByTask = new HashMap<>();
        EnumMap<ColumnStatusCategory, Long> counts = emptyCategoryCounts();

        String initialSql = """
                WITH ranked AS (
                    SELECT tr.task_id, tr.to_category,
                           ROW_NUMBER() OVER (PARTITION BY tr.task_id ORDER BY tr.occurred_at DESC, tr.id DESC) AS rn
                    FROM task_status_transitions tr
                    JOIN tasks t ON t.id = tr.task_id
                    WHERE tr.board_id = :boardId
                      AND NOT t.is_archived
                      AND tr.occurred_at < :windowStart
                """ + sprintClause + """
                )
                SELECT task_id, to_category FROM ranked WHERE rn = 1
                """;

        jdbc.query(initialSql, params, rs -> {
            UUID taskId = rs.getObject("task_id", UUID.class);
            ColumnStatusCategory category = ColumnStatusCategory.valueOf(rs.getString("to_category"));
            stateByTask.put(taskId, category);
            counts.merge(category, 1L, Long::sum);
        });

        String windowSql = """
                SELECT tr.task_id, tr.to_category, tr.occurred_at
                FROM task_status_transitions tr
                JOIN tasks t ON t.id = tr.task_id
                WHERE tr.board_id = :boardId
                  AND NOT t.is_archived
                  AND tr.occurred_at >= :windowStart
                  AND tr.occurred_at <= :windowEnd
                """ + sprintClause + """
                ORDER BY tr.occurred_at ASC, tr.id ASC
                """;

        List<TransitionRow> events = jdbc.query(windowSql, params, (rs, rowNum) -> new TransitionRow(
                rs.getObject("task_id", UUID.class),
                ColumnStatusCategory.valueOf(rs.getString("to_category")),
                toInstant(rs.getTimestamp("occurred_at"))));

        List<CfdDayPoint> series = new ArrayList<>(days);
        int cursor = 0;
        for (int i = 0; i < days; i++) {
            LocalDate day = firstDate.plusDays(i);
            Instant dayEndExclusive = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            while (cursor < events.size() && events.get(cursor).occurredAt().isBefore(dayEndExclusive)) {
                TransitionRow event = events.get(cursor++);
                ColumnStatusCategory previous = stateByTask.put(event.taskId(), event.toCategory());
                if (previous != null) {
                    counts.merge(previous, -1L, Long::sum);
                }
                counts.merge(event.toCategory(), 1L, Long::sum);
            }
            series.add(new CfdDayPoint(
                    day,
                    counts.get(ColumnStatusCategory.TODO),
                    counts.get(ColumnStatusCategory.IN_PROGRESS),
                    counts.get(ColumnStatusCategory.IN_REVIEW),
                    counts.get(ColumnStatusCategory.DONE)));
        }

        return new CfdReportResponse(boardId, sprintId, now, days, series);
    }

    private BurndownReportResponse computeBurndown(UUID boardId, UUID requestedSprintId) {
        Instant now = clock.instant();
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();

        SprintRow sprint = requestedSprintId != null
                ? requireSprintOnBoard(boardId, requestedSprintId)
                : findDefaultBurndownSprint(boardId);

        if (sprint == null) {
            return new BurndownReportResponse(
                    boardId, null, null, null, null, null, now, 0, 0, 0, 0, List.of());
        }

        LocalDate startDate = sprint.startDate() != null
                ? sprint.startDate()
                : (sprint.startedAt() != null
                        ? sprint.startedAt().atZone(ZoneOffset.UTC).toLocalDate()
                        : sprint.createdAt().atZone(ZoneOffset.UTC).toLocalDate());
        LocalDate endDate = sprint.endDate() != null ? sprint.endDate() : startDate.plusDays(13);
        if (endDate.isBefore(startDate)) {
            endDate = startDate;
        }
        long spanDays = Math.min(ChronoUnit.DAYS.between(startDate, endDate), MAX_BURNDOWN_SPAN_DAYS);
        endDate = startDate.plusDays(spanDays);

        List<SprintTaskRow> sprintTasks = jdbc.query("""
                SELECT t.id, COALESCE(t.story_points, 0) AS story_points, c.status_category
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = :boardId
                  AND t.sprint_id = :sprintId
                  AND NOT t.is_archived
                """, Map.of("boardId", boardId, "sprintId", sprint.id()), (rs, rowNum) -> new SprintTaskRow(
                rs.getObject("id", UUID.class),
                rs.getInt("story_points"),
                ColumnStatusCategory.valueOf(rs.getString("status_category"))));

        int totalTasks = sprintTasks.size();
        int completedTasks = 0;
        int totalPoints = 0;
        int completedPoints = 0;
        Map<UUID, Integer> pointsByTask = new HashMap<>();
        for (SprintTaskRow row : sprintTasks) {
            pointsByTask.put(row.taskId(), row.storyPoints());
            totalPoints += row.storyPoints();
            if (row.currentCategory() == ColumnStatusCategory.DONE) {
                completedTasks++;
                completedPoints += row.storyPoints();
            }
        }

        List<TransitionRow> transitions = sprintTasks.isEmpty() ? List.of() : jdbc.query("""
                SELECT tr.task_id, tr.to_category, tr.occurred_at
                FROM task_status_transitions tr
                WHERE tr.board_id = :boardId
                  AND tr.task_id IN (:taskIds)
                  AND tr.occurred_at <= :now
                ORDER BY tr.occurred_at ASC, tr.id ASC
                """, new MapSqlParameterSource()
                .addValue("boardId", boardId)
                .addValue("taskIds", pointsByTask.keySet())
                .addValue("now", Timestamp.from(now)), (rs, rowNum) -> new TransitionRow(
                rs.getObject("task_id", UUID.class),
                ColumnStatusCategory.valueOf(rs.getString("to_category")),
                toInstant(rs.getTimestamp("occurred_at"))));

        Map<UUID, ColumnStatusCategory> stateByTask = new HashMap<>();
        int cursor = 0;
        int totalDays = (int) spanDays;
        List<BurndownDayPoint> series = new ArrayList<>(totalDays + 1);

        for (int i = 0; i <= totalDays; i++) {
            LocalDate day = startDate.plusDays(i);
            double idealRemainingPoints = totalDays == 0
                    ? 0.0
                    : round2(totalPoints * (1.0 - ((double) i / totalDays)));
            double idealRemainingTasks = totalDays == 0
                    ? 0.0
                    : round2(totalTasks * (1.0 - ((double) i / totalDays)));

            if (day.isAfter(today)) {
                series.add(new BurndownDayPoint(day, idealRemainingPoints, null, idealRemainingTasks, null));
                continue;
            }

            Instant dayEndExclusive = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            while (cursor < transitions.size() && transitions.get(cursor).occurredAt().isBefore(dayEndExclusive)) {
                TransitionRow event = transitions.get(cursor++);
                stateByTask.put(event.taskId(), event.toCategory());
            }

            int remainingTasks = 0;
            int remainingPoints = 0;
            for (SprintTaskRow row : sprintTasks) {
                ColumnStatusCategory state = stateByTask.get(row.taskId());
                if (state != ColumnStatusCategory.DONE) {
                    remainingTasks++;
                    remainingPoints += row.storyPoints();
                }
            }
            series.add(new BurndownDayPoint(
                    day, idealRemainingPoints, remainingPoints, idealRemainingTasks, remainingTasks));
        }

        return new BurndownReportResponse(
                boardId,
                sprint.id(),
                sprint.name(),
                sprint.status(),
                startDate,
                endDate,
                now,
                totalTasks,
                completedTasks,
                totalPoints,
                completedPoints,
                series);
    }

    private RawWorkloadResult computeWorkload(UUID boardId, UUID sprintId, int maxTasks, int maxPoints) {
        if (sprintId != null) {
            requireSprintOnBoard(boardId, sprintId);
        }
        Instant now = clock.instant();
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("boardId", boardId)
                .addValue("now", Timestamp.from(now));

        String sprintClause = "";
        if (sprintId != null) {
            sprintClause = " AND t.sprint_id = :sprintId ";
            params.addValue("sprintId", sprintId);
        }

        String totalsSql = """
                SELECT COUNT(*) AS total_tasks,
                       COALESCE(SUM(t.story_points), 0) AS total_points,
                       SUM(CASE WHEN t.assignee_id IS NULL
                                 AND NOT EXISTS (SELECT 1 FROM task_assignees ta WHERE ta.task_id = t.id)
                                THEN 1 ELSE 0 END) AS unassigned_tasks,
                       COALESCE(SUM(CASE WHEN t.assignee_id IS NULL
                                          AND NOT EXISTS (SELECT 1 FROM task_assignees ta WHERE ta.task_id = t.id)
                                         THEN t.story_points ELSE 0 END), 0) AS unassigned_points,
                       SUM(CASE WHEN t.assignee_id IS NULL
                                 AND NOT EXISTS (SELECT 1 FROM task_assignees ta WHERE ta.task_id = t.id)
                                 AND t.due_date IS NOT NULL AND t.due_date < :now
                                THEN 1 ELSE 0 END) AS unassigned_overdue
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = :boardId
                  AND NOT t.is_archived
                  AND c.status_category <> 'DONE'
                """ + sprintClause;

        WorkloadTotals totals = jdbc.queryForObject(totalsSql, params, (rs, rowNum) -> new WorkloadTotals(
                rs.getInt("total_tasks"),
                rs.getInt("total_points"),
                rs.getInt("unassigned_tasks"),
                rs.getInt("unassigned_points"),
                rs.getInt("unassigned_overdue")));
        if (totals == null) {
            totals = new WorkloadTotals(0, 0, 0, 0, 0);
        }

        String memberSql = """
                WITH effective_assignees AS (
                    SELECT ta.task_id, ta.user_id
                    FROM task_assignees ta
                    UNION
                    SELECT t2.id AS task_id, t2.assignee_id AS user_id
                    FROM tasks t2
                    WHERE t2.assignee_id IS NOT NULL
                      AND NOT EXISTS (SELECT 1 FROM task_assignees ta2 WHERE ta2.task_id = t2.id)
                )
                SELECT ea.user_id AS assignee_id,
                       COUNT(*) AS task_count,
                       COALESCE(SUM(t.story_points), 0) AS story_points,
                       SUM(CASE WHEN t.due_date IS NOT NULL AND t.due_date < :now THEN 1 ELSE 0 END) AS overdue_count
                FROM effective_assignees ea
                JOIN tasks t ON t.id = ea.task_id
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = :boardId
                  AND NOT t.is_archived
                  AND c.status_category <> 'DONE'
                """ + sprintClause + """
                GROUP BY ea.user_id
                """;

        List<WorkloadRow> memberRows = jdbc.query(memberSql, params, (rs, rowNum) -> new WorkloadRow(
                rs.getObject("assignee_id", UUID.class),
                rs.getInt("task_count"),
                rs.getInt("story_points"),
                rs.getInt("overdue_count")));

        return new RawWorkloadResult(
                boardId, sprintId, now, maxTasks, maxPoints,
                totals.totalTasks(), totals.totalPoints(),
                totals.unassignedTasks(), totals.unassignedPoints(), totals.unassignedOverdue(),
                memberRows);
    }

    private WorkloadReportResponse enrichWorkloadNames(RawWorkloadResult raw) {
        List<UUID> assigneeIds = raw.memberRows().stream().map(WorkloadRow::assigneeId).toList();
        Map<UUID, UserSummary> usersById = authApi.findUsers(assigneeIds);
        List<WorkloadMemberItem> members = new ArrayList<>(raw.memberRows().size());
        int overloadedCount = 0;
        for (WorkloadRow row : raw.memberRows()) {
            boolean overloaded = row.taskCount() > raw.maxTasks() || row.storyPoints() > raw.maxPoints();
            if (overloaded) {
                overloadedCount++;
            }
            UserSummary summary = usersById.get(row.assigneeId());
            String fullName = summary == null ? null : summary.fullName();
            members.add(new WorkloadMemberItem(
                    row.assigneeId(),
                    fullName,
                    row.taskCount(),
                    row.storyPoints(),
                    row.overdueCount(),
                    overloaded));
        }

        members.sort(Comparator
                .comparing(WorkloadMemberItem::overloaded).reversed()
                .thenComparing(Comparator.comparingInt(WorkloadMemberItem::storyPoints).reversed())
                .thenComparing(Comparator.comparingInt(WorkloadMemberItem::taskCount).reversed())
                .thenComparing(WorkloadMemberItem::assigneeId));

        return new WorkloadReportResponse(
                raw.boardId(),
                raw.sprintId(),
                raw.generatedAt(),
                raw.maxTasks(),
                raw.maxPoints(),
                raw.totalActiveTasks(),
                raw.totalActivePoints(),
                raw.unassignedTasks(),
                raw.unassignedPoints(),
                raw.unassignedOverdue(),
                overloadedCount,
                members);
    }

    static DurationReportResponse summarizeDurations(
            UUID boardId, UUID sprintId, Instant generatedAt, int windowDays, List<Double> sortedHours) {
        long[] bucketCounts = new long[5];
        double sum = 0.0;
        for (double value : sortedHours) {
            double nonNegative = Math.max(0.0, value);
            sum += nonNegative;
            if (nonNegative < 4.0) {
                bucketCounts[0]++;
            } else if (nonNegative < 24.0) {
                bucketCounts[1]++;
            } else if (nonNegative < 72.0) {
                bucketCounts[2]++;
            } else if (nonNegative < 168.0) {
                bucketCounts[3]++;
            } else {
                bucketCounts[4]++;
            }
        }

        int n = sortedHours.size();
        double avg = n == 0 ? 0.0 : round2(sum / n);
        double median = n == 0 ? 0.0 : round2(percentile(sortedHours, 0.50));
        double p85 = n == 0 ? 0.0 : round2(percentile(sortedHours, 0.85));

        List<DurationHistogramBucket> histogram = List.of(
                new DurationHistogramBucket("< 4h", 0.0, 4.0, bucketCounts[0]),
                new DurationHistogramBucket("4h - 24h", 4.0, 24.0, bucketCounts[1]),
                new DurationHistogramBucket("1d - 3d", 24.0, 72.0, bucketCounts[2]),
                new DurationHistogramBucket("3d - 7d", 72.0, 168.0, bucketCounts[3]),
                new DurationHistogramBucket("> 7d", 168.0, null, bucketCounts[4]));

        return new DurationReportResponse(
                boardId, sprintId, generatedAt, windowDays, n, avg, median, p85, histogram);
    }

    static double percentile(List<Double> sortedAscending, double p) {
        int n = sortedAscending.size();
        if (n == 0) {
            return 0.0;
        }
        if (n == 1) {
            return Math.max(0.0, sortedAscending.get(0));
        }
        double pos = p * (n - 1);
        int lo = (int) Math.floor(pos);
        int hi = (int) Math.ceil(pos);
        double frac = pos - lo;
        double lower = Math.max(0.0, sortedAscending.get(lo));
        double upper = Math.max(0.0, sortedAscending.get(hi));
        return lower + frac * (upper - lower);
    }

    private SprintRow requireSprintOnBoard(UUID boardId, UUID sprintId) {
        List<SprintRow> rows = jdbc.query("""
                SELECT id, name, status, start_date, end_date, started_at, completed_at, created_at
                FROM sprints
                WHERE id = :sprintId AND board_id = :boardId
                """, Map.of("sprintId", sprintId, "boardId", boardId), (rs, rowNum) -> mapSprintRow(rs));
        if (rows.isEmpty()) {
            throw BoardApiException.notFound();
        }
        return rows.get(0);
    }

    private SprintRow findDefaultBurndownSprint(UUID boardId) {
        List<SprintRow> active = jdbc.query("""
                SELECT id, name, status, start_date, end_date, started_at, completed_at, created_at
                FROM sprints
                WHERE board_id = :boardId AND status = 'ACTIVE'
                ORDER BY started_at DESC, id DESC
                LIMIT 1
                """, Map.of("boardId", boardId), (rs, rowNum) -> mapSprintRow(rs));
        if (!active.isEmpty()) {
            return active.get(0);
        }
        List<SprintRow> completed = jdbc.query("""
                SELECT id, name, status, start_date, end_date, started_at, completed_at, created_at
                FROM sprints
                WHERE board_id = :boardId AND status = 'COMPLETED'
                ORDER BY completed_at DESC, id DESC
                LIMIT 1
                """, Map.of("boardId", boardId), (rs, rowNum) -> mapSprintRow(rs));
        if (!completed.isEmpty()) {
            return completed.get(0);
        }
        List<SprintRow> planned = jdbc.query("""
                SELECT id, name, status, start_date, end_date, started_at, completed_at, created_at
                FROM sprints
                WHERE board_id = :boardId
                ORDER BY created_at DESC, id DESC
                LIMIT 1
                """, Map.of("boardId", boardId), (rs, rowNum) -> mapSprintRow(rs));
        return planned.isEmpty() ? null : planned.get(0);
    }

    private static SprintRow mapSprintRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new SprintRow(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                SprintStatus.valueOf(rs.getString("status")),
                toLocalDate(rs.getDate("start_date")),
                toLocalDate(rs.getDate("end_date")),
                toInstant(rs.getTimestamp("started_at")),
                toInstant(rs.getTimestamp("completed_at")),
                toInstant(rs.getTimestamp("created_at")));
    }

    private void requireAccessibleBoard(UUID boardId, UUID actorId) {
        if (boardId == null) {
            throw BoardApiException.notFound();
        }
        List<UUID> workspaces = jdbc.query(
                "SELECT workspace_id FROM boards WHERE id = :boardId",
                Map.of("boardId", boardId),
                (rs, n) -> rs.getObject("workspace_id", UUID.class));
        if (workspaces.isEmpty()) {
            throw BoardApiException.notFound();
        }
        if (!permissionService.isMember(actorId, workspaces.get(0))) {
            throw BoardApiException.notFound();
        }
    }

    static void validateWindowDays(int days) {
        if (days < MIN_WINDOW_DAYS || days > MAX_WINDOW_DAYS) {
            throw BoardApiException.badRequest(
                    "INVALID_WINDOW_DAYS",
                    "days must be between " + MIN_WINDOW_DAYS + " and " + MAX_WINDOW_DAYS + ".");
        }
    }

    static void validateThresholds(int maxTasks, int maxPoints) {
        if (maxTasks < 1 || maxTasks > MAX_THRESHOLD_TASKS || maxPoints < 1 || maxPoints > MAX_THRESHOLD_POINTS) {
            throw BoardApiException.badRequest(
                    "INVALID_WORKLOAD_THRESHOLD",
                    "maxTasks must be 1.." + MAX_THRESHOLD_TASKS + " and maxPoints must be 1.." + MAX_THRESHOLD_POINTS + ".");
        }
    }

    private static EnumMap<ColumnStatusCategory, Long> emptyCategoryCounts() {
        EnumMap<ColumnStatusCategory, Long> counts = new EnumMap<>(ColumnStatusCategory.class);
        for (ColumnStatusCategory category : ColumnStatusCategory.values()) {
            counts.put(category, 0L);
        }
        return counts;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static LocalDate toLocalDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static String outcomeFor(BoardApiException ex) {
        return switch (ex.status().value()) {
            case 400 -> "invalid";
            case 401, 403, 404 -> "denied";
            case 429 -> "rate_limited";
            default -> "error";
        };
    }

    private void recordMetrics(String endpoint, String outcome, long startNanos) {
        try {
            metrics.counter("devflow.board.analytics.requests",
                    "endpoint", endpoint, "outcome", outcome).increment();
            Timer.builder("devflow.board.analytics.duration")
                    .tag("endpoint", endpoint)
                    .register(metrics)
                    .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) {
            // Observability failure must never break read API responses.
        }
    }

    private record TransitionRow(UUID taskId, ColumnStatusCategory toCategory, Instant occurredAt) {}

    private record SprintRow(
            UUID id,
            String name,
            SprintStatus status,
            LocalDate startDate,
            LocalDate endDate,
            Instant startedAt,
            Instant completedAt,
            Instant createdAt) {}

    private record SprintTaskRow(UUID taskId, int storyPoints, ColumnStatusCategory currentCategory) {}

    private record WorkloadRow(UUID assigneeId, int taskCount, int storyPoints, int overdueCount) {}

    private record WorkloadTotals(
            int totalTasks,
            int totalPoints,
            int unassignedTasks,
            int unassignedPoints,
            int unassignedOverdue) {}

    private record RawWorkloadResult(
            UUID boardId,
            UUID sprintId,
            Instant generatedAt,
            int maxTasks,
            int maxPoints,
            int totalActiveTasks,
            int totalActivePoints,
            int unassignedTasks,
            int unassignedPoints,
            int unassignedOverdue,
            List<WorkloadRow> memberRows) {}
}
