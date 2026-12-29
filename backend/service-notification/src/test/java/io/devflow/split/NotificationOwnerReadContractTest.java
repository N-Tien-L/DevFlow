package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.devflow.split.notification.NotificationScopedReadGateway;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The reads Notification sends to Auth and Board: allowed for this caller, and never empty when they fail. */
class NotificationOwnerReadContractTest {

    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final UUID WORKSPACE = UUID.randomUUID();

    private interface AuthCheck { void run(int port) throws Exception; }

    @Test
    void membersAreReadInBatchesThatAuthAccepts() throws Exception {
        var users = users(250);
        var members = new HashSet<>(users.subList(0, 180));
        var batches = new CopyOnWriteArrayList<Integer>();
        withAuth(path -> {
            assertThat(path[4]).isEqualTo("members");
            assertThat(path[5]).isEqualTo(WORKSPACE.toString());
            batches.add(path[6].split(",").length);
            return answers(path, members::contains);
        }, port -> {
            assertThat(gateway(port).currentMembers(WORKSPACE, users)).isEqualTo(members);
            assertThat(batches).containsExactly(100, 100, 50);
            assertThat(gateway(port).currentMembers(WORKSPACE, List.of())).isEmpty();
            assertThat(gateway(port).currentMembers(WORKSPACE, List.of(users.getFirst(), users.getFirst())))
                    .containsExactly(users.getFirst());
        });
    }

    @Test
    void anAnswerThatDoesNotDecideAboutEveryUserIsRefused() throws Exception {
        var users = users(3);
        var body = new AtomicReference<String>();
        withAuth(path -> body.get(), port -> {
            String complete = users.stream().map(user -> user + ":true").collect(Collectors.joining("\n"));
            body.set(complete);
            assertThat(gateway(port).currentMembers(WORKSPACE, users)).containsExactlyInAnyOrderElementsOf(users);
            for (String broken : List.of("", "true", users.getFirst() + ":true",
                    complete.replaceFirst("true", "yes"), complete.replaceFirst(":true", ""),
                    complete + "\n" + UUID.randomUUID() + ":true", complete + "\n" + users.getFirst() + ":false")) {
                body.set(broken);
                assertThatThrownBy(() -> gateway(port).currentMembers(WORKSPACE, users)).as(broken)
                        .isInstanceOf(IllegalStateException.class);
            }
        });
    }

