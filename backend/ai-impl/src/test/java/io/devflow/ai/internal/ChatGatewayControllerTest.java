package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.CancelChatRequest;
import io.devflow.ai.api.ChatMessageRequest;
import io.devflow.ai.api.ChatMessageResponse;
import io.devflow.ai.api.ChatMessageType;
import io.devflow.ai.api.ProjectQueryAnswer;
import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.api.TaskBreakdownProposal.ProposedTask;
import io.devflow.ai.internal.breakdown.TaskBreakdownService;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.qa.ProjectFixture;
import io.devflow.ai.internal.qa.ProjectQueryService;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.support.TestBoardDirectory;
import io.devflow.ai.internal.support.TestMembershipDirectory;
import io.devflow.ai.internal.support.TestUserDirectory;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.security.Principal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Acceptance criteria tests for T-034: Per-User Streaming ChatGatewayController over STOMP.
 *
 * <p>Verifies:
 * <ul>
 *   <li>Per-user isolation: two concurrent chat sessions receive only their own replies;</li>
 *   <li>Membership check: non-member access is rejected with an error message;</li>
 *   <li>Sequenced streaming: chunks stream in monotonic order and conclude with an END message;</li>
 *   <li>Task proposal routing: task breakdown intent yields a TASK_PROPOSAL message with metadata;</li>
 *   <li>Rate limit enforcement: requests exceeding the bucket are rejected with ERROR;</li>
 *   <li>Cancellation: active streams can be aborted on demand.</li>
 * </ul>
 */
@SpringBootTest(classes = TestAiApplication.class, properties = {
        "devflow.ai.rate-limit.capacity=5",
        "devflow.ai.rate-limit.period=1h",
        "devflow.ai.chat.stream-delay-ms=0"
})
@Import({ProjectFixture.FixedClock.class, ChatGatewayControllerTest.MembershipEventCounter.class})
@DisplayName("T-034: ChatGatewayController & ChatStreamService STOMP Tests")
class ChatGatewayControllerTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class MembershipEventCounter {

        private final ConcurrentHashMap<UUID, AtomicInteger> counts = new ConcurrentHashMap<>();

        @EventListener
        void onCheck(WorkspaceMembershipCheckRequestedEvent event) {
            counts.computeIfAbsent(event.userId(), ignored -> new AtomicInteger()).incrementAndGet();
        }

        int countFor(UUID userId) {
            AtomicInteger counter = counts.get(userId);
            return counter == null ? 0 : counter.get();
        }

