package io.devflow.split.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * The Notification half of {@code TaskWatcherAndNotificationH2IntegrationTest}: who is alerted about comments,
 * status changes, pull requests and CI failures. The Board half lives in {@code BoardSplitHttpIntegrationTest}.
 */
class NotificationCommentAndWatcherIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-28T01:00:00Z");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");
    private static DriverManagerDataSource data;
    private static JdbcTemplate jdbc;

    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID comment = UUID.randomUUID();
    private final UUID author = UUID.randomUUID();
    private final UUID watcher = UUID.randomUUID();
    private final UUID assignee = UUID.randomUUID();
    private final UUID mentioned = UUID.randomUUID();
    private final Owners owners = new Owners();
    private final List<NotificationResponse> pushed = new ArrayList<>();
    private JdbcSplitTransportStore store;
    private NotificationSplitConsumer consumer;

    /** What Auth and Board answer. Every task ID but the known one belongs to nobody. */
    private final class Owners implements NotificationScopedReadGateway {
        final Set<UUID> members = new HashSet<>(List.of(author, watcher, assignee, mentioned));
        List<UUID> assignees = List.of(assignee);
        List<UUID> watchers = List.of(author, watcher);
        Optional<String> excerpt = Optional.of("Please check @mentioned");
        Optional<UUID> activeBoard = Optional.of(board);
        boolean boardAvailable = true;
        boolean authAvailable = true;
        int excerptReads;
        final List<Collection<UUID>> memberReads = new ArrayList<>();
        final List<Duration> budgets = new ArrayList<>();
        Duration readTime = Duration.ZERO;
        private Duration left;

        @Override
        public NotificationScopedReadGateway within(Duration budget) {
            budgets.add(budget);
            left = budget;
            return this;
        }

        @Override
        public Set<UUID> currentMembers(UUID workspaceId, Collection<UUID> userIds) {
            spend();
            memberReads.add(List.copyOf(userIds));
            if (!authAvailable) throw new IllegalStateException("Owner read unavailable");
            return userIds.stream().filter(user -> workspace.equals(workspaceId) && members.contains(user))
                    .collect(Collectors.toSet());
        }

        @Override
        public List<UUID> currentOrderedAssigneeIds(UUID workspaceId, UUID taskId) {
            requireBoard();
            return assignees;
        }

        @Override
        public Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
            requireBoard();
            return activeBoard;
        }

        @Override
        public List<UUID> watcherIds(UUID workspaceId, UUID taskId) {
            requireBoard();
            return watchers;
        }

        @Override
        public Optional<String> commentExcerpt(UUID workspaceId, UUID taskId, UUID commentId) {
            requireBoard();
            excerptReads++;
            return workspace.equals(workspaceId) && task.equals(taskId) && comment.equals(commentId)
                    ? excerpt : Optional.empty();
        }

        @Override
        public Optional<UUID> userIdByGitHubId(long githubUserId) {
            return githubUserId == 4711L ? Optional.of(author) : Optional.empty();
        }

        private void spend() {
            assertThat(left).as("every read runs under the deadline of its event").isNotNull();
            left = left.minus(readTime);
            if (left.isNegative()) throw new IllegalStateException("Owner read unavailable");
        }

        private void requireBoard() {
            spend();
            if (!boardAvailable) throw new IllegalStateException("Owner read unavailable");
        }
    }

    @BeforeAll
    static void startDatabase() {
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
    static void stopDatabase() {
        POSTGRES.close();
    }

    @BeforeEach
    void freshConsumer() {
        jdbc.execute("""
                TRUNCATE notifications, notification_receipts, notification_channels, notification_mutes,
                         notification_preferences, split_transport_receipts, split_transport_cursors,
                         split_transport_quarantine, split_transport_parked, split_transport_consumer_retries CASCADE
                """);
        store = new JdbcSplitTransportStore(data, "replay-token");
        consumer = consumer();
    }

    private NotificationSplitConsumer consumer() {
        return new NotificationSplitConsumer(data, store, owners, (type, recipient, target, item) -> pushed.add(item));
    }

    @Test
    void aCommentReachesAssigneesWatchersAndMentionedMembersOnceAndNeverItsAuthor() throws Exception {
        owners.assignees = List.of(author, assignee);
        owners.watchers = List.of(author, watcher, mentioned, assignee);

        assertThat(consumer.consume(commented(1, author, mentioned, author), NOW))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(types(mentioned)).as("a mention wins over watching").containsExactly("task.comment_mentioned");
        assertThat(types(assignee)).containsExactly("task.commented");
        assertThat(types(watcher)).containsExactly("task.commented");
        assertThat(types(author)).isEmpty();
        assertThat(contents(mentioned))
                .containsExactly("You were mentioned in a comment on T-042: Please check @mentioned");
        assertThat(contents(watcher)).containsExactly("A new comment was added to T-042: Please check @mentioned");
        assertThat(jdbc.queryForList("SELECT DISTINCT title FROM notifications ORDER BY title", String.class))
                .containsExactly("Comment mention", "New task comment");
        assertThat(jdbc.queryForList("SELECT DISTINCT reference_id FROM notifications", UUID.class)).containsExactly(task);
        assertThat(pushed).hasSize(3);
    }

    @Test
    void aRemovedMemberGetsNothingAndNobodyLeftMeansTheTextIsNeverRead() throws Exception {
        owners.members.removeAll(List.of(mentioned, watcher));
        consumer.consume(commented(1, author, mentioned), NOW);
        assertThat(types(mentioned)).isEmpty();
        assertThat(types(watcher)).isEmpty();
        assertThat(types(assignee)).containsExactly("task.commented");
        assertThat(owners.excerptReads).isEqualTo(1);

        owners.members.remove(assignee);
        assertThat(consumer.consume(commented(2, author, mentioned), NOW))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(owners.excerptReads).isEqualTo(1);
        assertThat(count("notifications")).isEqualTo(1);
    }

    @Test
    void aDeletedCommentOrAnArchivedTaskAlertsNobody() throws Exception {
        owners.excerpt = Optional.empty();
        assertThat(consumer.consume(commented(1, author, mentioned), NOW))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        owners.excerpt = Optional.of("Back");
        owners.activeBoard = Optional.empty();
        assertThat(consumer.consume(commented(2, author, mentioned), NOW))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(count("notifications")).isZero();
        assertThat(pushed).isEmpty();
    }

    @Test
    void watchersGetStatusPullRequestAndCiAlertsButNeverTheirOwnAction() throws Exception {
        owners.assignees = List.of();
        UUID pipeline = UUID.randomUUID();
        consumer.consume(event("task.status_changed", "board", 1, Map.of("taskId", task, "actorId", author)), NOW);
        consumer.consume(event("git.pr_opened", "gitci", 1, Map.of("taskId", task, "actorGithubId", 4711)), NOW);
        consumer.consume(event("git.pr_merged", "gitci", 2, Map.of("taskId", task, "actorGithubId", 4711)), NOW);
        consumer.consume(new SplitEventEnvelope(CiTaskFailedEvent.idFor(pipeline, task), "ci.task_failed", 1, NOW,
                UUID.randomUUID(), pipeline, workspace, task, "gitci", "notification", 3,
                JSON.writeValueAsString(Map.of("taskId", task, "pipelineId", pipeline))), NOW);

        assertThat(types(watcher))
                .containsExactlyInAnyOrder("task.status_changed", "git.pr_opened", "git.pr_merged", "ci.task_failed");
        assertThat(types(author)).as("a failed run has no actor").containsExactly("ci.task_failed");

        // A move caused by a pull request, or a GitHub user nobody linked, excludes nobody.
        consumer.consume(event("task.status_changed", "board", 2, Map.of("taskId", task, "cause", "GIT")), NOW);
        consumer.consume(event("git.pr_opened", "gitci", 4, Map.of("taskId", task, "actorGithubId", 1)), NOW);
        assertThat(types(author)).containsExactlyInAnyOrder("ci.task_failed", "task.status_changed", "git.pr_opened");
    }

    @Test
    void anAssigneeWhoAlsoWatchesGetsOneItemAndWatchersNeverSeeAssignments() throws Exception {
        owners.watchers = List.of(assignee, watcher);
        consumer.consume(event("task.status_changed", "board", 1, Map.of("taskId", task)), NOW);
        assertThat(types(assignee)).containsExactly("task.status_changed");
        consumer.consume(event("task.assigned", "board", 2, Map.of("taskId", task, "assigneeId", assignee)), NOW);
        assertThat(types(watcher)).containsExactly("task.status_changed");
    }

    /** What Board sends for a task made by a schedule or a template. */
    @Test
    void anAssigneeOfANewTaskWhoWatchesItHearsOnce() throws Exception {
        owners.watchers = List.of(assignee, watcher);
        consumer.consume(event("task.created", "board", 1, Map.of("taskId", task)), NOW);
        consumer.consume(event("task.assigned", "board", 2, Map.of("taskId", task, "assigneeId", assignee)), NOW);
        assertThat(types(assignee)).containsExactly("TASK_ASSIGNED");
        assertThat(count("notifications")).isEqualTo(1);
        assertThat(pushed).hasSize(1);
    }

    @Test
    void aWatcherAddedBySomeoneElseIsToldAndASelfSubscriptionIsSilent() throws Exception {
        consumer.consume(subscribed(1, watcher, watcher), NOW);
        assertThat(count("notifications")).isZero();

        consumer.consume(subscribed(2, watcher, author), NOW);
        assertThat(types(watcher)).containsExactly("task.watcher_subscribed");
        assertThat(jdbc.queryForList("SELECT title FROM notifications", String.class))
                .containsExactly("Added as task watcher");

        owners.watchers = List.of();
        consumer.consume(subscribed(3, mentioned, author), NOW);
        assertThat(types(mentioned)).as("no longer watching").isEmpty();
    }

    @Test
    void replayAndRestartOfNotificationGiveExactlyOneItem() throws Exception {
        var event = commented(1, author, mentioned);
        consumer.stop();
        assertThat(consumer.consume(event, NOW)).isNull();
        assertThat(count("split_transport_receipts")).isZero();

        consumer.start();
        assertThat(consumer.consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(consumer.consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        assertThat(consumer().consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        assertThat(count("notifications")).isEqualTo(3);
        assertThat(pushed).hasSize(3);
    }

    @Test
    void anUnavailableBoardIsRetriedThenQuarantinedAndTheReplayDeliversTheComment() throws Exception {
        var event = commented(1, author, mentioned);
        owners.boardAvailable = false;
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThatThrownBy(() -> consumer.consume(event, NOW)).isInstanceOf(IllegalStateException.class);
            assertThat(store.recordConsumerFailure("notification", event, NOW)).isEqualTo(attempt < 5
                    ? ConsumerDeliveryOutcome.RETRY_SCHEDULED : ConsumerDeliveryOutcome.QUARANTINED);
        }
        assertThat(count("notifications")).isZero();
        assertThat(reasons()).containsExactly("CONSUMER_RETRY_EXHAUSTED");

        owners.boardAvailable = true;
        replay(event);
        assertThat(types(mentioned)).containsExactly("task.comment_mentioned");
        assertThat(count("notifications")).isEqualTo(3);
    }

    /** A Notification that does not know the type keeps the event, so later events of the task wait and none is lost. */
    @Test
    void commentsKeptByAnOlderNotificationAreDeliveredByTheReplayWithTheEventsBehindThem() throws Exception {
        var event = commented(1, author, mentioned);
        store.quarantine("notification", event, "NOTIFICATION_HANDLER_NOT_ENABLED", 1, NOW);
        assertThat(consumer.consume(event("task.status_changed", "board", 2, Map.of("taskId", task)), NOW))
                .isEqualTo(ConsumerDeliveryOutcome.GAP_PARKED);
        assertThat(count("notifications")).isZero();

        replay(event);
        assertThat(types(watcher)).containsExactlyInAnyOrder("task.commented", "task.status_changed");
        assertThat(count("split_transport_parked")).isZero();
    }

    @Test
    void payloadsThatBreakTheContractAreQuarantinedWithoutAReceiptOrARead() throws Exception {
        var valid = Map.<String, Object>of("taskId", task, "commentId", comment, "taskKey", "T-042",
                "actorId", author, "mentionedUserIds", List.of(mentioned));
        var eleven = Stream.generate(UUID::randomUUID).limit(11).toList();
        var broken = new LinkedHashMap<String, Map<String, Object>>();
        broken.put("text in the event", with(valid, "excerpt", "Secret plan"));
        broken.put("content in the event", with(valid, "content", "Secret plan"));
        broken.put("other task", with(valid, "taskId", UUID.randomUUID()));
        broken.put("no comment", without(valid, "commentId"));
        broken.put("no actor", without(valid, "actorId"));
        broken.put("no mention list", without(valid, "mentionedUserIds"));
        broken.put("mention list is text", with(valid, "mentionedUserIds", mentioned.toString()));
        broken.put("mention is not an ID", with(valid, "mentionedUserIds", List.of("everyone")));
        broken.put("mention twice", with(valid, "mentionedUserIds", List.of(mentioned, mentioned)));
        broken.put("eleven mentions", with(valid, "mentionedUserIds", eleven));
        broken.put("task key with text", with(valid, "taskKey", "T-042: click <a href=x>"));
        for (var payload : broken.entrySet()) {
            assertThat(consumer.consume(event("task.commented", "board", 1, payload.getValue()), NOW))
                    .as(payload.getKey()).isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);
        }
        var watching = Map.<String, Object>of("taskId", task, "watcherId", watcher, "actorId", author);
        for (var payload : List.of(without(watching, "watcherId"), without(watching, "actorId"),
                with(watching, "watcherIds", List.of(watcher)), with(watching, "watcherId", "someone"))) {
            assertThat(consumer.consume(event("task.watcher_subscribed", "board", 1, payload), NOW))
                    .as("%s", payload.keySet()).isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);
        }
        assertThat(consumer.consume(event("task.status_changed", "board", 1,
                Map.of("taskId", task, "actorId", "someone")), NOW)).isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);

        assertThat(reasons()).containsExactlyInAnyOrder("INVALID_TASK_COMMENTED_PAYLOAD", "INVALID_TASK_WATCHER_PAYLOAD",
                "INVALID_OR_MISMATCHED_TASK_ID", "INVALID_ACTOR_ID");
        assertThat(count("split_transport_quarantine")).isEqualTo(broken.size() + 5);
        assertThat(owners.excerptReads).isZero();
        assertThat(count("split_transport_receipts")).isZero();
        assertThat(count("notifications")).isZero();
    }

    @Test
    void anExcerptThatBreaksItsBoundIsNeverStored() {
        for (String excerpt : List.of("x".repeat(161), "🚀".repeat(161), "bell\u0007", "nul\u0000", "\u202Egnp.exe", " ")) {
            owners.excerpt = Optional.of(excerpt);
            assertThatThrownBy(() -> consumer.consume(commented(1, author, mentioned), NOW))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Comment excerpt breaks its contract");
        }
        assertThat(count("notifications")).isZero();
        assertThat(count("split_transport_receipts")).isZero();
    }

    @Test
    void markupStaysPlainTextAndTheLongestExcerptFits() throws Exception {
        String markup = "<script>alert(1)</script> R&D \"quoted\"";
        owners.excerpt = Optional.of(markup);
        consumer.consume(commented(1, author, mentioned), NOW);
        assertThat(contents(watcher)).containsExactly("A new comment was added to T-042: " + markup);

        owners.excerpt = Optional.of("🚀".repeat(160));
        consumer.consume(commented(2, author, mentioned), NOW);
        assertThat(contents(mentioned)).contains("You were mentioned in a comment on T-042: " + "🚀".repeat(160));
    }

    @Test
    void commentAndMentionChannelsAndMutesAreIndependent() throws Exception {
        channelOff(watcher, "COMMENT");
        channelOff(mentioned, "MENTION");
        channelOff(assignee, "MENTION");
        consumer.consume(commented(1, author, mentioned), NOW);
        assertThat(types(watcher)).isEmpty();
        assertThat(types(mentioned)).as("a closed mention channel does not fall back to a comment alert").isEmpty();
        assertThat(types(assignee)).containsExactly("task.commented");

        jdbc.update("INSERT INTO notification_mutes(user_id, workspace_id, scope, target_id) VALUES (?, ?, 'TASK', ?)",
                assignee, workspace, task);
        consumer.consume(commented(2, author), NOW);
        assertThat(types(assignee)).hasSize(1);
        assertThat(count("notification_receipts")).as("withheld alerts keep their receipt").isEqualTo(5);
    }

    @Test
    void aLargeAudienceIsCheckedInOneReadAndEveryMemberHearsOnce() throws Exception {
        var crowd = IntStream.range(0, 120).mapToObj(index -> UUID.randomUUID()).toList();
        owners.members.addAll(crowd.subList(0, 110));
        owners.watchers = crowd;

        assertThat(consumer.consume(commented(1, author, mentioned), NOW))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(owners.memberReads).as("one read for the whole audience, not one per person").hasSize(1);
        assertThat(owners.memberReads.getFirst()).hasSize(122).doesNotContain(author);
        assertThat(count("notifications")).as("110 watchers, the assignee and the mentioned user").isEqualTo(112);
        assertThat(types(crowd.getLast())).as("a former member").isEmpty();
    }

    @Test
    void anUnansweredMembershipReadAlertsNobodyUntilItIsAnswered() throws Exception {
        owners.authAvailable = false;
        var event = commented(1, author, mentioned);

        assertThatThrownBy(() -> consumer.consume(event, NOW)).isInstanceOf(IllegalStateException.class);
        assertThat(count("notifications")).isZero();
        assertThat(count("split_transport_receipts")).isZero();
        assertThat(pushed).isEmpty();

        owners.authAvailable = true;
        assertThat(consumer.consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(count("notifications")).as("the mentioned user, the assignee and the watcher").isEqualTo(3);
    }

    /** One deadline for the whole backlog would fail on every attempt, and on the operator's replay too. */
    @Test
    void aLongParkedBacklogIsReleasedBecauseEachEventHasItsOwnDeadline() throws Exception {
        int last = 40;
        for (long sequence = 2; sequence <= last; sequence++) {
            assertThat(consumer.consume(commented(sequence, author), NOW)).isEqualTo(ConsumerDeliveryOutcome.GAP_PARKED);
        }
        owners.budgets.clear();
        owners.readTime = Duration.ofSeconds(1);
        assertThat(consumer.consume(commented(1, author), NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(owners.budgets).hasSize(last).containsOnly(Duration.ofSeconds(10));
        assertThat(types(watcher)).hasSize(last);
        assertThat(count("split_transport_parked")).isZero();
    }

    @Test
    void anEventWhoseReadsExceedItsDeadlineAlertsNobody() throws Exception {
        owners.readTime = Duration.ofSeconds(4);
        var event = commented(1, author);
        assertThatThrownBy(() -> consumer.consume(event, NOW)).isInstanceOf(IllegalStateException.class);
        assertThat(count("notifications")).isZero();
        owners.readTime = Duration.ZERO;
        assertThat(consumer.consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(types(watcher)).hasSize(1);
    }

    @Test
    void anEventTypeWithoutAHandlerIsQuarantinedWithoutAReceiptOrARead() throws Exception {
        var older = new NotificationSplitConsumer(data, store, owners,
                (type, recipient, target, item) -> pushed.add(item), (recipient, stored) -> { }, Set.of("task.assigned"),
                false);
        var event = commented(1, author, mentioned);

        assertThat(older.consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);

        assertThat(reasons()).containsExactly("NOTIFICATION_HANDLER_NOT_ENABLED");
        assertThat(count("split_transport_receipts")).isZero();
        assertThat(count("notifications")).isZero();
        assertThat(owners.memberReads).isEmpty();
        assertThat(pushed).isEmpty();

        // The event is kept, so a build with the handler delivers it on an audited replay.
        replay(event);
        assertThat(types(mentioned)).containsExactly("task.comment_mentioned");
    }

    private void channelOff(UUID user, String category) {
        jdbc.update("INSERT INTO notification_preferences(user_id) VALUES (?) ON CONFLICT DO NOTHING", user);
        jdbc.update("INSERT INTO notification_channels(user_id, category, in_app, email_mode) VALUES (?, ?, false, 'OFF')",
                user, category);
    }

    private void replay(SplitEventEnvelope event) throws Exception {
        var result = store.replayThrough("notification", event.eventId(),
                new ReplayAuthorization("operator", "replay-token", "comment backlog", UUID.randomUUID(), NOW), NOW,
                consumer::consume);
        assertThat(result.replayed()).isTrue();
    }

    private SplitEventEnvelope commented(long sequence, UUID actor, UUID... mentions) throws Exception {
        return event("task.commented", "board", sequence, Map.of("taskId", task, "commentId", comment,
                "taskKey", "T-042", "actorId", actor, "mentionedUserIds", List.of(mentions)));
    }

    private SplitEventEnvelope subscribed(long sequence, UUID user, UUID actor) throws Exception {
        return event("task.watcher_subscribed", "board", sequence,
                Map.of("taskId", task, "watcherId", user, "actorId", actor));
    }

    private SplitEventEnvelope event(String type, String producer, long sequence, Map<String, ?> payload)
            throws Exception {
        return new SplitEventEnvelope(UUID.randomUUID(), type, 1, NOW, UUID.randomUUID(), UUID.randomUUID(), workspace,
                task, producer, "notification", sequence, JSON.writeValueAsString(payload));
    }

    private static Map<String, Object> with(Map<String, Object> source, String field, Object value) {
        var copy = new LinkedHashMap<>(source);
        copy.put(field, value);
        return copy;
    }

    private static Map<String, Object> without(Map<String, Object> source, String field) {
        var copy = new LinkedHashMap<>(source);
        copy.remove(field);
        return copy;
    }

    private static List<String> types(UUID recipient) {
        return jdbc.queryForList("SELECT type FROM notifications WHERE recipient_id = ?", String.class, recipient);
    }

    private static List<String> contents(UUID recipient) {
        return jdbc.queryForList("SELECT content FROM notifications WHERE recipient_id = ?", String.class, recipient);
    }

    private static List<String> reasons() {
        return jdbc.queryForList("SELECT DISTINCT reason FROM split_transport_quarantine", String.class);
    }

    private static long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }
}