    @Test
    void aSlowAuthUsesUpOneDeadlineForTheWholePreflight() throws Exception {
        var calls = new CopyOnWriteArrayList<String>();
        withAuth(path -> {
            calls.add(path[4]);
            pause(400);
            return answers(path, user -> true);
        }, port -> {
            var owners = gateway(port).within(Duration.ofMillis(900));
            long started = System.nanoTime();
            assertThatThrownBy(() -> owners.currentMembers(WORKSPACE, users(1000)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            int asked = calls.size();
            assertThat(asked).isBetween(1, 3);

            assertThatThrownBy(() -> owners.userIdByGitHubId(4711)).isInstanceOf(IllegalStateException.class);
            assertThat(calls).as("nothing is sent after the deadline").hasSize(asked);
        });
    }

    @Test
    void onlyNotificationMayReadMembersAndNeverMoreThanAHundredAtOnce() throws Exception {
        var calls = new CopyOnWriteArrayList<String>();
        withAuth(path -> {
            calls.add(path[2]);
            return answers(path, user -> true);
        }, port -> {
            for (String caller : List.of("gitci", "board", "ai", "gateway", "auth")) {
                assertThatThrownBy(() -> reads(caller, port).get("auth", members(users(1)))).as(caller)
                        .isInstanceOf(IllegalStateException.class);
            }
            assertThatThrownBy(() -> reads("notification", port).get("auth", members(users(101))))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> reads("notification", port).get("auth", "members/" + WORKSPACE + "/"))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(calls).as("a refused read never reaches the owner").isEmpty();

            assertThat(reads("notification", port).get("auth", members(users(100))).lines()).hasSize(100);
        });
    }

    /**
     * AI asks whether a workspace exists before it flags a deadline, and who is a member before an MCP tool runs.
     * The two reads that name an MCP token have their own tests. Everything else stays refused.
     */
    @Test
    void aiMayAskAuthOnlyAboutAWorkspaceAndOneMember() throws Exception {
        UUID user = UUID.randomUUID();
        withAuth(path -> path[4], port -> {
            assertThat(reads("ai", port).get("auth", "workspace/" + WORKSPACE)).isEqualTo("workspace");
            assertThat(reads("ai", port).get("auth", "member/" + WORKSPACE + "/" + user)).isEqualTo("member");
            for (String resource : List.of(members(List.of(user)), "email/" + user,
                    "known-members/" + WORKSPACE + "/" + user, "actor/4711", "workspace/" + WORKSPACE + "/" + user)) {
                assertThatThrownBy(() -> reads("ai", port).get("auth", resource)).as(resource)
                        .isInstanceOf(IllegalStateException.class);
            }
        });
    }

    @Test
    void onlyNotificationMayReadAnAddressOrAskWhatStillExists() throws Exception {
        UUID user = UUID.randomUUID();
        for (String owner : List.of("auth", "board")) {
            var calls = new CopyOnWriteArrayList<String>();
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
            ScopedReads.registerHandler(server, owner, KEY, path -> {
                calls.add(path[4]);
                return "answered";
            });
            server.start();
            try {
                int port = server.getAddress().getPort();
                String list = "/" + WORKSPACE + "/" + user + "," + UUID.randomUUID();
                var resources = owner.equals("auth") ? List.of("email/" + user, "known-members" + list, "workspace/" + WORKSPACE)
                        : List.of("active-task-contexts" + list, "known-boards" + list, "task-title/" + WORKSPACE + "/" + user,
                                "task-deadline/" + WORKSPACE + "/" + user);
                for (String resource : resources) {
                    // Every service asks this before it erases a workspace.
                    boolean allMayAsk = resource.startsWith("workspace/");
                    for (String caller : allMayAsk ? List.of("gateway", "auth")
                            : List.of("gitci", "board", "ai", "gateway", "auth")) {
                        assertThatThrownBy(() -> reads(caller, port).get(owner, resource)).as(caller + " " + resource)
                                .isInstanceOf(IllegalStateException.class);
                    }
                }
                for (String broken : List.of("email/", "email/" + user + "/" + user, "email/someone@example.test",
                        "email/" + user + "," + user, "known-members/" + WORKSPACE, "known-boards/" + WORKSPACE + "/x",
                        "workspace/", "workspace/" + WORKSPACE + "/" + user, "task-title/" + WORKSPACE,
                        "task-title" + list)) {
                    assertThatThrownBy(() -> reads("notification", port).get(owner, broken)).as(broken)
                            .isInstanceOf(IllegalStateException.class);
                }
                assertThat(calls).as("a refused read never reaches the owner").isEmpty();
                for (String resource : resources) {
                    assertThat(reads("notification", port).get(owner, resource)).isEqualTo("answered");
                }
            } finally {
                server.stop(0);
            }
        }
    }

    private static void withAuth(Function<String[], String> reader, AuthCheck check) throws Exception {
        var auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(auth, "auth", KEY, reader);
        auth.start();
        try {
            check.run(auth.getAddress().getPort());
        } finally {
            auth.stop(0);
        }
    }

    private static NotificationScopedReadGateway gateway(int port) {
        return NotificationApplication.scopedGateway(reads("notification", port));
    }

    private static ScopedReads reads(String caller, int port) {
        return new ScopedReads(caller, KEY, owner -> "http://127.0.0.1:" + port);
    }

    private static List<UUID> users(int count) {
        return IntStream.range(0, count).mapToObj(index -> UUID.randomUUID()).toList();
    }

    private static String members(List<UUID> users) {
        return "members/" + WORKSPACE + "/" + users.stream().map(UUID::toString).collect(Collectors.joining(","));
    }

    private static String answers(String[] path, java.util.function.Predicate<UUID> member) {
        return Arrays.stream(path[6].split(",")).map(user -> user + ":" + member.test(UUID.fromString(user)))
                .collect(Collectors.joining("\n"));
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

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
