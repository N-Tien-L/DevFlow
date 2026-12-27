package io.devflow.split.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** T-085 task 10.2: offline operator replay runs the live consumer and releases parked events. */
class NotificationOfflineReplayIntegrationTest {

    private static final Instant BASE = Instant.parse("2026-12-27T10:00:00Z");

    @TempDir
    Path files;

    private final UUID workspace = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID member = UUID.randomUUID();

    @Test
    void replayReleasesParkedEventsInOrderAndRefusesAWrongToken() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_notification")) {
            pg.start();
            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            var jdbc = new JdbcTemplate(ds);
            jdbc.execute("CREATE SCHEMA history");
            jdbc.execute("CREATE EXTENSION pgcrypto");
            Flyway.configure().dataSource(ds)
                    .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath())
                    .schemas("history").defaultSchema("public").load().migrate();

            var available = new boolean[] {true};
            NotificationScopedReadGateway reads = new NotificationScopedReadGateway() {
                @Override
                public java.util.Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
                    return java.util.Optional.of(new UUID(0, 1));
                }

                public boolean isWorkspaceMember(UUID w, UUID user) {
                    return workspace.equals(w) && member.equals(user);
                }

                public List<UUID> currentOrderedAssigneeIds(UUID w, UUID t) {
                    if (!available[0]) throw new IllegalStateException("Owner read unavailable");
                    return List.of(member);
                }
            };
            var store = new JdbcSplitTransportStore(ds, null);
            var consumer = new NotificationSplitConsumer(ds, store, reads);

            var first = event("task.assigned", 1, ",\"assigneeId\":\"" + member + "\"");
            var second = event("task.status_changed", 2, "");
            var third = event("task.status_changed", 3, "");
            store.quarantine("notification", first, "CONSUMER_RETRY_EXHAUSTED", 5, BASE);
            assertEquals(ConsumerDeliveryOutcome.GAP_PARKED, consumer.consume(second, BASE));
            assertEquals(ConsumerDeliveryOutcome.GAP_PARKED, consumer.consume(third, BASE));

            Path expected = Files.writeString(files.resolve("expected"), "right-token\n");
            Path wrong = Files.writeString(files.resolve("wrong"), "wrong-token\n");

            assertEquals(3, replay(ds, reads, expected, wrong, first));
            assertEquals(List.of("DENIED_403"), audit(jdbc));
            assertEquals(0, count(jdbc, "notifications"));

            available[0] = false;
            assertEquals(3, replay(ds, reads, expected, expected, first));
            assertEquals("REPLAY_UNAVAILABLE_503", audit(jdbc).getLast());
            assertEquals(2, count(jdbc, "split_transport_parked"));

            available[0] = true;
            assertEquals(0, replay(ds, reads, expected, expected, first));
            assertEquals("REPLAYED_COMMITTED_AND_ACKED", audit(jdbc).getLast());
            assertEquals(List.of(first.eventId(), second.eventId(), third.eventId()),
                    jdbc.queryForList("SELECT event_id FROM notification_receipts ORDER BY ctid", UUID.class));
            assertEquals(3, count(jdbc, "notifications"));
            assertEquals(0, count(jdbc, "split_transport_parked"));
            assertEquals(3, jdbc.queryForObject("SELECT last_sequence FROM split_transport_cursors", Long.class));
            assertEquals(0, count(jdbc, "split_transport_quarantine WHERE replayed_at IS NULL"));

            assertEquals(0, replay(ds, reads, expected, expected, first));
            assertEquals("REPLAYED_DUPLICATE_SUPPRESSED", audit(jdbc).getLast());
            assertEquals(3, count(jdbc, "notifications"));

            assertEquals(3, replay(ds, reads, null, expected, first));
            assertEquals("DENIED_NOT_CONFIGURED_403", audit(jdbc).getLast());
            Path empty = Files.writeString(files.resolve("empty"), "\n");
            assertEquals(3, replay(ds, reads, expected, empty, first));
            assertEquals("DENIED_INCOMPLETE_401", audit(jdbc).getLast());

            // Behind the cursor without a receipt: nothing would be applied, so it must stay unresolved.
            var stale = event("task.status_changed", 2, "");
            store.quarantine("notification", stale, "CONSUMER_RETRY_EXHAUSTED", 5, BASE);
            assertEquals(3, replay(ds, reads, expected, expected, stale));
            assertEquals("REPLAY_STALE_WITHOUT_RECEIPT", audit(jdbc).getLast());
            assertEquals(1, count(jdbc, "split_transport_quarantine WHERE replayed_at IS NULL"));
            assertEquals(3, count(jdbc, "notifications"));

            // Retry state is cleared in the replay transaction, and only when the replay is accepted.
            var gap = event("task.status_changed", 6, "");
            store.quarantine("notification", gap, "CONSUMER_RETRY_EXHAUSTED", 5, BASE);
            var next = event("task.status_changed", 4, "");
            store.quarantine("notification", next, "CONSUMER_RETRY_EXHAUSTED", 5, BASE);
            for (var waiting : List.of(gap, next)) {
                jdbc.update("INSERT INTO split_transport_consumer_retries (consumer, event_id, attempts) VALUES (?, ?, 2)",
                        "notification", waiting.eventId());
            }
            assertEquals(3, replay(ds, reads, expected, expected, gap));
            assertEquals(2, count(jdbc, "split_transport_consumer_retries"));
            jdbc.execute("CREATE FUNCTION fail_delete() RETURNS trigger LANGUAGE plpgsql AS "
                    + "'BEGIN RAISE EXCEPTION ''delete failed''; END'");
            jdbc.execute("CREATE TRIGGER fail_delete BEFORE DELETE ON split_transport_consumer_retries "
                    + "FOR EACH ROW EXECUTE FUNCTION fail_delete()");
            assertEquals(3, replay(ds, reads, expected, expected, next));
            assertEquals(3, count(jdbc, "notifications"));
            jdbc.execute("DROP TRIGGER fail_delete ON split_transport_consumer_retries");
            assertEquals(0, replay(ds, reads, expected, expected, next));
            assertEquals(4, count(jdbc, "notifications"));
            assertEquals(1, count(jdbc, "split_transport_consumer_retries"));
        }
    }

    private SplitEventEnvelope event(String type, long sequence, String extra) {
        return new SplitEventEnvelope(UUID.randomUUID(), type, 1, BASE, UUID.randomUUID(), UUID.randomUUID(),
                workspace, task, "board", "notification", sequence, "{\"taskId\":\"" + task + "\"" + extra + "}");
    }

    private static int replay(javax.sql.DataSource ds, NotificationScopedReadGateway reads, Path expected,
            Path presented, SplitEventEnvelope event) throws Exception {
        return NotificationOfflineReplayCommand.run(ds, reads, expected, new String[] {
            "replay", "--event-id", event.eventId().toString(), "--operator", "tester",
            "--reason", "rehearsal", "--token-file", presented.toString()});
    }

    private static List<String> audit(JdbcTemplate jdbc) {
        return jdbc.queryForList("SELECT outcome FROM split_transport_replay_audit ORDER BY ctid", String.class);
    }

    private static int count(JdbcTemplate jdbc, String from) {
        return jdbc.queryForObject("SELECT count(*) FROM " + from, Integer.class);
    }
}