        void reset() {
            counts.clear();
        }
    }

    @MockitoBean
    private SimpMessagingTemplate messagingTemplate;

    @Autowired
    private ChatGatewayController chatGatewayController;

    @Autowired
    private TestMembershipDirectory membershipDirectory;

    @Autowired
    private TestUserDirectory userDirectory;

    @Autowired
    private TestBoardDirectory boardDirectory;

    @Autowired
    private ChatStreamService chatStreamService;

    @Autowired
    private AiProperties aiProperties;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private MembershipEventCounter membershipEventCounter;

    private ProjectFixture fixture;
    private final List<CapturedMessage> capturedMessages = new CopyOnWriteArrayList<>();

    private record CapturedMessage(String destinationUser, String destinationQueue, ChatMessageResponse payload) {}

    @BeforeEach
    void setUp() {
        fixture = new ProjectFixture(userDirectory, membershipDirectory, boardDirectory);
        capturedMessages.clear();
        membershipEventCounter.reset();

        Mockito.doAnswer(invocation -> {
            String user = invocation.getArgument(0);
            String queue = invocation.getArgument(1);
            ChatMessageResponse response = invocation.getArgument(2);
            capturedMessages.add(new CapturedMessage(user, queue, response));
            return null;
        }).when(messagingTemplate).convertAndSendToUser(any(), any(), any());
    }

    @Test
    @DisplayName("Two users chatting concurrently only receive their own responses on /user/queue/chat")
    void twoConcurrentUsers_receiveOnlyTheirOwnMessages() {
        UUID user1 = fixture.askerId;
        UUID user2 = fixture.bobId;
        UUID workspaceId = fixture.projectId;

        // Ensure both users are members of the workspace
        membershipDirectory.addMember(user1, workspaceId);
        membershipDirectory.addMember(user2, workspaceId);

        UUID conv1 = UUID.randomUUID();
        UUID conv2 = UUID.randomUUID();

        ChatMessageRequest request1 = new ChatMessageRequest(conv1, workspaceId, "how many tasks are left in this project?");
        ChatMessageRequest request2 = new ChatMessageRequest(conv2, workspaceId, "du an con bao nhieu task?");

        chatGatewayController.chat(request1, principal(user1));
        chatGatewayController.chat(request2, principal(user2));

        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> userMessages(user1).stream().anyMatch(m -> m.payload().type() == ChatMessageType.END)
                        && userMessages(user2).stream().anyMatch(m -> m.payload().type() == ChatMessageType.END));

        List<CapturedMessage> user1Msgs = userMessages(user1);
        List<CapturedMessage> user2Msgs = userMessages(user2);

        assertThat(user1Msgs).isNotEmpty();
        assertThat(user2Msgs).isNotEmpty();

        // Check user 1 received only conv1
        assertThat(user1Msgs).allMatch(m -> m.payload().conversationId().equals(conv1));
        assertThat(user1Msgs).allMatch(m -> m.destinationQueue().equals("/queue/chat"));

        // Check user 2 received only conv2
        assertThat(user2Msgs).allMatch(m -> m.payload().conversationId().equals(conv2));
        assertThat(user2Msgs).allMatch(m -> m.destinationQueue().equals("/queue/chat"));

        // Verify no crosstalk
        assertThat(user1Msgs).noneMatch(m -> m.payload().conversationId().equals(conv2));
        assertThat(user2Msgs).noneMatch(m -> m.payload().conversationId().equals(conv1));
    }

    @Test
    @DisplayName("User not in workspace is rejected with ERROR message")
    void nonMemberUser_rejectedWithErrorMessage() {
        UUID outsider = userDirectory.addUser("Eve Outsider");
        UUID workspaceId = fixture.projectId;
        UUID convId = UUID.randomUUID();

        ChatMessageRequest request = new ChatMessageRequest(convId, workspaceId, "how many tasks are left in this project?");
        chatGatewayController.chat(request, principal(outsider));

        Awaitility.await()
                .atMost(Duration.ofSeconds(3))
                .until(() -> !userMessages(outsider).isEmpty());

        List<CapturedMessage> msgs = userMessages(outsider);
        assertThat(msgs).hasSize(1);
        ChatMessageResponse errorResponse = msgs.get(0).payload();
        assertThat(errorResponse.type()).isEqualTo(ChatMessageType.ERROR);
        assertThat(errorResponse.conversationId()).isEqualTo(convId);
        assertThat(errorResponse.seq()).isEqualTo(-1);
        assertThat(errorResponse.content()).containsIgnoringCase("access");
        assertThat(errorResponse.metadata()).containsEntry("code", "WORKSPACE_ACCESS_DENIED");
    }

    @Test
    @DisplayName("Streaming chunks have monotonic sequence numbers and conclude with END")
    void streamResponse_sequencesInOrderAndEndsWithEnd() {
        UUID user = fixture.askerId;
        UUID workspaceId = fixture.projectId;
        UUID convId = UUID.randomUUID();

        ChatMessageRequest request = new ChatMessageRequest(convId, workspaceId, "how many tasks are left in this project?");
        chatGatewayController.chat(request, principal(user));

        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> userMessages(user).stream().anyMatch(m -> m.payload().type() == ChatMessageType.END));

        List<ChatMessageResponse> responses = userMessages(user).stream().map(CapturedMessage::payload).toList();
        assertThat(responses).isNotEmpty();

        // Last message must be END
        ChatMessageResponse last = responses.get(responses.size() - 1);
        assertThat(last.type()).isEqualTo(ChatMessageType.END);

        // Previous messages must be CHUNKs with strictly increasing seq starting from 0
        List<ChatMessageResponse> chunks = responses.subList(0, responses.size() - 1);
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).seq()).isEqualTo(i);
            assertThat(chunks.get(i).type()).isEqualTo(ChatMessageType.CHUNK);
            assertThat(chunks.get(i).content()).isNotEmpty();
        }
    }

    @Test
    @DisplayName("Task breakdown intent returns TASK_PROPOSAL message with proposal list in metadata")
    void taskBreakdownIntent_returnsTaskProposal() {
        UUID user = fixture.askerId;
        UUID workspaceId = fixture.projectId;
        UUID convId = UUID.randomUUID();

        ChatMessageRequest request = new ChatMessageRequest(convId, workspaceId, "hãy chia task cho tính năng thanh toán VNPay");
        chatGatewayController.chat(request, principal(user));

        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> userMessages(user).stream().anyMatch(m -> m.payload().type() == ChatMessageType.END));

        List<ChatMessageResponse> responses = userMessages(user).stream().map(CapturedMessage::payload).toList();
        assertThat(responses).hasSize(2);

        ChatMessageResponse proposalMsg = responses.get(0);
        assertThat(proposalMsg.type()).isEqualTo(ChatMessageType.TASK_PROPOSAL);
        assertThat(proposalMsg.conversationId()).isEqualTo(convId);
        assertThat(proposalMsg.content()).isEqualTo(ChatStreamService.PROPOSAL_INTRO_VI);
        assertThat(proposalMsg.metadata()).containsKey("proposals");

        Object proposals = proposalMsg.metadata().get("proposals");
        assertThat(proposals).isInstanceOf(List.class);
        List<?> proposalList = (List<?>) proposals;
        assertThat(proposalList).isNotEmpty();

        ChatMessageResponse endMsg = responses.get(1);
        assertThat(endMsg.type()).isEqualTo(ChatMessageType.END);
        assertThat(endMsg.conversationId()).isEqualTo(convId);
    }

    @Test
    @DisplayName("Input validation rejects missing fields or oversized messages with ERROR")
    void inputValidation_rejectsInvalidInputs() {
        UUID user = fixture.askerId;
        UUID convId = UUID.randomUUID();

        // 1. Missing workspaceId
        ChatMessageRequest missingWorkspace = new ChatMessageRequest(convId, null, "Hello");
        chatGatewayController.chat(missingWorkspace, principal(user));

        Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> !userMessages(user).isEmpty());
        assertThat(userMessages(user).get(0).payload().type()).isEqualTo(ChatMessageType.ERROR);
        assertThat(userMessages(user).get(0).payload().content()).containsIgnoringCase("workspaceId");

        capturedMessages.clear();

        // 2. Blank message
        ChatMessageRequest blankMsg = new ChatMessageRequest(convId, fixture.projectId, "   ");
        chatGatewayController.chat(blankMsg, principal(user));

        Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> !userMessages(user).isEmpty());
        assertThat(userMessages(user).get(0).payload().type()).isEqualTo(ChatMessageType.ERROR);
        assertThat(userMessages(user).get(0).payload().content()).containsIgnoringCase("Message is required");

        capturedMessages.clear();

        // 3. Oversized message (> 2000 chars)
        String longText = "a".repeat(2001);
        ChatMessageRequest oversizedMsg = new ChatMessageRequest(convId, fixture.projectId, longText);
        chatGatewayController.chat(oversizedMsg, principal(user));

        Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> !userMessages(user).isEmpty());
        assertThat(userMessages(user).get(0).payload().type()).isEqualTo(ChatMessageType.ERROR);
        assertThat(userMessages(user).get(0).payload().content()).containsIgnoringCase("must not exceed");

        capturedMessages.clear();

        // 4. Unknown time zone, also for a message that needs no date
        chatGatewayController.chat(new ChatMessageRequest(convId, fixture.projectId, null, "Hello", "Mars/Olympus",
                null), principal(user));

        Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> !userMessages(user).isEmpty());
        assertThat(userMessages(user).get(0).payload().type()).isEqualTo(ChatMessageType.ERROR);
        assertThat(userMessages(user).get(0).payload().metadata()).containsEntry("code", "INVALID_TIME_ZONE");
    }

    @Test
    @DisplayName("Cancelling an unknown or finished conversation sends nothing")
    void cancelUnknownConversation_sendsNothing() {
        chatGatewayController.cancel(new CancelChatRequest(UUID.randomUUID()), principal(fixture.askerId));

        assertThat(userMessages(fixture.askerId)).isEmpty();
    }

    @Test
    @DisplayName("Cancel stops an active stream: END(-1) is the last frame and the user's slot is released")
    void cancelChat_stopsActiveStream() {
        UUID user = fixture.askerId;
        UUID convId = UUID.randomUUID();
        withStreamDelay(150, () -> {
            chatGatewayController.chat(new ChatMessageRequest(convId, fixture.projectId,
                    "how many tasks are left in this project?"), principal(user));
            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> userMessages(user).stream().anyMatch(m -> m.payload().type() == ChatMessageType.CHUNK));

            chatGatewayController.cancel(new CancelChatRequest(convId), principal(user));

            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> chatStreamService.activeStreamCount(user) == 0);
            sleepQuietly(400);
            List<ChatMessageResponse> frames = userMessages(user).stream().map(CapturedMessage::payload).toList();
            ChatMessageResponse last = frames.get(frames.size() - 1);
            assertThat(last.type()).isEqualTo(ChatMessageType.END);
            assertThat(last.seq()).isEqualTo(-1);
            assertThat(frames).filteredOn(f -> f.type() == ChatMessageType.END).hasSize(1);
            assertThat(frames).noneMatch(f -> f.type() == ChatMessageType.ERROR);
        });
    }

    @Test
    @DisplayName("A user cannot cancel another user's stream, even with the same conversationId")
    void cancelByAnotherUser_isIgnored() {
        UUID owner = fixture.askerId;
        UUID other = fixture.bobId;
        UUID convId = UUID.randomUUID();
        withStreamDelay(50, () -> {
            chatGatewayController.chat(new ChatMessageRequest(convId, fixture.projectId,
                    "how many tasks are left in this project?"), principal(owner));
            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> userMessages(owner).stream().anyMatch(m -> m.payload().type() == ChatMessageType.CHUNK));

            chatGatewayController.cancel(new CancelChatRequest(convId), principal(other));

            Awaitility.await().atMost(Duration.ofSeconds(5))
                    .until(() -> userMessages(owner).stream().anyMatch(m -> m.payload().type() == ChatMessageType.END));
            ChatMessageResponse end = userMessages(owner).stream().map(CapturedMessage::payload)
                    .filter(f -> f.type() == ChatMessageType.END).findFirst().orElseThrow();
            assertThat(end.seq()).isPositive();
            assertThat(userMessages(other)).isEmpty();
        });
    }

    @Test
    @DisplayName("A user may run at most max-streams-per-user answers at once")
    void concurrentStreamsPerUser_areCapped() {
        UUID user = userDirectory.addUser("Parallel Asker");
        membershipDirectory.addMember(user, fixture.projectId);
        int limit = aiProperties.getChat().getMaxStreamsPerUser();
        withStreamDelay(150, () -> {
            for (int i = 0; i < limit; i++) {
                chatGatewayController.chat(new ChatMessageRequest(UUID.randomUUID(), fixture.projectId,
                        "how many tasks are left in this project?"), principal(user));
            }
            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> chatStreamService.activeStreamCount(user) == limit);

            UUID refused = UUID.randomUUID();
            chatGatewayController.chat(new ChatMessageRequest(refused, fixture.projectId,
                    "how many tasks are left in this project?"), principal(user));

            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> userMessages(user).stream().anyMatch(m -> m.payload().conversationId().equals(refused)));
            ChatMessageResponse error = userMessages(user).stream().map(CapturedMessage::payload)
                    .filter(f -> f.conversationId().equals(refused)).findFirst().orElseThrow();
            assertThat(error.type()).isEqualTo(ChatMessageType.ERROR);
            assertThat(error.metadata()).containsEntry("code", "AI_CHAT_STREAMS_LIMIT");

            Awaitility.await().atMost(Duration.ofSeconds(10))
                    .until(() -> chatStreamService.activeStreamCount(user) == 0);
        });
    }

    @Test
    @DisplayName("Chunks reassemble to the full answer with no characters lost")
    void splitIntoChunks_keepsEveryCharacter() {
        String text = "2 of 5 tasks  are not done yet" + System.lineSeparator() + "(to do: 2, in progress: 1).";
        List<String> chunks = ChatStreamService.splitIntoChunks(text, 25);
        assertThat(String.join("", chunks)).isEqualTo(text);
        assertThat(chunks).allMatch(chunk -> !chunk.isEmpty());
        assertThat(ChatStreamService.splitIntoChunks("", 25)).isEmpty();
    }

    @Test
    @DisplayName("Exceeding per-user rate limit returns ERROR message")
    void rateLimitExceeded_returnsErrorMessage() {
        UUID rateLimitedUser = userDirectory.addUser("Fast Chatter");
        UUID workspaceId = fixture.projectId;
        membershipDirectory.addMember(rateLimitedUser, workspaceId);

        // Consume 5 allowed requests
        for (int i = 0; i < 5; i++) {
            UUID convId = UUID.randomUUID();
            ChatMessageRequest req = new ChatMessageRequest(convId, workspaceId, "how many tasks are left in this project?");
            chatGatewayController.chat(req, principal(rateLimitedUser));
            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> userMessages(rateLimitedUser).stream()
                            .anyMatch(m -> m.payload().conversationId().equals(convId) && m.payload().type() == ChatMessageType.END));
        }

        capturedMessages.clear();

        // 6th request should be rate-limited
        UUID conv6 = UUID.randomUUID();
        ChatMessageRequest req6 = new ChatMessageRequest(conv6, workspaceId, "how many tasks are left in this project?");
        chatGatewayController.chat(req6, principal(rateLimitedUser));

        Awaitility.await().atMost(Duration.ofSeconds(3))
                .until(() -> !userMessages(rateLimitedUser).isEmpty());

        List<CapturedMessage> msgs = userMessages(rateLimitedUser);
        assertThat(msgs).hasSize(1);
        ChatMessageResponse err = msgs.get(0).payload();
        assertThat(err.type()).isEqualTo(ChatMessageType.ERROR);
        assertThat(err.conversationId()).isEqualTo(conv6);
        assertThat(err.content()).containsIgnoringCase("Too many AI requests");
    }

    @Test
    @DisplayName("T-082: EN/VI greetings are localized and exempt from AI rate-limit consumption")
    void greetings_areLocalizedAndExemptFromRateLimit() {
        UUID user = userDirectory.addUser("Greeter");
        UUID workspaceId = fixture.projectId;
        membershipDirectory.addMember(user, workspaceId);

        // Exhaust all 5 AI tokens with Q&A calls.
        for (int i = 0; i < 5; i++) {
            UUID convId = UUID.randomUUID();
            chatGatewayController.chat(new ChatMessageRequest(convId, workspaceId,
                    "how many tasks are left in this project?"), principal(user));
            awaitEnd(user, convId);
        }
        // Confirm the 6th Q&A call is rate-limited.
        UUID blockedConv = UUID.randomUUID();
        chatGatewayController.chat(new ChatMessageRequest(blockedConv, workspaceId,
                "how many tasks are left in this project?"), principal(user));
        awaitConversationMessage(user, blockedConv);
        assertThat(conversationFrames(user, blockedConv).get(0).metadata())
                .containsEntry("code", "AI_RATE_LIMITED");
        double rateLimitedBefore = totalRateLimitedCount();

        // Repeated EN and VI greetings still succeed with zero rate-limit rejections.
        for (int i = 0; i < 6; i++) {
            boolean vi = (i % 2 == 1);
            UUID greetConv = UUID.randomUUID();
            chatGatewayController.chat(new ChatMessageRequest(
                    greetConv, workspaceId, vi ? "Xin chào" : "Hello"), principal(user));
            awaitEnd(user, greetConv);
            assertThat(reassembleOrderedChunks(conversationFrames(user, greetConv)))
                    .isEqualTo(vi ? ChatStreamService.GREETING_VI : ChatStreamService.GREETING_EN);
        }
        assertThat(totalRateLimitedCount()).isEqualTo(rateLimitedBefore);

        // A fresh user sending > capacity greetings retains their full Q&A quota.
        UUID freshUser = userDirectory.addUser("Fresh Greeter");
        membershipDirectory.addMember(freshUser, workspaceId);
        for (int i = 0; i < 6; i++) {
            UUID greetConv = UUID.randomUUID();
            chatGatewayController.chat(new ChatMessageRequest(greetConv, workspaceId, "Hi!"), principal(freshUser));
            awaitEnd(freshUser, greetConv);
        }
        UUID qaConv = UUID.randomUUID();
        chatGatewayController.chat(new ChatMessageRequest(qaConv, workspaceId,
                "how many tasks are left in this project?"), principal(freshUser));
        awaitEnd(freshUser, qaConv);
        assertThat(conversationFrames(freshUser, qaConv)).noneMatch(f -> f.type() == ChatMessageType.ERROR);
    }

    @Test
    @DisplayName("T-082: Non-member sending a greeting is rejected with WORKSPACE_ACCESS_DENIED")
    void nonMemberGreeting_rejectedWithAccessDenied() {
        UUID outsider = userDirectory.addUser("Greeting Outsider");
        UUID convId = UUID.randomUUID();

        chatGatewayController.chat(new ChatMessageRequest(convId, fixture.projectId, "hello"), principal(outsider));
        awaitConversationMessage(outsider, convId);

        List<ChatMessageResponse> frames = conversationFrames(outsider, convId);
        assertThat(frames).hasSize(1);
        assertThat(frames.get(0).type()).isEqualTo(ChatMessageType.ERROR);
        assertThat(frames.get(0).seq()).isEqualTo(-1);
        assertThat(frames.get(0).metadata()).containsEntry("code", "WORKSPACE_ACCESS_DENIED");
    }

    @Test
    @DisplayName("T-082: Greeting-prefixed and subtask/breakdown questions route to Q&A; EN breakdown gets EN intro")
    void intentRouting_andEnglishProposalIntro() {
        UUID user = fixture.askerId;
        UUID workspaceId = fixture.projectId;

        UUID viQuestionConv = UUID.randomUUID();
        chatGatewayController.chat(new ChatMessageRequest(
                viQuestionConv, workspaceId, "Xin chào, còn bao nhiêu task?"), principal(user));
        awaitEnd(user, viQuestionConv);
        String viAnswer = reassembleOrderedChunks(conversationFrames(user, viQuestionConv));
        assertThat(viAnswer)
                .isNotBlank()
                .isNotEqualTo(ChatStreamService.GREETING_VI)
                .isNotEqualTo(ChatStreamService.GREETING_EN);
        assertThat(conversationFrames(user, viQuestionConv))
                .noneMatch(f -> f.type() == ChatMessageType.TASK_PROPOSAL);

        UUID enSubtaskQuestionConv = UUID.randomUUID();
        chatGatewayController.chat(new ChatMessageRequest(
                enSubtaskQuestionConv, workspaceId, "How many subtasks are left?"), principal(user));
        awaitEnd(user, enSubtaskQuestionConv);
        assertThat(conversationFrames(user, enSubtaskQuestionConv))
                .noneMatch(f -> f.type() == ChatMessageType.TASK_PROPOSAL);

        UUID enBreakdownConv = UUID.randomUUID();
        chatGatewayController.chat(new ChatMessageRequest(
                enBreakdownConv, workspaceId, "Break down OAuth login into subtasks"), principal(user));
        awaitEnd(user, enBreakdownConv);
        List<ChatMessageResponse> breakdownFrames = conversationFrames(user, enBreakdownConv);
        assertThat(breakdownFrames).hasSize(2);
        assertThat(breakdownFrames.get(0).type()).isEqualTo(ChatMessageType.TASK_PROPOSAL);
        assertThat(breakdownFrames.get(0).content()).isEqualTo(ChatStreamService.PROPOSAL_INTRO_EN);
        assertThat(breakdownFrames.get(0).metadata()).containsKey("proposals");
        assertThat(breakdownFrames.get(1).type()).isEqualTo(ChatMessageType.END);
        assertThat(breakdownFrames.get(1).seq()).isEqualTo(1);
    }

    @Test
    @DisplayName("T-082: Delegated Q&A and task breakdown emit exactly one membership check event each")
    void delegatedMessages_checkMembershipExactlyOnce() {
        UUID workspaceId = fixture.projectId;
        UUID qaUser = userDirectory.addUser("Single Check QA");
        UUID breakdownUser = userDirectory.addUser("Single Check Breakdown");
        membershipDirectory.addMember(qaUser, workspaceId);
        membershipDirectory.addMember(breakdownUser, workspaceId);

        UUID qaConv = UUID.randomUUID();
        chatGatewayController.chat(new ChatMessageRequest(
                qaConv, workspaceId, "how many tasks are left in this project?"), principal(qaUser));
        awaitEnd(qaUser, qaConv);
        assertThat(membershipEventCounter.countFor(qaUser)).isEqualTo(1);

        UUID breakdownConv = UUID.randomUUID();
        chatGatewayController.chat(new ChatMessageRequest(
                breakdownConv, workspaceId, "Break down OAuth login into subtasks"), principal(breakdownUser));
        awaitEnd(breakdownUser, breakdownConv);
        assertThat(membershipEventCounter.countFor(breakdownUser)).isEqualTo(1);
    }

    @Test
    @DisplayName("T-082: Maps provider outage, prompt rejection, membership failure, and unexpected errors safely")
    void errorMapping_andVerifiedMemberDelegation() {
        SimpMessagingTemplate localTemplate = mock(SimpMessagingTemplate.class);
        WorkspaceMembershipChecker localMembership = mock(WorkspaceMembershipChecker.class);
        TaskBreakdownService localBreakdown = mock(TaskBreakdownService.class);
        ProjectQueryService localQuery = mock(ProjectQueryService.class);
        AiProperties localProps = new AiProperties();
        localProps.getChat().setStreamDelayMs(0);

        List<ChatMessageResponse> sent = new CopyOnWriteArrayList<>();
        Mockito.doAnswer(inv -> {
            sent.add(inv.getArgument(2));
            return null;
        }).when(localTemplate).convertAndSendToUser(any(), any(), any());

        ChatStreamService localService = new ChatStreamService(
                localTemplate, localMembership, localBreakdown, localQuery, localProps);
        try {
            UUID userId = UUID.randomUUID();
            UUID workspaceId = UUID.randomUUID();

            // 1. AiProviderUnavailableException -> AI_PROVIDER_UNAVAILABLE, no upstream cause leaked.
            when(localQuery.answerVerifiedMember(userId, workspaceId, "How many subtasks are left?", null, null))
                    .thenThrow(new AiProviderUnavailableException(30, new RuntimeException("upstream secret body")));
            UUID conv1 = UUID.randomUUID();
            localService.handleChat(userId, new ChatMessageRequest(conv1, workspaceId, "How many subtasks are left?"));
            Awaitility.await().atMost(Duration.ofSeconds(3)).until(() -> sent.size() == 1);
            assertThat(sent.get(0).type()).isEqualTo(ChatMessageType.ERROR);
            assertThat(sent.get(0).seq()).isEqualTo(-1);
            assertThat(sent.get(0).metadata()).containsEntry("code", "AI_PROVIDER_UNAVAILABLE");
            assertThat(sent.get(0).content()).doesNotContain("upstream secret body");
            verify(localQuery, never()).answer(any(), any(), any());
            verifyNoInteractions(localBreakdown);
            awaitIdle(localService, userId);
            sent.clear();

            // 2. AiPromptRejectedException -> ex.getCode(), no raw prompt leaked.
            when(localBreakdown.proposeVerifiedMember(userId, workspaceId, "Break down OAuth login into subtasks"))
                    .thenThrow(new AiPromptRejectedException("AI_PROMPT_TOO_LARGE", "raw prompt secret"));
            UUID conv2 = UUID.randomUUID();
            localService.handleChat(userId, new ChatMessageRequest(
                    conv2, workspaceId, "Break down OAuth login into subtasks"));
            Awaitility.await().atMost(Duration.ofSeconds(3)).until(() -> sent.size() == 1);
            assertThat(sent.get(0).type()).isEqualTo(ChatMessageType.ERROR);
            assertThat(sent.get(0).seq()).isEqualTo(-1);
            assertThat(sent.get(0).metadata()).containsEntry("code", "AI_PROMPT_TOO_LARGE");
            assertThat(sent.get(0).content()).doesNotContain("raw prompt secret");
            verify(localBreakdown, never()).propose(any(), any(), any());
            awaitIdle(localService, userId);
            sent.clear();

            // 3. Unexpected RuntimeException -> AI_CHAT_FAILED, fixed generic message.
            when(localQuery.answerVerifiedMember(userId, workspaceId, "Xin chào, còn bao nhiêu task?", null, null))
                    .thenThrow(new IllegalStateException("internal sql detail"));
            UUID conv3 = UUID.randomUUID();
            localService.handleChat(userId, new ChatMessageRequest(conv3, workspaceId, "Xin chào, còn bao nhiêu task?"));
            Awaitility.await().atMost(Duration.ofSeconds(3)).until(() -> sent.size() == 1);
            assertThat(sent.get(0).type()).isEqualTo(ChatMessageType.ERROR);
            assertThat(sent.get(0).seq()).isEqualTo(-1);
            assertThat(sent.get(0).metadata()).containsEntry("code", "AI_CHAT_FAILED");
            assertThat(sent.get(0).content()).isEqualTo("An error occurred while processing your message.");
            awaitIdle(localService, userId);
            sent.clear();

            // 4. Verified-member happy paths (Q&A and breakdown) call requireMember once and never unverified methods.
            UUID happyUser = UUID.randomUUID();
            when(localQuery.answerVerifiedMember(happyUser, workspaceId, "List my subtasks", null, null))
                    .thenReturn(new ProjectQueryAnswer("2 subtasks open.", 2, 2));
            UUID conv4 = UUID.randomUUID();
            localService.handleChat(happyUser, new ChatMessageRequest(conv4, workspaceId, "List my subtasks"));
            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> sent.stream().anyMatch(f -> f.type() == ChatMessageType.END));
            verify(localMembership).requireMember(happyUser, workspaceId);
            verify(localQuery).answerVerifiedMember(happyUser, workspaceId, "List my subtasks", null, null);
            verify(localBreakdown, never()).proposeVerifiedMember(happyUser, workspaceId, "List my subtasks");
            sent.clear();

            UUID breakdownUser = UUID.randomUUID();
            when(localBreakdown.proposeVerifiedMember(breakdownUser, workspaceId, "Split checkout into 3 subtasks"))
                    .thenReturn(new TaskBreakdownProposal(List.of(
                            new ProposedTask("A", "Desc A", List.of("Step 1")),
                            new ProposedTask("B", "Desc B", List.of("Step 1")),
                            new ProposedTask("C", "Desc C", List.of("Step 1")))));
            UUID conv5 = UUID.randomUUID();
            localService.handleChat(breakdownUser, new ChatMessageRequest(
                    conv5, workspaceId, "Split checkout into 3 subtasks"));
            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> sent.stream().anyMatch(f -> f.type() == ChatMessageType.END));
            verify(localMembership).requireMember(breakdownUser, workspaceId);
            verify(localBreakdown).proposeVerifiedMember(breakdownUser, workspaceId, "Split checkout into 3 subtasks");
            assertThat(sent.get(0).content()).isEqualTo(ChatStreamService.PROPOSAL_INTRO_EN);
            sent.clear();

            // 5. Membership check failure fails closed without invoking downstream services.
            UUID blockedUser = UUID.randomUUID();
            doThrow(AiApiException.membershipCheckUnavailable())
                    .when(localMembership).requireMember(blockedUser, workspaceId);
            UUID conv6 = UUID.randomUUID();
            localService.handleChat(blockedUser, new ChatMessageRequest(conv6, workspaceId, "Hello"));
            Awaitility.await().atMost(Duration.ofSeconds(3)).until(() -> sent.size() == 1);
            assertThat(sent.get(0).type()).isEqualTo(ChatMessageType.ERROR);
            assertThat(sent.get(0).metadata()).containsEntry("code", "MEMBERSHIP_CHECK_UNAVAILABLE");
            verify(localQuery, never()).answerVerifiedMember(blockedUser, workspaceId, "Hello", null, null);
            verify(localBreakdown, never()).proposeVerifiedMember(blockedUser, workspaceId, "Hello");
            awaitIdle(localService, blockedUser);
            sent.clear();

            // 6. Cancelled stream emitting RuntimeException sends no ERROR frame.
            UUID cancelUser = UUID.randomUUID();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(localQuery.answerVerifiedMember(cancelUser, workspaceId, "Count open subtasks", null, null)).thenAnswer(inv -> {
                entered.countDown();
                try {
                    release.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    // Expected on cancel; throw to confirm suppressed ERROR emission.
                }
                throw new IllegalStateException("internal abort detail");
            });
            UUID conv7 = UUID.randomUUID();
            localService.handleChat(cancelUser, new ChatMessageRequest(conv7, workspaceId, "Count open subtasks"));
            Awaitility.await().atMost(Duration.ofSeconds(3)).until(() -> entered.getCount() == 0);
            localService.cancel(cancelUser, conv7);
            release.countDown();
            Awaitility.await().atMost(Duration.ofSeconds(3))
                    .until(() -> localService.activeStreamCount(cancelUser) == 0);
            assertThat(sent).noneMatch(f -> f.type() == ChatMessageType.ERROR);
        } finally {
            localService.destroy();
        }
    }

    private static void awaitIdle(ChatStreamService service, UUID userId) {
        Awaitility.await().atMost(Duration.ofSeconds(3)).until(() -> service.activeStreamCount(userId) == 0);
    }

    private void awaitEnd(UUID userId, UUID conversationId) {
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> conversationFrames(userId, conversationId)
                .stream().anyMatch(f -> f.type() == ChatMessageType.END));
        awaitIdle(chatStreamService, userId);
    }

    private void awaitConversationMessage(UUID userId, UUID conversationId) {
        Awaitility.await().atMost(Duration.ofSeconds(3))
                .until(() -> !conversationFrames(userId, conversationId).isEmpty());
        awaitIdle(chatStreamService, userId);
    }

    private List<ChatMessageResponse> conversationFrames(UUID userId, UUID conversationId) {
        return userMessages(userId).stream()
                .map(CapturedMessage::payload)
                .filter(p -> p.conversationId().equals(conversationId))
                .toList();
    }

    private String reassembleOrderedChunks(List<ChatMessageResponse> frames) {
        assertThat(frames).isNotEmpty();
        ChatMessageResponse last = frames.get(frames.size() - 1);
        assertThat(last.type()).isEqualTo(ChatMessageType.END);
        List<ChatMessageResponse> chunks = frames.subList(0, frames.size() - 1);
        assertThat(last.seq()).isEqualTo(chunks.size());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).type()).isEqualTo(ChatMessageType.CHUNK);
            assertThat(chunks.get(i).seq()).isEqualTo(i);
            sb.append(chunks.get(i).content());
        }
        return sb.toString();
    }

    private double totalRateLimitedCount() {
        return meterRegistry.find("devflow.ai.rate_limited").counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }

    private List<CapturedMessage> userMessages(UUID userId) {
        return capturedMessages.stream()
                .filter(m -> m.destinationUser().equals(userId.toString()))
                .toList();
    }

    private void withStreamDelay(long delayMs, Runnable body) {
        long previous = aiProperties.getChat().getStreamDelayMs();
        aiProperties.getChat().setStreamDelayMs(delayMs);
        try {
            body.run();
        } finally {
            aiProperties.getChat().setStreamDelayMs(previous);
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Principal principal(UUID userId) {
        return userId::toString;
    }
}
