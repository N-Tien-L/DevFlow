package io.devflow.split;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.embedded.tomcat.ConnectorStartFailedException;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ApplicationContextException;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The monolith's chat contract on the real gateway and the real AI owner: STOMP in, the private call, and the answer
 * back over the realtime relay. Auth, Board and the provider are stubs.
 */
@ExtendWith(OutputCaptureExtension.class)
class AiChatSplitIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final String PROVIDER_KEY = "provider-key-canary-" + UUID.randomUUID();
    private static final String QUESTION = "How many tasks are left?";
    private static final String ANSWER =
            "2 of 3 tasks are not done yet (to do: 1, in progress: 1, in review: 0; done: 1).";
    private static final String BREAKDOWN = "gợi ý chia task cho module báo cáo";
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID ASSIGNEE = UUID.randomUUID();

    private static final Set<UUID> OUTSIDERS = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> REVOKED = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean AUTH_UP = new AtomicBoolean(true);
    private static final AtomicInteger PROVIDER_CALLS = new AtomicInteger();
    private static final List<String> PROMPTS = new CopyOnWriteArrayList<>();
    private static final List<String> TOKENS = new CopyOnWriteArrayList<>();
    private static volatile int providerStatus;
    private static volatile Runnable duringCall;

    @TempDir static Path temp;
    private static HttpServer auth;
    private static HttpServer board;
    private static HttpServer provider;

    private final List<ServletWebServerApplicationContext> contexts = new ArrayList<>();
    private final List<Probe> sockets = new ArrayList<>();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID FOREIGN_TASK = UUID.randomUUID();
    private final UUID conversation = UUID.randomUUID();

    private record Stack(ServletWebServerApplicationContext ai, ServletWebServerApplicationContext gateway) {}

    @BeforeAll
    static void startStubs() throws IOException {
        Files.write(temp.resolve("split.key"), KEY);
        Files.writeString(temp.resolve("provider.key"), PROVIDER_KEY + "\n");
        auth = server(AiChatSplitIntegrationTest::authDecision);
        provider = server(AiChatSplitIntegrationTest::completion);
        board = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(board, "board", KEY, AiChatSplitIntegrationTest::boardRead);
        board.start();
    }

    @AfterAll
    static void stopStubs() {
        auth.stop(0);
        provider.stop(0);
        board.stop(0);
        HTTP.close();
    }

    @BeforeEach
    void reset() {
        AUTH_UP.set(true);
        PROVIDER_CALLS.set(0);
        PROMPTS.clear();
        TOKENS.clear();
        providerStatus = 200;
        duringCall = () -> {};
    }

    @AfterEach
    void stop() {
        sockets.forEach(probe -> probe.socket.abort());
        contexts.reversed().forEach(ServletWebServerApplicationContext::close);
        contexts.clear();
    }

    // The four tests of the monolith's ChatStompIntegrationTest.

    @Test
    void twoMembersChattingAtOnceEachReceiveOnlyTheirOwnOrderedAnswer() throws Exception {
        var stack = stack("absent.key");
        var aliceTab = chatting(stack, alice);
        var bobTab = chatting(stack, bob);
        UUID bobConversation = UUID.randomUUID();

        aliceTab.ask(conversation, WORKSPACE, QUESTION);
        bobTab.ask(bobConversation, WORKSPACE, QUESTION);

        assertAnswer(aliceTab.answer(), conversation);
        assertAnswer(bobTab.answer(), bobConversation);
        assertThat(aliceTab.quiet()).isTrue();
        assertThat(bobTab.quiet()).isTrue();
    }

    @Test
    void userWithSeveralSessionsGetsTheAnswerOnEverySession() throws Exception {
        var stack = stack("absent.key");
        var chatTab = chatting(stack, alice);
        var otherTab = chatting(stack, alice);
        var notificationsOnly = connect(stack, alice);
        notificationsOnly.subscribe("/user/queue/notifications");

        chatTab.ask(conversation, WORKSPACE, QUESTION);

        assertAnswer(chatTab.answer(), conversation);
        assertAnswer(otherTab.answer(), conversation);
        assertThat(notificationsOnly.quiet()).isTrue();
    }

    @Test
    void aForeignAndAnUnknownWorkspaceGiveTheSameSingleError() throws Exception {
        var stack = stack("provider.key");
        OUTSIDERS.add(alice);
        var tab = chatting(stack, alice);
        var texts = new ArrayList<String>();
        for (UUID workspace : List.of(WORKSPACE, FOREIGN_WORKSPACE, UUID.randomUUID())) {
            for (String message : List.of(QUESTION, "hello", BREAKDOWN)) {
                tab.ask(conversation, workspace, message);
                var frames = tab.answer();
                assertError(frames, "WORKSPACE_ACCESS_DENIED");
                assertThat(frames).hasSize(1);
                texts.add(frames.getFirst().toString());
            }
        }
        assertThat(texts).hasSize(9);
        assertThat(Set.copyOf(texts)).hasSize(1);
        assertThat(PROVIDER_CALLS).hasValue(0);
    }

    @Test
    void forgedFramesCannotReachAnotherUsersChatQueue() throws Exception {
        var stack = stack("absent.key");
        var bobTab = chatting(stack, bob);
        var eavesdropper = connect(stack, alice);
        eavesdropper.raw("SUBSCRIBE\nid:x\ndestination:/user/" + bob + "/queue/chat\n\n\0");
        var forger = connect(stack, alice);
        forger.send("/user/" + bob + "/queue/chat", JSON.writeValueAsString(Map.of("conversationId", conversation,
                "seq", 0, "type", "TASK_PROPOSAL", "content", "Click to create")));
        assertThat(forger.closed.get(5, TimeUnit.SECONDS)).isPositive();

        UUID bobConversation = UUID.randomUUID();
        bobTab.ask(bobConversation, WORKSPACE, QUESTION);

        assertAnswer(bobTab.answer(), bobConversation);
        assertThat(eavesdropper.quiet()).isTrue();
    }

    // The split's own rules.

    @Test
    void withoutAKeyTheAnswerIsLabelledOfflineAndNoProviderIsCalled() throws Exception {
        var tab = chatting(stack("absent.key"), alice);
        for (String message : List.of(QUESTION, "hello", BREAKDOWN)) {
            tab.ask(conversation, WORKSPACE, message);
            var frames = tab.answer();
            assertThat(frames.getLast().path("type").asText()).as(message).isEqualTo("END");
            assertThat(frames.getLast().path("metadata")).isEqualTo(JSON.readTree("{\"offline\":true}"));
        }
        assertThat(PROVIDER_CALLS).hasValue(0);
    }

    @Test
    void aBreakdownBecomesOneProposalWithoutAnyContentInTheLogs(CapturedOutput output) throws Exception {
        var tab = chatting(stack("provider.key"), alice);
        String canary = "question-canary-" + UUID.randomUUID();

        tab.ask(conversation, WORKSPACE, BREAKDOWN + " " + canary);

        var frames = tab.answer();
        assertThat(frames).as(frames.toString()).hasSize(2);
        assertThat(frames.getFirst().path("type").asText()).isEqualTo("TASK_PROPOSAL");
        assertThat(frames.getFirst().path("metadata").path("proposals")).hasSize(3);
        assertThat(frames.getFirst().toString()).contains("answer-canary");
        assertThat(frames.getLast().path("seq").asInt()).isEqualTo(1);
        assertThat(frames.getLast().path("metadata").isNull()).as("a model's answer is not offline").isTrue();
        assertThat(PROVIDER_CALLS).hasValue(1);
        assertThat(PROMPTS.getFirst()).contains(canary);
        assertThat(output.getAll()).doesNotContain(canary, "answer-canary", PROVIDER_KEY)
                .doesNotContain(TOKENS.toArray(String[]::new));
    }

    @Test
    void aFollowUpReachesTheModelWithItsTurnsAndTheReadersZoneAndNoneOfItReachesTheLogs(CapturedOutput output)
            throws Exception {
        var tab = chatting(stack("provider.key"), alice);
        providerStatus = 400;
        String body = JSON.writeValueAsString(Map.of("conversationId", conversation, "workspaceId", WORKSPACE,
                "message", "And who is on it?", "timeZone", "Asia/Ho_Chi_Minh", "history",
                List.of(Map.of("question", "turn-canary-one"), Map.of("question", "turn-canary-two", "answer",
                        "turn-canary-three", "extra", 1))));

        tab.send("/app/chat", body);

        assertThat(tab.next().path("type").asText()).isEqualTo("ERROR");
        assertThat(PROMPTS.getFirst()).contains("turn-canary-two", "turn-canary-three", "Asia/Ho_Chi_Minh")
                .doesNotContain("turn-canary-one");
        assertThat(output.getAll()).doesNotContain("turn-canary");

        PROMPTS.clear();
        tab.send("/app/chat", body.replace("Asia/Ho_Chi_Minh", "Mars/Olympus"));
        var refused = tab.next();
        assertThat(refused.path("metadata").path("code").asText()).isEqualTo("INVALID_TIME_ZONE");
        assertThat(PROMPTS).isEmpty();
    }

    @Test
    void aQuestionAboutATaskCarriesItsContextAndAnyOtherTaskIsRefused() throws Exception {
        var tab = chatting(stack("provider.key"), alice);
        providerStatus = 400;
        var body = new LinkedHashMap<String, Object>(Map.of("conversationId", conversation, "workspaceId", WORKSPACE,
                "message", "what should I check first?", "contextTaskId", TASK));

        tab.send("/app/chat", JSON.writeValueAsString(body));

        assertThat(tab.next().path("type").asText()).isEqualTo("ERROR");
        assertThat(PROMPTS.getFirst()).contains("BEGIN TASK CONTEXT", "Checkout^button^fails");

        for (Object other : List.of(UUID.randomUUID(), FOREIGN_TASK)) {
            PROMPTS.clear();
            body.put("contextTaskId", other);
            tab.send("/app/chat", JSON.writeValueAsString(body));
            assertThat(tab.next().path("metadata").path("code").asText()).isEqualTo("WORKSPACE_ACCESS_DENIED");
            assertThat(PROMPTS).isEmpty();
        }

        body.put("contextTaskId", "not-a-task");
        tab.send("/app/chat", JSON.writeValueAsString(body));
        assertThat(tab.next().path("type").asText()).isEqualTo("ERROR");
        assertThat(PROMPTS).isEmpty();
    }

    @Test
    void aQuestionAboutATaskUsesTheReaderZoneForItsDates() throws Exception {
        var tab = chatting(stack("provider.key"), alice);
        providerStatus = 400;
        var body = new LinkedHashMap<String, Object>(Map.of("conversationId", conversation, "workspaceId", WORKSPACE,
                "message", "When is it due?", "contextTaskId", TASK, "timeZone", "Asia/Ho_Chi_Minh"));

        tab.send("/app/chat", JSON.writeValueAsString(body));

        assertThat(tab.next().path("type").asText()).isEqualTo("ERROR");
        assertThat(PROMPTS.getFirst()).contains("Due date: 2026-12-01 17:00 (Asia/Ho_Chi_Minh)",
                "Assignees: Sam^Assignee", "Checklist: none", "Blocking tasks: none");
    }

    @Test
    void anAnswerMayTakeLongerThanTheGatewayWaitsForASignOfLife() throws Exception {
        var tab = chatting(stack("provider.key"), alice);
        duringCall = () -> pause(6500);

        tab.ask(conversation, WORKSPACE, BREAKDOWN);

        var frames = tab.answer();
        assertThat(frames).as(frames.toString()).hasSize(2);
        assertThat(frames.getFirst().path("type").asText()).isEqualTo("TASK_PROPOSAL");
        assertThat(PROVIDER_CALLS).hasValue(1);
    }

    @Test
    void aRemovedMemberAndAnEndedSessionGetNoFurtherChunk() throws Exception {
        var stack = stack("absent.key", "--devflow.ai.chat.stream-delay-ms=500");
        record Loss(Runnable event, Runnable undo, String code) {}
        for (var loss : List.of(
                new Loss(() -> OUTSIDERS.add(alice), () -> OUTSIDERS.remove(alice), "WORKSPACE_ACCESS_DENIED"),
                new Loss(() -> AUTH_UP.set(false), () -> AUTH_UP.set(true), "MEMBERSHIP_CHECK_UNAVAILABLE"))) {
            var tab = chatting(stack, alice);
            tab.ask(conversation, WORKSPACE, QUESTION);
            assertThat(tab.next().path("type").asText()).isEqualTo("CHUNK");
            loss.event().run();
            JsonNode last = tab.next();
            loss.undo().run();
            assertError(List.of(last), loss.code());
            assertThat(tab.quiet()).isTrue();
        }

        var tab = chatting(stack, alice);
        tab.ask(conversation, WORKSPACE, QUESTION);
        assertThat(tab.next().path("type").asText()).isEqualTo("CHUNK");
        REVOKED.add(alice);
        // The refusal cannot be delivered to a session that has ended, so its socket closes.
        assertThat(tab.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        assertThat(tab.messages).noneMatch(frame -> frame.contains("\"CHUNK\""));
    }

    @Test
    void whoeverLosesAccessDuringTheProviderCallDoesNotSeeItsAnswer() throws Exception {
        var tab = chatting(stack("provider.key"), alice);
        duringCall = () -> OUTSIDERS.add(alice);

        tab.ask(conversation, WORKSPACE, BREAKDOWN);

        var frames = tab.answer();
        assertThat(frames).hasSize(1);
        assertError(frames, "WORKSPACE_ACCESS_DENIED");
        assertThat(PROVIDER_CALLS).hasValue(1);
    }

    @Test
    void theProviderIsCalledTwiceAtMostAndOnceAfterATimeout() throws Exception {
        var tab = chatting(stack("provider.key", "--devflow.ai.gemini.read-timeout=1s"), alice);
        providerStatus = 500;
        tab.ask(conversation, WORKSPACE, BREAKDOWN);
        assertError(tab.answer(), "AI_PROVIDER_UNAVAILABLE");
        assertThat(PROVIDER_CALLS).hasValue(2);

        PROVIDER_CALLS.set(0);
        providerStatus = 200;
        duringCall = () -> pause(2000);
        tab.ask(conversation, WORKSPACE, BREAKDOWN);
        assertError(tab.answer(), "AI_PROVIDER_UNAVAILABLE");
        Thread.sleep(500);
        assertThat(PROVIDER_CALLS).hasValue(1);
    }

    @Test
    void theRateLimitIsTheOneOfTheOtherRoutesAndSparesGreetings() throws Exception {
        var tab = chatting(stack("absent.key", "--devflow.ai.rate-limit.capacity=1"), alice);
        tab.ask(conversation, WORKSPACE, QUESTION);
        assertAnswer(tab.answer(), conversation);
        tab.ask(conversation, WORKSPACE, QUESTION);
        assertError(tab.answer(), "AI_RATE_LIMITED");
        tab.ask(conversation, WORKSPACE, "hello");
        assertThat(tab.answer().getLast().path("type").asText()).isEqualTo("END");
        tab.ask(conversation, WORKSPACE, "x".repeat(2001));
        assertError(tab.answer(), "AI_MESSAGE_TOO_LONG");
    }

    @Test
    void cancelAndDisconnectStopTheProviderCall() throws Exception {
        for (boolean answering : List.of(false, true)) {
            try (var hanging = new HangingProvider(answering)) {
                var stack = stack("provider.key", "--devflow.ai.gemini.base-url=" + hanging.url());
                var tab = chatting(stack, alice);
                tab.ask(conversation, WORKSPACE, BREAKDOWN);
                hanging.awaitCall();
                tab.send("/app/chat/cancel", "{\"conversationId\":\"" + conversation + "\"}");
                assertThat(tab.next().path("seq").asInt()).isEqualTo(-1);
                hanging.awaitHangUp();
                assertThat(tab.quiet()).isTrue();

                tab.ask(conversation, WORKSPACE, BREAKDOWN);
                hanging.awaitCall();
                tab.socket.abort();
                hanging.awaitHangUp();
                Thread.sleep(300);
                assertThat(hanging.calls).hasValue(2);
            }
        }
    }

    @Test
    void anAiRestartEndsTheAnswerWithAnErrorAndIsNotRetried() throws Exception {
        try (var hanging = new HangingProvider(false)) {
            var stack = stack("provider.key", "--devflow.ai.gemini.base-url=" + hanging.url());
            var tab = chatting(stack, alice);
            tab.ask(conversation, WORKSPACE, BREAKDOWN);
            hanging.awaitCall();

            stack.ai().close();

            assertError(List.of(tab.next()), "AI_CHAT_FAILED");
            hanging.awaitHangUp();
            assertThat(tab.quiet()).isTrue();
            assertThat(hanging.calls).hasValue(1);
        }
    }

    @Test
    void aGatewayRestartStopsTheProviderCall() throws Exception {
        try (var hanging = new HangingProvider(false)) {
            var stack = stack("provider.key", "--devflow.ai.gemini.base-url=" + hanging.url());
            var tab = chatting(stack, alice);
            tab.ask(conversation, WORKSPACE, BREAKDOWN);
            hanging.awaitCall();

            stack.gateway().close();

            hanging.awaitHangUp();
            assertThat(tab.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1001);
            assertThat(hanging.calls).hasValue(1);
        }
    }

    @Test
    void theChatCallIsPrivateToTheGateway() throws Exception {
        var stack = stack("absent.key");
        String path = "/internal/ai/chat/" + UUID.randomUUID();
        byte[] body = question(conversation, WORKSPACE, QUESTION).getBytes(StandardCharsets.UTF_8);
        for (String caller : List.of("", "board", "notification", "ai")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port(stack.ai()) + path))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + token(alice))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            if (!caller.isEmpty()) {
                RequestSignature.sign(KEY, caller, "POST", path, Instant.now().plusSeconds(4), null,
                        name -> "Content-Type".equalsIgnoreCase(name) ? List.of("application/json") : List.of(), body)
                        .forEach(request::header);
            }
            var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(caller + response.body()).isBetween(400, 404);
        }
        assertThat(HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port(stack.gateway()) + path))
                .header("Authorization", "Bearer " + token(alice)).POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
    }

    private static void assertAnswer(List<JsonNode> frames, UUID conversation) {
        var text = new StringBuilder();
        for (int i = 0; i < frames.size(); i++) {
            JsonNode frame = frames.get(i);
            assertThat(frame.path("conversationId").asText()).isEqualTo(conversation.toString());
            assertThat(frame.path("seq").asInt()).isEqualTo(i);
            assertThat(frame.path("type").asText()).isEqualTo(i == frames.size() - 1 ? "END" : "CHUNK");
            text.append(frame.path("content").asText());
        }
        assertThat(text.toString()).isEqualTo(ANSWER);
    }

    private static void assertError(List<JsonNode> frames, String code) {
        assertThat(frames.getLast().path("type").asText()).as(frames.toString()).isEqualTo("ERROR");
        assertThat(frames.getLast().path("metadata").path("code").asText()).isEqualTo(code);
    }

    /** AI must know the relay port before the gateway opens it, so another process can take it in between. */
    private Stack stack(String providerKey, String... options) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                return stack(freePort(), providerKey, options);
            } catch (ApplicationContextException failure) {
                if (attempt == 3 || !(failure.getCause() instanceof ConnectorStartFailedException)) throw failure;
                contexts.removeLast().close();
            }
        }
    }

    private Stack stack(int relayPort, String providerKey, String... options) {
        String secret = "--devflow.split.internal-secret-file=" + temp.resolve("split.key");
        var aiArgs = new ArrayList<>(List.of("--devflow.split.auth-url=" + url(auth), secret,
                "--devflow.split.board-reads-url=" + url(board),
                "--devflow.split.relay-url=http://127.0.0.1:" + relayPort + "/relay",
                "--devflow.split.ai-provider-key-file=" + temp.resolve(providerKey),
                "--devflow.ai.resilience.initial-backoff=10ms"));
        if (Arrays.stream(options).noneMatch(option -> option.contains("base-url"))) {
            aiArgs.add("--devflow.ai.gemini.base-url=" + url(provider));
        }
        aiArgs.addAll(Arrays.asList(options));
        var ai = start("ai", AiApplication::registerRest, aiArgs.toArray(String[]::new));
        var gateway = start("", null, "--devflow.split.auth-url=" + url(auth), secret,
                "--devflow.split.relay-port=" + relayPort, "--devflow.split.ai-url=http://127.0.0.1:" + port(ai));
        return new Stack(ai, gateway);
    }

    private ServletWebServerApplicationContext start(String service,
            java.util.function.Consumer<org.springframework.beans.factory.config.SingletonBeanRegistry> configure,
            String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", service, "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off",
                "spring.threads.virtual.enabled", true));
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new SimpleMeterRegistry());
            if (configure != null) configure.accept(beans);
        });
        var context = (ServletWebServerApplicationContext) app.run(args);
        contexts.add(context);
        return context;
    }

    private static int port(ServletWebServerApplicationContext context) {
        return context.getWebServer().getPort();
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String token(UUID user) {
        String claims = "{\"sub\":\"" + user + "\",\"jti\":\"" + UUID.randomUUID() + "\",\"exp\":"
                + Instant.now().plusSeconds(300).getEpochSecond() + "}";
        String token = "e30." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(claims.getBytes(StandardCharsets.US_ASCII)) + ".test";
        TOKENS.add(token);
        return token;
    }

    private static String question(UUID conversation, UUID workspace, String message) throws IOException {
        return JSON.writeValueAsString(Map.of("conversationId", conversation, "workspaceId", workspace,
                "message", message));
    }

    private static String boardRead(String[] path) {
        if ("task-home".equals(path[4])) {
            UUID task = UUID.fromString(path[5]);
            if (task.equals(TASK)) return WORKSPACE + ":" + UUID.randomUUID() + ":true";
            return task.equals(FOREIGN_TASK) ? FOREIGN_WORKSPACE + ":" + UUID.randomUUID() + ":true" : "";
        }
        if ("ai-task".equals(path[4]) && TASK.toString().equals(path[6])) {
            try {
                return JSON.writeValueAsString(Map.of("title", "Checkout button fails", "status", "TODO",
                        "assigneeIds", List.of()));
            } catch (IOException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
        if ("ai-thread".equals(path[4])) return "null";
        if ("ai-facts".equals(path[4])) return facts(WORKSPACE.toString().equals(path[5]));
        if ("ai-checklist".equals(path[4]) || "ai-checklist-items".equals(path[4])
                || "ai-tasks".equals(path[4]) && !WORKSPACE.toString().equals(path[5])) return "[]";
        if (!WORKSPACE.toString().equals(path[5])) return "[]";
        if (!"ai-tasks".equals(path[4])) return "[]";
        try {
            var tasks = new ArrayList<Map<String, Object>>();
            for (String status : List.of("TODO", "IN_PROGRESS", "DONE")) {
                var task = new LinkedHashMap<String, Object>();
                task.put("id", UUID.randomUUID());
                task.put("title", "Task " + status);
                task.put("status", status);
                task.put("dueDate", null);
                task.put("assigneeIds", "TODO".equals(status) ? List.of() : List.of(ASSIGNEE));
                tasks.add(task);
            }
            return JSON.writeValueAsString(Map.of("total", 3, "tasks", tasks));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String facts(boolean own) {
        if (!own) {
            return json(Map.of("totalTasks", 0, "boards", List.of(), "sprints", List.of(), "tasks", List.of(),
                    "changes", List.of()));
        }
        var task = new LinkedHashMap<String, Object>();
        task.put("id", TASK.toString());
        task.put("key", "T-1");
        task.put("title", "Checkout button fails");
        task.put("boardId", UUID.randomUUID().toString());
        task.put("status", "TODO");
        task.put("assigneeIds", List.of(ASSIGNEE));
        task.put("dueAt", "2026-12-01T10:00:00Z");
        task.put("priority", "HIGH");
        task.put("points", 3);
        task.put("sprintId", null);
        task.put("completedAt", null);
        task.put("labels", List.of());
        task.put("blockers", List.of());
        return json(Map.of("totalTasks", 1, "boards", List.of(), "sprints", List.of(),
                "tasks", List.of(task), "changes", List.of()));
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void completion(HttpExchange exchange) throws IOException {
        try (exchange) {
            PROVIDER_CALLS.incrementAndGet();
            PROMPTS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            duringCall.run();
            if (providerStatus != 200) {
                respond(exchange, providerStatus, Map.of("error", Map.of("message", "stub failure")));
                return;
            }
            var subtasks = List.of("First", "Second", "Third").stream().map(title -> Map.of("title", title + " step",
                    "description", "Do the answer-canary", "checklist", List.of("Check"))).toList();
            respond(exchange, 200, Map.of("id", "stub", "object", "chat.completion", "created", 1, "model", "stub",
                    "choices", List.of(Map.of("index", 0, "finish_reason", "stop", "message", Map.of("role", "assistant",
                            "content", JSON.writeValueAsString(Map.of("subtasks", subtasks))))),
                    "usage", Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2)));
        }
    }

    private static void authDecision(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getRawPath();
            var received = new MockHttpServletRequest("GET", path);
            headers.forEach((name, values) -> values.forEach(value -> received.addHeader(name, value)));
            if (!RequestSignature.verify(KEY, headers.getFirst(RequestSignature.CALLER), received)) {
                respond(exchange, 403, Map.of("code", "FORGED_INTERNAL_CALLER"));
                return;
            }
            if (!AUTH_UP.get()) {
                respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                return;
            }
            UUID actor = UUID.fromString(JSON.readTree(Base64.getUrlDecoder()
                    .decode(headers.getFirst("Authorization").split("\\.")[1])).path("sub").asText());
            if (REVOKED.contains(actor)) {
                respond(exchange, 401, Map.of("code", "SESSION_REVOKED"));
                return;
            }
            var body = new LinkedHashMap<String, Object>(Map.of("id", actor, "actorUserId", actor,
                    "expiresAt", Instant.now().plusSeconds(3).toString()));
            if (path.startsWith("/internal/auth/workspaces/")) {
                String[] parts = path.split("/");
                if (OUTSIDERS.contains(actor) || !WORKSPACE.toString().equals(parts[4])) {
                    respond(exchange, 403, Map.of("code", "FORBIDDEN"));
                    return;
                }
                body.put("role", "MEMBER");
                if ("names".equals(parts[5])) {
                    var names = new LinkedHashMap<String, String>();
                    for (String id : parts[6].split(",")) names.put(id, "Sam Assignee");
                    body.put("names", names);
                }
            }
            respond(exchange, 200, body);
        }
    }

    private static HttpServer server(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", handler);
        server.start();
        return server;
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void pause(int millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private Probe chatting(Stack stack, UUID user) throws Exception {
        var probe = connect(stack, user);
        probe.subscribe("/user/queue/chat");
        return probe;
    }

    private Probe connect(Stack stack, UUID user) throws Exception {
        var probe = new Probe();
        probe.socket = HTTP.newWebSocketBuilder().subprotocols("v12.stomp").buildAsync(
                URI.create("ws://127.0.0.1:" + port(stack.gateway()) + "/ws"), probe).get(5, TimeUnit.SECONDS);
        sockets.add(probe);
        probe.raw("CONNECT\naccept-version:1.2\nheart-beat:10000,10000\nAuthorization:Bearer " + token(user) + "\n\n\0");
        assertThat(probe.others.poll(5, TimeUnit.SECONDS)).startsWith("CONNECTED\n");
        return probe;
    }

    /** A provider that never finishes: it says nothing, or stops after the start of a body. */
    private static final class HangingProvider implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
        private final AtomicInteger calls = new AtomicInteger();
        private final BlockingQueue<CountDownLatch> open = new LinkedBlockingQueue<>();
        private CountDownLatch current;

        HangingProvider(boolean answering) throws IOException {
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket socket = server.accept();
                        Thread.ofVirtual().start(() -> hold(socket, answering));
                    } catch (IOException closed) {
                        return;
                    }
                }
            });
        }

        private void hold(Socket socket, boolean answering) {
            var hungUp = new CountDownLatch(1);
            try (socket) {
                var in = socket.getInputStream();
                if (in.read() < 0) return;
                calls.incrementAndGet();
                if (answering) {
                    socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                            + "Content-Length: 1000\r\n\r\n{\"id\":").getBytes(StandardCharsets.US_ASCII));
                }
                open.add(hungUp);
                while (in.read() >= 0) { }
            } catch (IOException reset) {
                // A reset is a hang-up too.
            } finally {
                hungUp.countDown();
            }
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        void awaitCall() throws InterruptedException {
            current = open.poll(5, TimeUnit.SECONDS);
            assertThat(current).as("a provider call").isNotNull();
            Thread.sleep(200);
            assertThat(current.getCount()).as("the call is still open").isEqualTo(1);
        }

        void awaitHangUp() throws InterruptedException {
            assertThat(current.await(5, TimeUnit.SECONDS)).as("the provider call ends").isTrue();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    private static final class Probe implements WebSocket.Listener {
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final BlockingQueue<String> others = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder incoming = new StringBuilder();
        private WebSocket socket;

        void raw(String frame) throws Exception {
            socket.sendText(frame, true).get(5, TimeUnit.SECONDS);
        }

        void send(String destination, String body) throws Exception {
            raw("SEND\ndestination:" + destination + "\ncontent-length:"
                    + body.getBytes(StandardCharsets.UTF_8).length + "\n\n" + body + "\0");
        }

        void ask(UUID conversation, UUID workspace, String message) throws Exception {
            send("/app/chat", question(conversation, workspace, message));
        }

        void subscribe(String destination) throws Exception {
            raw("SUBSCRIBE\nid:s\ndestination:" + destination + "\nreceipt:r\n\n\0");
            assertThat(others.poll(5, TimeUnit.SECONDS)).startsWith("RECEIPT\n");
        }

        JsonNode next() throws Exception {
            String text = messages.poll(8, TimeUnit.SECONDS);
            assertThat(text).as("a chat frame").isNotNull();
            return JSON.readTree(text);
        }

        /** Every frame up to END or ERROR, in the order in which they came. */
        List<JsonNode> answer() throws Exception {
            var frames = new ArrayList<JsonNode>();
            do frames.add(next());
            while (!Set.of("END", "ERROR").contains(frames.getLast().path("type").asText()));
            return frames;
        }

        boolean quiet() throws InterruptedException {
            Thread.sleep(300);
            return messages.isEmpty();
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            incoming.append(data);
            if (last) {
                String frame = incoming.toString();
                incoming.setLength(0);
                if (frame.startsWith("MESSAGE\n")) {
                    messages.add(frame.substring(frame.indexOf("\n\n") + 2, frame.length() - 1));
                } else if (!"\n".equals(frame)) {
                    others.add(frame);
                }
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            closed.completeExceptionally(error);
        }
    }
}
