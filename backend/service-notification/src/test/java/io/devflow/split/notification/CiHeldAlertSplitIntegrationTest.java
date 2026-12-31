package io.devflow.split.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.common.event.CiAnalysisFinishedEvent;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.notification.internal.ChatWebhookQueue;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** D7 in the split: an alert waits for the analysis, and each recipient gets exactly one item. */
class CiHeldAlertSplitIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-30T04:00:00Z");
    private static final Duration DELAY = Duration.ofMinutes(5);
    private static final String SUMMARY = "A parser test failed after accepting an invalid date.";
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");

    private static DriverManagerDataSource data;
    private static JdbcTemplate jdbc;

    private final UUID workspace = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final List<String> phone = new CopyOnWriteArrayList<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final Map<UUID, Long> sequences = new HashMap<>();
    private boolean member = true;
    private boolean removed;
    private boolean ownersDown;
    private NotificationSplitConsumer consumer;

    @BeforeAll
    static void database() {
        POSTGRES.start();
        data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Flyway.configure().dataSource(data)
                .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath())
                .schemas("history").defaultSchema("public").load().migrate();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @BeforeEach
    void consumer() {
        jdbc.update("DELETE FROM ci_held_alerts");
        jdbc.update("DELETE FROM ci_analysis_results");
        consumer = build();
    }

    private NotificationSplitConsumer build() {
        return build(DELAY);
    }

    private NotificationSplitConsumer build(Duration delay) {
        var reads = new AssigneeOnlyReads() {
            @Override
            public Optional<UUID> activeBoardId(UUID in, UUID on) {
                return removed ? Optional.empty() : Optional.of(board);
            }

            @Override
            public boolean isWorkspaceMember(UUID in, UUID user) {
                return member;
            }

            @Override
            public List<UUID> currentOrderedAssigneeIds(UUID in, UUID on) {
                if (ownersDown) {
                    throw new IllegalStateException("Owner read unavailable");
                }
                return List.of(recipient);
            }
        };
        return new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null), reads,
                (type, user, on, item) -> phone.add(item.content()))
                .holdingCiAlerts(delay, meters);
    }

    @Test
    void anAlertWaitsForTheResultAndIsSentOnce() throws Exception {
        var chat = mock(ChatWebhookQueue.class);
        when(chat.wanted(any(), any(), any())).thenReturn(true);
        consumer = build().withChat(chat);

        consume(failed());
        consumer.sendDueCiAlerts(NOW);
        assertThat(items()).isEmpty();
        assertThat(phone).isEmpty();
        verify(chat, never()).queue(any(), any(), any());

        consume(finished("READY", false));
        consumer.sendDueCiAlerts(NOW);
        consumer.sendDueCiAlerts(NOW.plus(Duration.ofHours(1)));

        assertThat(items()).containsExactly("CI failure analyzed");
        assertThat(phone).hasSize(1);
        verify(chat).queue(any(), any(), any());
        assertThat(count("ci_held_alerts")).isZero();
        assertThat(metric("sent")).isOne();
    }

    @Test
    void aResultThatCameFirstSendsTheAlertAtTheNextSweep() throws Exception {
        consume(finished("TEAM_FIX", false));
        consume(failed());
        consumer.sendDueCiAlerts(NOW);

        assertThat(items()).containsExactly("CI failure: team fix available");
    }

    @Test
    void aRepeatedFailureTellsNobodyInEitherOrder() throws Exception {
        consume(failed());
        consume(finished("READY", true));
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        assertThat(metric("repeated")).isOne();

        UUID other = UUID.randomUUID();
        consume(finished(other, "READY", true));
        consume(failed(other));
        consumer.sendDueCiAlerts(NOW.plus(DELAY));

        assertThat(items()).isEmpty();
        assertThat(count("ci_held_alerts")).isZero();
        assertThat(count("ci_analysis_results")).isEqualTo(2);
    }

    @Test
    void theAlertGoesOutWithoutAResultWhenItsTimeIsUpAndALaterResultSendsNoSecondOne() throws Exception {
        consume(failed());
        consumer.sendDueCiAlerts(NOW.plus(DELAY).minusSeconds(1));
        assertThat(items()).isEmpty();
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        consume(finished("READY", false));
        consumer.sendDueCiAlerts(NOW.plus(DELAY));

        assertThat(items()).containsExactly("CI pipeline failed");
        assertThat(metric("timeout")).isOne();
    }

    @Test
    void duplicatesAndTwoSweepsAtOnceSendOnce() throws Exception {
        var failed = failed();
        consume(failed);
        assertThat(consumer.consume(failed, NOW)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        var finished = finished("READY", false);
        consume(finished);
        assertThat(consumer.consume(finished, NOW)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);

        var other = build();
        CompletableFuture.allOf(CompletableFuture.runAsync(() -> consumer.sendDueCiAlerts(NOW)),
                CompletableFuture.runAsync(() -> other.sendDueCiAlerts(NOW))).join();

        assertThat(items()).hasSize(1);
        assertThat(phone).hasSize(1);
    }

    @Test
    void aSendThatFailsIsTriedAgainLater() throws Exception {
        consume(failed());
        ownersDown = true;
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        assertThat(items()).isEmpty();
        assertThat(count("ci_held_alerts")).isOne();
        assertThat(metric("error")).isOne();

        ownersDown = false;
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        assertThat(items()).as("waits before the next try").isEmpty();
        consumer.sendDueCiAlerts(NOW.plus(DELAY).plusSeconds(5));
        assertThat(items()).hasSize(1);
    }

    @Test
    void membershipAndTheTaskAreCheckedWhenSending() throws Exception {
        consume(failed());
        member = false;
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        member = true;
        UUID other = UUID.randomUUID();
        consume(failed(other));
        removed = true;
        consumer.sendDueCiAlerts(NOW.plus(DELAY));

        assertThat(items()).isEmpty();
        assertThat(count("ci_held_alerts")).isZero();
        assertThat(metric("dropped")).isEqualTo(2);
    }

    @Test
    void anErasedWorkspaceLosesItsRowsAndGetsNoNewOnes() throws Exception {
        consume(failed());
        consume(finished(UUID.randomUUID(), "READY", false));

        NotificationErasure.eraseWorkspace(data, workspace);
        assertThat(count("ci_held_alerts")).isZero();
        assertThat(count("ci_analysis_results")).isZero();

        for (var late : List.of(failed(UUID.randomUUID()), finished("READY", false))) {
            assertThat(consumer.consume(late, NOW)).isEqualTo(ConsumerDeliveryOutcome.STALE_SUPPRESSED);
        }
        assertThat(count("ci_held_alerts")).isZero();
        assertThat(count("ci_analysis_results")).isZero();
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        assertThat(items()).isEmpty();
    }

    @Test
    void theSummaryFillsTheOneItemBeforeAndAfterSending() throws Exception {
        consume(failed());
        consume(summary(pipeline));
        assertThat(items()).isEmpty();
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        assertThat(contents()).containsExactly(SUMMARY);
        assertThat(phone).containsExactly("A CI run failed for a commit linked to your task.");

        UUID other = UUID.randomUUID();
        consume(failed(other));
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        consume(summary(other));
        assertThat(contents()).containsExactly(SUMMARY, SUMMARY);
    }

    @Test
    void theTitleNamesTheResultWhenTheSummaryIsTheText() throws Exception {
        consume(failed());
        consume(summary(pipeline));
        consume(finished("TEAM_FIX", false));
        consumer.sendDueCiAlerts(NOW);

        assertThat(items()).containsExactly("CI failure: team fix available");
        assertThat(contents()).containsExactly(SUMMARY);
    }

    @Test
    void withoutADelayEarlierAlertsAreStillSentAndARepetitionStaysSilent() throws Exception {
        consume(failed());
        consumer = build(Duration.ZERO);
        consumer.sendDueCiAlerts(NOW.plus(DELAY));
        assertThat(items()).hasSize(1);

        UUID repeated = UUID.randomUUID();
        consume(finished(repeated, "READY", true));
        consume(failed(repeated));
        assertThat(items()).hasSize(1);

        consume(failed(UUID.randomUUID()));
        assertThat(items()).hasSize(2);
        assertThat(count("ci_held_alerts")).isZero();
    }

    @Test
    void oldResultsAreForgottenAfterADay() throws Exception {
        consume(finished("READY", false));
        consumer.sendDueCiAlerts(NOW.plus(Duration.ofHours(23)));
        assertThat(count("ci_analysis_results")).isOne();
        consumer.sendDueCiAlerts(NOW.plus(Duration.ofHours(25)));
        assertThat(count("ci_analysis_results")).isZero();
    }

    @Test
    void anInvalidResultIsQuarantined() throws Exception {
        var good = finished("READY", false);
        var wrongId = new SplitEventEnvelope(UUID.randomUUID(), good.eventType(), 1, NOW, UUID.randomUUID(), pipeline,
                workspace, pipeline, "ai", "notification", next(pipeline), good.payloadJson());
        var noTasks = envelope(UUID.randomUUID(), "READY", "[]", "false");
        var text = envelope(UUID.randomUUID(), "READY", "[\"" + task + "\"]", "\"no\"");
        for (var event : List.of(wrongId, noTasks, text)) {
            assertThat(consumer.consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);
        }
        assertThat(count("ci_analysis_results")).isZero();
    }

    private long next(UUID aggregate) {
        return sequences.merge(aggregate, 1L, Long::sum);
    }

    private void consume(SplitEventEnvelope event) throws Exception {
        assertThat(consumer.consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
    }

    private SplitEventEnvelope failed() {
        return failed(pipeline);
    }

    private SplitEventEnvelope failed(UUID run) {
        return new SplitEventEnvelope(CiTaskFailedEvent.idFor(run, task), "ci.task_failed", 1, NOW, UUID.randomUUID(),
                run, workspace, task, "gitci", "notification", next(task),
                "{\"pipelineId\":\"" + run + "\",\"taskId\":\"" + task + "\"}");
    }

    private SplitEventEnvelope finished(String result, boolean repeated) {
        return finished(pipeline, result, repeated);
    }

    private SplitEventEnvelope finished(UUID run, String result, boolean repeated) {
        return envelope(run, result, "[\"" + task + "\"]", Boolean.toString(repeated));
    }

    private SplitEventEnvelope envelope(UUID run, String result, String tasks, String repeated) {
        return new SplitEventEnvelope(CiAnalysisFinishedEvent.idFor(run), "ci.analysis_finished", 1, NOW,
                UUID.randomUUID(), run, workspace, run, "ai", "notification", next(run),
                "{\"workspaceId\":\"" + workspace + "\",\"pipelineId\":\"" + run + "\",\"taskIds\":" + tasks
                        + ",\"result\":\"" + result + "\",\"repeated\":" + repeated
                        + ",\"occurredAt\":\"" + NOW + "\"}");
    }

    private SplitEventEnvelope summary(UUID run) {
        return new SplitEventEnvelope(UUID.randomUUID(), "ci.failure_summarized", 1, NOW, UUID.randomUUID(), run,
                workspace, run, "ai", "notification", next(run),
                "{\"pipelineId\":\"" + run + "\",\"relatedTaskId\":null,\"summary\":\"" + SUMMARY + "\"}");
    }

    private List<String> items() {
        return column("title");
    }

    private List<String> contents() {
        return column("content");
    }

    private List<String> column(String name) {
        return new ArrayList<>(jdbc.queryForList(
                "SELECT " + name + " FROM notifications WHERE workspace_id = ? ORDER BY created_at, id",
                String.class, workspace));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE workspace_id = ?", Integer.class,
                workspace);
    }

    private int metric(String result) {
        var counter = meters.find("devflow.notification.held_alert").tag("result", result).counter();
        return counter == null ? 0 : (int) counter.count();
    }
}
