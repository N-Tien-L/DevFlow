package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The reads Notification sends to Auth and Board: allowed for this caller, and never empty when they fail. */
class NotificationOwnerReadContractTest {

    @Test
    void watchersExcerptAndGitHubActorAreReadFromTheirOwners() throws Exception {
        byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
        UUID workspace = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        UUID comment = UUID.randomUUID();
        UUID watcher = UUID.randomUUID();
        var text = new AtomicReference<>("Kế hoạch 🚀\nline two");
        var available = new AtomicBoolean(true);
        var board = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        var auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(board, "board", key, path -> {
            if (!available.get()) throw new IllegalStateException("Board is down");
            assertThat(path[5]).isEqualTo(workspace.toString());
            assertThat(path[6]).isEqualTo(task.toString());
            return switch (path[4]) {
                case "watchers" -> watcher.toString();
                case "comment-excerpt" -> path[7].equals(comment.toString()) ? text.get() : "";
                default -> throw new IllegalArgumentException();
            };
        });
        ScopedReads.registerHandler(auth, "auth", key, path -> path[5].equals("4711") ? watcher.toString() : "");
        board.start();
        auth.start();
        try {
            var owners = NotificationApplication.scopedGateway(new ScopedReads("notification", key,
                    owner -> "http://127.0.0.1:" + ("auth".equals(owner) ? auth : board).getAddress().getPort()));
            assertThat(owners.watcherIds(workspace, task)).containsExactly(watcher);
            assertThat(owners.commentExcerpt(workspace, task, comment)).contains("Kế hoạch 🚀\nline two");
            assertThat(owners.commentExcerpt(workspace, task, UUID.randomUUID())).isEmpty();
            assertThat(owners.userIdByGitHubId(4711)).contains(watcher);
            assertThat(owners.userIdByGitHubId(1)).isEmpty();

            available.set(false);
            assertThatThrownBy(() -> owners.watcherIds(workspace, task)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> owners.commentExcerpt(workspace, task, comment))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            board.stop(0);
            auth.stop(0);
        }
    }
}
