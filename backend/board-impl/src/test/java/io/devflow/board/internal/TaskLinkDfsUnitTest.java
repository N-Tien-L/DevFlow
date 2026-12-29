package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.board.internal.repository.TaskLinkEdgeRow;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Unit tests for iterative DFS cycle detection over board-scoped directed task links. */
class TaskLinkDfsUnitTest {

    @Test
    void allowsAcyclicEdgesAndDiamondGraphs() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID d = UUID.randomUUID();

        assertThat(TaskLinkService.introducesCycle(a, b, List.of())).isFalse();

        // Diamond DAG: A -> B, A -> C, B -> D, adding C -> D is acyclic.
        List<TaskLinkEdgeRow> diamond = List.of(
                new TaskLinkEdgeRow(a, b),
                new TaskLinkEdgeRow(a, c),
                new TaskLinkEdgeRow(b, d));
        assertThat(TaskLinkService.introducesCycle(c, d, diamond)).isFalse();
        assertThat(TaskLinkService.introducesCycle(a, d, diamond)).isFalse();
    }

    @Test
    void detectsSelfLoopDirectCycleAndTransitiveCycle() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID d = UUID.randomUUID();

        assertThat(TaskLinkService.introducesCycle(a, a, List.of())).isTrue();
        assertThat(TaskLinkService.introducesCycle(b, a, List.of(new TaskLinkEdgeRow(a, b)))).isTrue();

        List<TaskLinkEdgeRow> chain = List.of(
                new TaskLinkEdgeRow(a, b),
                new TaskLinkEdgeRow(b, c),
                new TaskLinkEdgeRow(c, d));
        assertThat(TaskLinkService.introducesCycle(d, a, chain)).isTrue();
        assertThat(TaskLinkService.introducesCycle(c, a, chain)).isTrue();
        assertThat(TaskLinkService.introducesCycle(d, b, chain)).isTrue();
    }

    @Test
    void handlesDeepChainsIterativelyWithoutStackOverflow() {
        List<UUID> nodes = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            nodes.add(UUID.randomUUID());
        }
        List<TaskLinkEdgeRow> edges = new ArrayList<>();
        for (int i = 0; i < nodes.size() - 1; i++) {
            edges.add(new TaskLinkEdgeRow(nodes.get(i), nodes.get(i + 1)));
        }

        assertThat(TaskLinkService.introducesCycle(nodes.get(nodes.size() - 1), nodes.get(0), edges)).isTrue();
        assertThat(TaskLinkService.introducesCycle(nodes.get(0), nodes.get(nodes.size() - 1), edges)).isFalse();
    }
}
