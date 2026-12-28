package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.ChatMessageRequest;
import io.devflow.ai.api.ChatMessageResponse;
import io.devflow.ai.api.ChatMessageType;
import io.devflow.ai.internal.breakdown.TaskBreakdownService;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.qa.ProjectQueryService;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The chat service without a broker, as the split AI owner uses it. */
class ChatStreamOutletTest {
    private static final Duration SOON = Duration.ofSeconds(5);

    private final WorkspaceMembershipChecker membership = mock(WorkspaceMembershipChecker.class);
    private final TaskBreakdownService breakdown = mock(TaskBreakdownService.class);
    private final AiProperties properties = new AiProperties();
    private final UUID user = UUID.randomUUID();
    private final UUID conversation = UUID.randomUUID();
    private ChatStreamService chat;

    /** Takes {@code room} frames and refuses the rest. */
    private static final class Outlet implements ChatStreamService.ChatOutlet {
        private final List<ChatMessageResponse> frames = new CopyOnWriteArrayList<>();
        private final AtomicInteger wrapped = new AtomicInteger();
        private final int room;

        private Outlet(int room) {
            this.room = room;
        }

        @Override
        public void around(Runnable work) {
            wrapped.incrementAndGet();
            work.run();
        }

        @Override
        public boolean send(ChatMessageResponse frame) {
            frames.add(frame);
            return frames.size() <= room;
        }
    }

    @BeforeEach
    void start() {
        properties.getChat().setStreamDelayMs(0);
        chat = new ChatStreamService(membership, breakdown, mock(ProjectQueryService.class), properties);
    }

    @AfterEach
    void stop() {
        chat.destroy();
    }

    @Test
    void anAnswerGoesToItsOutletAndReportsItsEnd() throws Exception {
        var outlet = new Outlet(100);

        var answer = chat.handleChat(user, question("hello"), outlet);

        assertThat(answer.awaitEnd(SOON)).isTrue();
        assertThat(outlet.wrapped).hasValue(1);
        assertThat(outlet.frames.getLast().type()).isEqualTo(ChatMessageType.END);
        assertThat(outlet.frames).hasSizeGreaterThan(2);
        for (int i = 0; i < outlet.frames.size(); i++) assertThat(outlet.frames.get(i).seq()).isEqualTo(i);
        assertThat(chat.activeStreamCount(user)).isZero();
    }

    @Test
    void aRefusedFrameIsTheLastOne() throws Exception {
        var outlet = new Outlet(1);

        assertThat(chat.handleChat(user, question("hello"), outlet).awaitEnd(SOON)).isTrue();

        assertThat(outlet.frames).hasSize(2);
        assertThat(chat.activeStreamCount(user)).isZero();
    }

    @Test
    void aRefusedQuestionHasNoAnswerInProgress() throws Exception {
        var blank = new Outlet(100);
        assertThat(chat.handleChat(user, question(" "), blank)).isNull();
        assertThat(blank.frames).singleElement().satisfies(frame ->
                assertThat(frame.type()).isEqualTo(ChatMessageType.ERROR));

        doThrow(AiApiException.forbidden()).when(membership).requireMember(any(), any());
        var foreign = new Outlet(100);
        assertThat(chat.handleChat(user, question("hello"), foreign).awaitEnd(SOON)).isTrue();
        assertThat(foreign.frames).singleElement().satisfies(frame ->
                assertThat(frame.metadata()).containsEntry("code", "WORKSPACE_ACCESS_DENIED"));
    }

    @Test
    void anAbortInterruptsTheCallAndSendsNothingMore() throws Exception {
        var calling = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        when(breakdown.proposeVerifiedMember(any(), any(), any())).thenAnswer(call -> {
            calling.countDown();
            try {
                TimeUnit.SECONDS.sleep(30);
            } catch (InterruptedException stopped) {
                interrupted.set(true);
            }
            throw new IllegalStateException("stopped");
        });
        var outlet = new Outlet(100);
        var answer = chat.handleChat(user, question("chia task cho module báo cáo"), outlet);
        assertThat(calling.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(answer.awaitEnd(Duration.ofMillis(50))).isFalse();

        answer.abort();

        assertThat(answer.awaitEnd(SOON)).isTrue();
        assertThat(interrupted).isTrue();
        assertThat(outlet.frames).isEmpty();
        assertThat(chat.activeStreamCount(user)).isZero();
    }

    private ChatMessageRequest question(String message) {
        return new ChatMessageRequest(conversation, UUID.randomUUID(), null, message);
    }
}
