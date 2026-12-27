package io.devflow.split;

import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationMessage;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.stream.Collectors;

/**
 * Tells open boards that a pull request or CI badge changed. It sends the same {@code gitActivity} hint as the
 * monolith. Board is asked for the current column of each task on this worker, never on the webhook request.
 */
final class GitCiActivityHints implements AutoCloseable {
    private static final int QUEUE_CAPACITY = 256;
    private static final int TASKS_PER_READ = 100;

    private final ArrayBlockingQueue<Change> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final ScopedReads reads;
    private final RealtimeRelay relay;
    private final Counter dropped;
    private final Thread worker;

    GitCiActivityHints(ScopedReads reads, RealtimeRelay relay, MeterRegistry meters) {
        this.reads = reads;
        this.relay = relay;
        dropped = meters.counter("devflow.split.gitci.activity.dropped");
        worker = Thread.ofVirtual().name("gitci-activity-hints").start(this::drain);
    }

    /** Best effort. A full queue drops the hint and never delays the webhook. */
    void changed(UUID workspace, Set<UUID> tasks) {
        if (!tasks.isEmpty() && !queue.offer(new Change(workspace, List.copyOf(tasks)))) dropped.increment();
    }

    private void drain() {
        while (!Thread.currentThread().isInterrupted()) {
            Change change;
            try {
                change = queue.take();
            } catch (InterruptedException stopped) {
                return;
            }
            for (int from = 0; from < change.tasks().size(); from += TASKS_PER_READ) {
                try {
                    send(change.workspace(), change.tasks().subList(from,
                            Math.min(from + TASKS_PER_READ, change.tasks().size())));
                } catch (RuntimeException unavailable) {
                    dropped.increment();
                }
            }
        }
    }

    private void send(UUID workspace, List<UUID> tasks) {
        String ids = tasks.stream().map(UUID::toString).collect(Collectors.joining(","));
        Map<UUID, List<Place>> boards = new LinkedHashMap<>();
        reads.get("board", "task-columns/" + workspace + "/" + ids).lines().forEach(line -> {
            var part = line.split(":");
            boards.computeIfAbsent(UUID.fromString(part[1]), board -> new ArrayList<>())
                    .add(new Place(UUID.fromString(part[0]), UUID.fromString(part[2])));
        });
        boards.forEach((board, places) -> {
            var only = places.size() == 1 ? places.getFirst() : new Place(null, null);
            var data = new BoardMutationData(only.task(), only.column(), null, null, null, null,
                    places.stream().map(Place::column).distinct().toList(), List.of("gitActivity"),
                    List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL));
            relay.publish(RealtimeTarget.board(board).destination(), null, new BoardMutationMessage(
                    BoardMutationMessage.CURRENT_SCHEMA_VERSION, UUID.randomUUID(), BoardMutationType.CARD_UPDATED,
                    board, Instant.now(), UUID.randomUUID(), null, data));
        });
    }

    @Override
    public void close() {
        worker.interrupt();
        relay.close();
    }

    private record Change(UUID workspace, List<UUID> tasks) {}
    private record Place(UUID task, UUID column) {}
}
