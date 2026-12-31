package io.devflow.split;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/** Chat at the gateway: real sockets, a stub Auth, and a stub AI whose frames the test sends through the relay. */
class GatewayChatIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
    private static final String CHAT = "/user/queue/chat";
    private static final String PRIVATE_PATH = "/internal/ai/chat/";
    private static final Map<String, UUID> ACTORS = new ConcurrentHashMap<>();
    private static final AtomicInteger AUTH_STATUS = new AtomicInteger(200);
    private static final BlockingQueue<Call> CALLS = new LinkedBlockingQueue<>();
    private static final AtomicInteger CALL_COUNT = new AtomicInteger();
    private static volatile int aiStatus = 200;
    private static volatile boolean silent;
    private static volatile Checks paused;

    @TempDir static Path temp;
    private static HttpServer auth;
    private static HttpServer ai;
    private static ServletWebServerApplicationContext gateway;
    private static int relayPort;

    private final List<Probe> sockets = new ArrayList<>();
    private final UUID user = UUID.randomUUID();
    private final UUID conversation = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();

    /** One open call to AI. It ends when the test lets it or when the gateway hangs up. */
    private record Call(UUID stream, JsonNode question, String authorization, boolean signed, Duration budget,
            CountDownLatch finish, CountDownLatch hungUp) {
        void awaitHangUp() throws InterruptedException {
            assertThat(hungUp.await(5, TimeUnit.SECONDS)).as("the gateway hangs up").isTrue();
        }
    }

    @BeforeAll
    static void startStack() throws IOException {
        Files.write(temp.resolve("key"), KEY);
        auth = server("/internal/auth/session", GatewayChatIntegrationTest::authDecision);
        ai = server(PRIVATE_PATH, GatewayChatIntegrationTest::answer);
        relayPort = RelayPorts.free();
        gateway = startGateway(relayPort);
    }

    @AfterAll
    static void stopStack() {
        gateway.close();
        auth.stop(0);
        ai.stop(0);
        HTTP.close();
    }

    @BeforeEach
    void reset() {
        AUTH_STATUS.set(200);
        aiStatus = 200;
        silent = false;
        paused = null;
        CALLS.clear();
        CALL_COUNT.set(0);
    }

    @AfterEach
    void closeSockets() throws InterruptedException {
        sockets.forEach(probe -> probe.socket.abort());
        await(() -> streams(gateway) == 0);
    }

    @Test
    void anAnswerReachesEverySessionOfItsUserInOrderAndNobodyElse() throws Exception {
        var asking = chatting(user);
        var otherTab = chatting(user);
        var stranger = chatting(UUID.randomUUID());

        asking.send("/app/chat", question(conversation));

        var call = CALLS.poll(5, TimeUnit.SECONDS);
        assertThat(call).isNotNull();
        assertThat(call.signed()).isTrue();
        assertThat(call.budget()).isBetween(Duration.ofSeconds(110), Duration.ofSeconds(121));
        assertThat(ACTORS).containsEntry(call.authorization(), user);
        // Nothing but the known fields goes on.
        assertThat(call.question()).isEqualTo(JSON.valueToTree(Map.of("conversationId", conversation,
                "workspaceId", workspace, "message", "How many tasks are left?")));

        String last = frame(conversation, 1, "END", "");
        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "xin chào "))).isEqualTo(204);
        assertThat(relay(call, 2, user, last)).isEqualTo(204);

        for (var probe : List.of(asking, otherTab)) {
            assertThat(probe.next().path("content").asText()).isEqualTo("xin chào ");
            // The payload is passed on as AI wrote it.
            assertThat(probe.nextText()).isEqualTo(last);
            assertThat(probe.quiet()).isTrue();
        }
        assertThat(stranger.quiet()).isTrue();
        assertThat(streams(gateway)).isZero();
        assertThat(relay(call, 3, user, frame(conversation, 2, "CHUNK", "late"))).isEqualTo(410);
        assertThat(call.hungUp().getCount()).as("a complete answer is not hung up on").isEqualTo(1);
        call.finish().countDown();
        assertThat(asking.quiet()).isTrue();
    }

    @Test
    void onlyTheTwoChatDestinationsAreOpenAndOnlyToAReader() throws Exception {
        for (String destination : List.of("/user/" + user + "/queue/chat", CHAT, "/queue/chat", "/app/chat/",
                "/app/chat/other", "/app/chats", "/topic/chat", "/app/**")) {
            var probe = chatting(user);
            probe.send(destination, question(conversation));
            assertThat(probe.awaitError()).as(destination).contains("STOMP_COMMAND_DENIED");
        }
        for (String destination : List.of("/user/" + user + "/queue/chat", "/queue/chat", "/topic/chat")) {
            var probe = connect(gateway, user);
            probe.raw("SUBSCRIBE\nid:1\ndestination:" + destination + "\n\n\0");
            assertThat(probe.awaitError()).as(destination).contains("STOMP_SUBSCRIPTION_DENIED");
        }
        var deaf = connect(gateway, user);
        deaf.send("/app/chat", question(conversation));
        assertThat(deaf.awaitError()).contains("STOMP_CHAT_NOT_SUBSCRIBED");

        var probe = chatting(user);
        for (String unreadable : List.of("{", "[]", "{\"conversationId\":\"1-1-1-1-1\"}", "{\"message\":\"hi\"}",
                "{\"conversationId\":\"" + conversation + "\",\"conversationId\":\"" + conversation + "\"}")) {
            probe.send("/app/chat", unreadable);
        }
        assertThat(probe.quiet()).isTrue();
        assertThat(CALL_COUNT).hasValue(0);

        // The private call has no public path, not even with a valid signature.
        String path = PRIVATE_PATH + UUID.randomUUID();
        assertThat(post(gateway.getWebServer().getPort(), path, "gateway", new byte[] {'{', '}'})).isEqualTo(404);
    }

    @Test
    void theZoneAndThePreviousTurnsGoOnButNoFrameAboveTheLimit() throws Exception {
        var probe = chatting(user);
        var body = JSON.createObjectNode().put("conversationId", conversation.toString())
                .put("workspaceId", workspace.toString()).put("message", "Thế còn của Quốc Bảo?")
                .put("timeZone", "Asia/Ho_Chi_Minh").put("contextTaskId", UUID.randomUUID().toString());
        var history = body.putArray("history");
        for (int i = 0; i < 3; i++) {
            history.addObject().put("question", "ệ".repeat(300)).put("answer", "ệ".repeat(400));
        }

        probe.send("/app/chat", JSON.writeValueAsString(body));

        var call = CALLS.poll(5, TimeUnit.SECONDS);
        assertThat(call).isNotNull();
        assertThat(call.question()).isEqualTo(body);

        history.addObject().put("question", "ệ".repeat(300)).put("answer", "ệ".repeat(400));
        probe.send("/app/chat", JSON.writeValueAsString(body));
        assertThat(probe.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        assertThat(CALLS.poll(300, TimeUnit.MILLISECONDS)).isNull();
        call.finish().countDown();
    }

    @Test
    void onlyAiMaySendChatFrames() throws Exception {
        var probe = chatting(user);
        probe.send("/app/chat", question(conversation));
        var call = CALLS.poll(5, TimeUnit.SECONDS);
        byte[] body = batch(call.stream(), 1, user, frame(conversation, 0, "CHUNK", "forged"));
        for (String caller : List.of("board", "gitci", "notification")) {
            assertThat(post(relayPort, "/relay", caller, body)).as(caller).isEqualTo(403);
        }
        assertThat(relay(call, 1, UUID.randomUUID(), frame(conversation, 0, "CHUNK", "x"))).isEqualTo(410);
        assertThat(post(relayPort, "/relay", "ai", batch(UUID.randomUUID(), 1, user,
                frame(conversation, 0, "CHUNK", "x")))).isEqualTo(410);
        assertThat(probe.quiet()).isTrue();
        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "real"))).isEqualTo(204);
        assertThat(probe.next().path("content").asText()).isEqualTo("real");
    }

    @Test
    void aRepeatedFrameIsRefusedAndALostOneEndsTheAnswerWithAnError() throws Exception {
        var probe = chatting(user);
        probe.send("/app/chat", question(conversation));
        var call = CALLS.poll(5, TimeUnit.SECONDS);
        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "one "))).isEqualTo(204);
        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "one "))).isEqualTo(409);
        assertThat(probe.next().path("content").asText()).isEqualTo("one ");

        assertThat(relay(call, 3, user, frame(conversation, 2, "CHUNK", "three"))).isEqualTo(410);

        assertError(probe.next(), conversation, "AI_CHAT_FAILED");
        call.awaitHangUp();
        assertThat(relay(call, 2, user, frame(conversation, 1, "CHUNK", "two "))).isEqualTo(410);
        assertThat(probe.quiet()).isTrue();
        assertThat(CALL_COUNT).hasValue(1);

        // A frame of another conversation does not belong to this stream either.
        UUID next = UUID.randomUUID();
        probe.send("/app/chat", question(next));
        call = CALLS.poll(5, TimeUnit.SECONDS);
        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "foreign"))).isEqualTo(410);
        assertError(probe.next(), next, "AI_CHAT_FAILED");
        call.awaitHangUp();
    }

    @Test
    void aCancelWorksOnlyForTheUsersOwnAnswer() throws Exception {
        var probe = chatting(user);
        var stranger = chatting(UUID.randomUUID());
        probe.send("/app/chat", question(conversation));
        var call = CALLS.poll(5, TimeUnit.SECONDS);

        stranger.send("/app/chat/cancel", "{\"conversationId\":\"" + conversation + "\"}");
        stranger.send("/app/chat/cancel", "{}");
        assertThat(stranger.quiet()).isTrue();
        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "one "))).isEqualTo(204);
        probe.next();

        probe.send("/app/chat/cancel", "{\"conversationId\":\"" + conversation + "\"}");

        assertThat(probe.nextText()).isEqualTo("{\"conversationId\":\"" + conversation
                + "\",\"seq\":-1,\"type\":\"END\",\"content\":\"\",\"metadata\":null}");
        call.awaitHangUp();
        assertThat(relay(call, 2, user, frame(conversation, 1, "CHUNK", "two"))).isEqualTo(410);
        probe.send("/app/chat/cancel", "{\"conversationId\":\"" + conversation + "\"}");
        assertThat(probe.quiet()).isTrue();
        assertThat(streams(gateway)).isZero();
    }

    @Test
    void aNewQuestionInTheSameConversationReplacesTheAnswer() throws Exception {
        var probe = chatting(user);
        probe.send("/app/chat", question(conversation));
        var first = CALLS.poll(5, TimeUnit.SECONDS);
        probe.send("/app/chat", question(conversation));
        var second = CALLS.poll(5, TimeUnit.SECONDS);

        first.awaitHangUp();
        assertThat(relay(first, 1, user, frame(conversation, 0, "CHUNK", "old"))).isEqualTo(410);
        assertThat(relay(second, 1, user, frame(conversation, 0, "CHUNK", "new"))).isEqualTo(204);
        assertThat(probe.next().path("content").asText()).isEqualTo("new");
        assertThat(probe.quiet()).isTrue();
    }

    /** The page knows an answer only by its conversation, so an old END would end the new answer. */
    @ParameterizedTest
    @ValueSource(strings = {"CHUNK", "END", "ERROR"})
    void aFrameWhoseReaderIsBeingCheckedDoesNotEnterTheAnswerThatReplacesIt(String type) throws Exception {
        var probe = chatting(user);
        var otherTab = chatting(user);
        probe.send("/app/chat", question(conversation));
        var first = CALLS.poll(5, TimeUnit.SECONDS);
        var checks = pauseAuth(2);
        var old = relayLater(first, frame(conversation, 0, type, "old"));
        assertThat(checks.entered().await(5, TimeUnit.SECONDS)).isTrue();
        probe.send("/app/chat", question(conversation));
        var second = CALLS.poll(5, TimeUnit.SECONDS);
        assertThat(second).isNotNull();
        first.awaitHangUp();
        checks.go().countDown();

        assertThat(old.get(5, TimeUnit.SECONDS)).isEqualTo(410);
        assertThat(relay(second, 1, user, frame(conversation, 0, "CHUNK", "new"))).isEqualTo(204);
        assertThat(relay(second, 2, user, frame(conversation, 1, "END", ""))).isEqualTo(204);
        for (var tab : List.of(probe, otherTab)) {
            assertThat(tab.next().path("content").asText()).isEqualTo("new");
            assertThat(tab.next().path("type").asText()).isEqualTo("END");
            assertThat(tab.quiet()).isTrue();
        }
        assertThat(streams(gateway)).isZero();
    }

    @Test
    void aCancelledAnswerEndsOnceAndBeforeTheNextOneBegins() throws Exception {
        var probe = chatting(user);
        probe.send("/app/chat", question(conversation));
        var first = CALLS.poll(5, TimeUnit.SECONDS);
        var checks = pauseAuth(1);
        var old = relayLater(first, frame(conversation, 0, "END", ""));
        assertThat(checks.entered().await(5, TimeUnit.SECONDS)).isTrue();
        probe.send("/app/chat/cancel", "{\"conversationId\":\"" + conversation + "\"}");
        var farewell = probe.next();
        assertThat(farewell.path("type").asText()).isEqualTo("END");
        assertThat(farewell.path("seq").asInt()).isEqualTo(-1);
        probe.send("/app/chat", question(conversation));
        var second = CALLS.poll(5, TimeUnit.SECONDS);
        assertThat(second).isNotNull();
        checks.go().countDown();

        assertThat(old.get(5, TimeUnit.SECONDS)).isEqualTo(410);
        assertThat(probe.quiet()).isTrue();
        assertThat(relay(second, 1, user, frame(conversation, 0, "CHUNK", "new"))).isEqualTo(204);
        assertThat(probe.next().path("content").asText()).isEqualTo("new");
    }

    @Test
    void aThirdAnswerOfOneUserAndAThirtyThirdOfAllAreRefused() throws Exception {
        for (int i = 0; i < 16; i++) {
            var probe = chatting(i == 0 ? user : UUID.randomUUID());
            probe.send("/app/chat", question(UUID.randomUUID()));
            probe.send("/app/chat", question(UUID.randomUUID()));
        }
        await(() -> CALL_COUNT.get() == 32);
        assertThat(streams(gateway)).isEqualTo(32);

        // The limit counts every socket of the user.
        var sameUser = chatting(user);
        sameUser.send("/app/chat", question(conversation));
        assertError(sameUser.next(), conversation, "AI_CHAT_STREAMS_LIMIT");
        var another = chatting(UUID.randomUUID());
        another.send("/app/chat", question(conversation));
        assertError(another.next(), conversation, "AI_CHAT_BUSY");

        sockets.get(3).socket.abort();
        await(() -> streams(gateway) == 30);
        another.send("/app/chat", question(conversation));
        await(() -> CALL_COUNT.get() == 33);
    }

    @Test
    void questionsShareTheUsersRequestBudget() throws Exception {
        var probe = chatting(user);
        UUID another = UUID.randomUUID();
        for (int i = 0; i < 70; i++) probe.send("/app/chat", question(conversation));
        for (int i = 0; i < 5; i++) probe.send("/app/chat", question(another));
        // The answer of the first conversation still runs, so an ERROR there would look like its end.
        assertError(probe.next(), another, "AI_RATE_LIMITED");
        assertThat(CALL_COUNT.get()).isLessThan(70);
        assertThat(streams(gateway)).isPositive();
    }

    @Test
    void aSessionThatEndedNeitherAsksNorStopsAnAnswer() throws Exception {
        var probe = chatting(user);
        probe.send("/app/chat", question(conversation));
        var call = CALLS.poll(5, TimeUnit.SECONDS);
        for (boolean cancel : List.of(true, false)) {
            var endedSession = chatting(user);
            ACTORS.remove("Bearer " + endedSession.token);
            if (cancel) endedSession.send("/app/chat/cancel", "{\"conversationId\":\"" + conversation + "\"}");
            else endedSession.send("/app/chat", question(conversation));
            assertThat(endedSession.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        }

        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "still here"))).isEqualTo(204);
        assertThat(probe.next().path("content").asText()).isEqualTo("still here");
        assertThat(CALL_COUNT).hasValue(1);
    }

    @Test
    void whileAuthDoesNotAnswerNoQuestionIsAskedAndNoAnswerIsReplaced() throws Exception {
        var probe = chatting(user);
        probe.send("/app/chat", question(conversation));
        var call = CALLS.poll(5, TimeUnit.SECONDS);
        UUID another = UUID.randomUUID();

        AUTH_STATUS.set(503);
        probe.send("/app/chat", question(conversation));
        probe.send("/app/chat/cancel", "{\"conversationId\":\"" + conversation + "\"}");
        probe.send("/app/chat", question(another));
        assertError(probe.next(), another, "MEMBERSHIP_CHECK_UNAVAILABLE");
        AUTH_STATUS.set(200);

        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "still here"))).isEqualTo(204);
        assertThat(probe.next().path("content").asText()).isEqualTo("still here");
        assertThat(CALL_COUNT).hasValue(1);
        assertThat(probe.closed).isNotDone();
    }

    @Test
    void anAnswerEndsWithTheSocketThatAsked() throws Exception {
        for (String farewell : List.of("abort", "UNSUBSCRIBE\nid:chat\n\n\0", "DISCONNECT\n\n\0")) {
            UUID actor = UUID.randomUUID();
            var asking = chatting(actor);
            var otherTab = chatting(actor);
            asking.send("/app/chat", question(conversation));
            var call = CALLS.poll(5, TimeUnit.SECONDS);
            assertThat(relay(call, 1, actor, frame(conversation, 0, "CHUNK", "one"))).isEqualTo(204);

            if ("abort".equals(farewell)) asking.socket.abort();
            else asking.raw(farewell);

            call.awaitHangUp();
            assertThat(relay(call, 2, actor, frame(conversation, 1, "CHUNK", "two"))).isEqualTo(410);
            otherTab.next();
            assertError(otherTab.next(), conversation, "AI_CHAT_FAILED");
        }
    }

    @Test
    void whateverBreaksTheCallEndsTheAnswerWithOneErrorAndAsksNobodyAgain() throws Exception {
        record Break(int status, boolean silence, String code) {}
        for (var how : List.of(new Break(200, false, "AI_CHAT_FAILED"), new Break(500, false, "AI_CHAT_FAILED"),
                new Break(401, false, "AUTHENTICATION_REQUIRED"), new Break(503, false, "MEMBERSHIP_CHECK_UNAVAILABLE"),
                new Break(200, true, "AI_CHAT_FAILED"))) {
            aiStatus = how.status();
            silent = how.silence();
            CALL_COUNT.set(0);
            var probe = chatting(UUID.randomUUID());
            probe.send("/app/chat", question(conversation));
            var call = CALLS.poll(5, TimeUnit.SECONDS);
            if (!how.silence()) call.finish().countDown();

            assertError(probe.next(Duration.ofSeconds(8)), conversation, how.code());
            call.finish().countDown();
            assertThat(probe.quiet()).isTrue();
            assertThat(CALL_COUNT).as(how.toString()).hasValue(1);
        }
    }

    @Test
    void whenAuthDoesNotAnswerTheReaderGetsAnErrorInsteadOfTheChunk() throws Exception {
        var probe = chatting(user);
        probe.send("/app/chat", question(conversation));
        var call = CALLS.poll(5, TimeUnit.SECONDS);
        AUTH_STATUS.set(503);

        assertThat(relay(call, 1, user, frame(conversation, 0, "CHUNK", "unverified"))).isEqualTo(410);

        assertError(probe.next(), conversation, "MEMBERSHIP_CHECK_UNAVAILABLE");
        call.awaitHangUp();
        assertThat(probe.closed).isNotDone();

        AUTH_STATUS.set(200);
        probe.send("/app/chat", question(conversation));
        call = CALLS.poll(5, TimeUnit.SECONDS);
        AUTH_STATUS.set(401);
        relay(call, 1, user, frame(conversation, 0, "CHUNK", "signed out"));
        assertThat(probe.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        assertThat(probe.quiet()).isTrue();
        call.awaitHangUp();
    }

    @Test
    void aReaderThatStopsReadingIsClosedAndTheAnswerEnds() throws Exception {
        var probe = chatting(user);
        probe.reading = false;
        probe.send("/app/chat", question(conversation));
        var call = CALLS.poll(5, TimeUnit.SECONDS);
        String large = "x".repeat(50_000);
        int status = 204;
        int sent = 0;
        while (status == 204 && sent < 1000) {
            status = relay(call, sent + 1, user, frame(conversation, sent, "CHUNK", large));
            sent++;
        }
        assertThat(status).isEqualTo(410);
        call.awaitHangUp();
        await(() -> streams(gateway) == 0);
    }

    @Test
    void aGatewayThatStopsHangsUpOnAi() throws Exception {
        var second = startGateway(RelayPorts.free());
        try {
            var probe = connect(second, user);
            probe.subscribe(CHAT);
            probe.send("/app/chat", question(conversation));
            var call = CALLS.poll(5, TimeUnit.SECONDS);
            second.close();
            call.awaitHangUp();
            assertThat(probe.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1001);
        } finally {
            second.close();
        }
    }

    private static void assertError(JsonNode frame, UUID conversation, String code) {
        assertThat(frame.path("type").asText()).as(frame.toString()).isEqualTo("ERROR");
        assertThat(frame.path("metadata").path("code").asText()).isEqualTo(code);
        assertThat(frame.path("conversationId").asText()).isEqualTo(conversation.toString());
        assertThat(frame.path("seq").asInt()).isEqualTo(-1);
        assertThat(frame.path("content").asText()).isNotBlank();
    }

    private String question(UUID conversation) throws IOException {
        return JSON.writeValueAsString(Map.of("conversationId", conversation, "workspaceId", workspace,
                "message", "How many tasks are left?", "userId", UUID.randomUUID()));
    }

    private static String frame(UUID conversation, int seq, String type, String content) throws IOException {
        var frame = new LinkedHashMap<String, Object>();
        frame.put("conversationId", conversation);
        frame.put("seq", seq);
        frame.put("type", type);
        frame.put("content", content);
        frame.put("metadata", null);
        return JSON.writeValueAsString(frame);
    }

    /** The next {@code count} session checks wait until the test lets them go. */
    private static Checks pauseAuth(int count) {
        var checks = new Checks(new Semaphore(count), new CountDownLatch(count), new CountDownLatch(1));
        paused = checks;
        return checks;
    }

    private record Checks(Semaphore left, CountDownLatch entered, CountDownLatch go) {}

    private FutureTask<Integer> relayLater(Call call, String frame) {
        var relay = new FutureTask<>(() -> relay(call, 1, user, frame));
        Thread.startVirtualThread(relay);
        return relay;
    }

    private static int relay(Call call, long sequence, UUID recipient, String frame) throws Exception {
        return post(relayPort, "/relay", "ai", batch(call.stream(), sequence, recipient, frame));
    }

    private static byte[] batch(UUID stream, long sequence, UUID recipient, String frame) throws IOException {
        var body = JSON.createObjectNode().put("producerId", stream.toString()).put("sequence", sequence)
                .put("destination", CHAT).put("recipientUserId", recipient.toString());
        body.putArray("messages").add(JSON.readTree(frame));
        return JSON.writeValueAsBytes(body);
    }

    private static int post(int port, String path, String caller, byte[] body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body));
        RequestSignature.sign(KEY, caller, "POST", path, Instant.now().plusSeconds(4), null,
                name -> "Content-Type".equalsIgnoreCase(name) ? List.of("application/json") : List.of(), body)
                .forEach(request::header);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            CALL_COUNT.incrementAndGet();
            byte[] body = exchange.getRequestBody().readAllBytes();
            var headers = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getRawPath();
            boolean signed = RequestSignature.verify(KEY, "gateway", "POST", path,
                    name -> headers.getOrDefault(name, List.of()), body);
            var call = new Call(UUID.fromString(path.substring(PRIVATE_PATH.length())), JSON.readTree(body),
                    headers.getFirst("Authorization"), signed, Duration.between(Instant.now(),
                            Instant.parse(headers.getFirst(RequestSignature.DEADLINE))),
                    new CountDownLatch(1), new CountDownLatch(1));
            int status = aiStatus;
            boolean quiet = silent;
            CALLS.add(call);
            if (status != 200) {
                exchange.sendResponseHeaders(status, -1);
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            try {
                while (!call.finish().await(50, TimeUnit.MILLISECONDS)) {
                    if (quiet) continue;
                    exchange.getResponseBody().write('.');
                    exchange.getResponseBody().flush();
                }
            } catch (IOException gone) {
                call.hungUp().countDown();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void authDecision(HttpExchange exchange) throws IOException {
        try (exchange) {
            var checks = paused;
            if (checks != null && checks.left().tryAcquire()) {
                checks.entered().countDown();
                try {
                    checks.go().await(5, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            }
            var received = new MockHttpServletRequest("GET", exchange.getRequestURI().getRawPath());
            exchange.getRequestHeaders().forEach((name, values) ->
                    values.forEach(value -> received.addHeader(name, value)));
            UUID actor = ACTORS.get(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            int status = !RequestSignature.verify(KEY, "gateway", received) ? 403 : actor == null ? 401 : AUTH_STATUS.get();
            byte[] answer = JSON.writeValueAsBytes(status == 200
                    ? Map.of("actorUserId", actor, "expiresAt", Instant.now().plusSeconds(2).toString())
                    : Map.of("code", "DENIED"));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, answer.length);
            exchange.getResponseBody().write(answer);
        }
    }

    private static HttpServer server(String path, com.sun.net.httpserver.HttpHandler handler) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 64);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext(path, handler);
        server.start();
        return server;
    }

    private static ServletWebServerApplicationContext startGateway(int privatePort) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Management.defaults(""));
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        });
        return (ServletWebServerApplicationContext) app.run("--server.port=0", "--management.server.port=-1",
                "--spring.main.banner-mode=off", "--spring.threads.virtual.enabled=true",
                "--devflow.split.internal-secret-file=" + temp.resolve("key"),
                "--devflow.split.relay-port=" + privatePort,
                "--devflow.split.auth-url=http://127.0.0.1:" + auth.getAddress().getPort(),
                "--devflow.split.ai-url=http://127.0.0.1:" + ai.getAddress().getPort());
    }

    private static double streams(ServletWebServerApplicationContext app) {
        return app.getBean(MeterRegistry.class).get("devflow.split.chat.streams").gauge().value();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private Probe chatting(UUID actor) throws Exception {
        var probe = connect(gateway, actor);
        probe.subscribe(CHAT);
        return probe;
    }

    private Probe connect(ServletWebServerApplicationContext app, UUID actor) throws Exception {
        String claims = "{\"exp\":" + Instant.now().plusSeconds(300).getEpochSecond() + ",\"jti\":\"" + UUID.randomUUID() + "\"}";
        String token = "e30." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(claims.getBytes(StandardCharsets.US_ASCII)) + ".test";
        ACTORS.put("Bearer " + token, actor);
        var probe = new Probe();
        probe.token = token;
        probe.socket = HTTP.newWebSocketBuilder().subprotocols("v12.stomp").buildAsync(
                URI.create("ws://127.0.0.1:" + app.getWebServer().getPort() + "/ws"), probe).get(5, TimeUnit.SECONDS);
        sockets.add(probe);
        probe.raw("CONNECT\naccept-version:1.2\nheart-beat:10000,10000\nAuthorization:Bearer " + token + "\n\n\0");
        assertThat(probe.others.poll(5, TimeUnit.SECONDS)).startsWith("CONNECTED\n");
        return probe;
    }

    private static final class Probe implements WebSocket.Listener {
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final BlockingQueue<String> others = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder incoming = new StringBuilder();
        private volatile boolean reading = true;
        private String token;
        private WebSocket socket;

        void raw(String frame) throws Exception {
            socket.sendText(frame, true).get(5, TimeUnit.SECONDS);
        }

        void send(String destination, String body) throws Exception {
            raw("SEND\ndestination:" + destination + "\ncontent-length:"
                    + body.getBytes(StandardCharsets.UTF_8).length + "\n\n" + body + "\0");
        }

        void subscribe(String destination) throws Exception {
            raw("SUBSCRIBE\nid:chat\ndestination:" + destination + "\nreceipt:r\n\n\0");
            assertThat(others.poll(5, TimeUnit.SECONDS)).startsWith("RECEIPT\n");
        }

        JsonNode next() throws Exception {
            return next(Duration.ofSeconds(5));
        }

        JsonNode next(Duration timeout) throws Exception {
            String text = messages.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(text).as("a chat frame").isNotNull();
            return JSON.readTree(text);
        }

        String nextText() throws InterruptedException {
            return messages.poll(5, TimeUnit.SECONDS);
        }

        boolean quiet() throws InterruptedException {
            Thread.sleep(200);
            return messages.isEmpty();
        }

        String awaitError() throws Exception {
            String error = others.poll(5, TimeUnit.SECONDS);
            closed.get(5, TimeUnit.SECONDS);
            return String.valueOf(error);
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
            if (reading) socket.request(1);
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
