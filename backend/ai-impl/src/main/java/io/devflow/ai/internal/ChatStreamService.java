package io.devflow.ai.internal;

import io.devflow.ai.api.ChatMessageRequest;
import io.devflow.ai.api.ChatMessageResponse;
import io.devflow.ai.api.ProjectQueryAnswer;
import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.internal.ChatIntentClassifier.ChatIntent;
import io.devflow.ai.internal.assistant.AssistantService;
import io.devflow.ai.internal.breakdown.TaskBreakdownService;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.qa.ProjectQueryService;
import io.devflow.ai.internal.qa.ReaderTime;
import io.devflow.ai.internal.security.LanguageDetector;
import io.devflow.ai.internal.security.LanguageDetector.Language;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

/**
 * Per-user streaming chat sessions over STOMP (T-034).
 *
 * <p>Checks workspace membership once before routing a message via {@link ChatIntentClassifier} to a
 * localized standalone greeting (no LLM call, exempt from the AI rate limit), {@link TaskBreakdownService}
 * (task proposal intents), or {@link ProjectQueryService} (grounded project Q&amp;A); both downstream
 * services apply the per-user AI rate limit. Every frame goes only to the caller's own
 * {@code /user/queue/chat}. The split AI service has no broker, so it passes a {@link ChatOutlet} for every answer.
 *
 * <p>The answer is produced and validated in full (T-033 output checks) before it is split into chunks, so
 * no unvalidated model text reaches the client.
 *
 * <p>Streams are owned by {@code (userId, conversationId)}: a user can cancel or replace only their own
 * streams. A user runs at most {@code devflow.ai.chat.max-streams-per-user} streams at once and the instance
 * at most {@code devflow.ai.chat.max-concurrent-streams} (bounded worker pool without a queue).
 */
@Service
public class ChatStreamService implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamService.class);
    private static final String CHAT_DESTINATION = "/queue/chat";
    private static final int DEFAULT_CHUNK_SIZE = 25;
    private static final String ERROR_PROVIDER_UNAVAILABLE =
            "The AI assistant is temporarily unavailable. Please try again later.";
    static final String PROPOSAL_INTRO_EN = "Here are the suggested subtasks:";
    static final String PROPOSAL_INTRO_VI = "Dưới đây là gợi ý các task cần làm:";
    static final String GREETING_EN = "Hello! I'm DevFlow's AI assistant. "
            + "You can ask about your project's tasks and progress, "
            + "or ask me to break a requirement down into subtasks.";
    static final String GREETING_VI = "Xin chào! Tôi là trợ lý AI của DevFlow. "
            + "Tôi có thể giúp bạn giải đáp thắc mắc về tiến độ dự án, các task trên board, "
            + "hoặc hỗ trợ gợi ý chia nhỏ task. Bạn cần hỗ trợ gì hôm nay?";

    /** Takes the frames of one answer to its reader. */
    public interface ChatOutlet {

        /** Returns false when the answer must stop. Nothing is sent after that. */
        boolean send(ChatMessageResponse frame);

        /** Runs the work of the answer on its worker thread. */
        default void around(Runnable work) {
            work.run();
        }
    }

    /** An answer in progress, for a caller that has to notice when nobody waits for it any more. */
    public interface RunningAnswer {

        /** True as soon as the worker is done with the answer, also after an abort. */
        boolean awaitEnd(Duration timeout) throws InterruptedException;

        /** Stops the answer and its provider call without another frame. */
        void abort();
    }

    private final SimpMessagingTemplate messagingTemplate;
    private final WorkspaceMembershipChecker membershipChecker;
    private final TaskBreakdownService taskBreakdownService;
    private final ProjectQueryService projectQueryService;
    private final AiProperties properties;
    private final AssistantService assistant;
    private final ThreadPoolExecutor executor;
    private final ConcurrentHashMap<StreamKey, ActiveStream> activeStreams = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Integer> streamsPerUser = new ConcurrentHashMap<>();

    /** Without a broker: every question must bring its own outlet. */
    ChatStreamService(WorkspaceMembershipChecker membershipChecker, TaskBreakdownService taskBreakdownService,
            ProjectQueryService projectQueryService, AiProperties properties) {
        this(membershipChecker, taskBreakdownService, projectQueryService, properties, (AssistantService) null);
    }

    ChatStreamService(WorkspaceMembershipChecker membershipChecker, TaskBreakdownService taskBreakdownService,
            ProjectQueryService projectQueryService, AiProperties properties, AssistantService assistant) {
        this(null, membershipChecker, taskBreakdownService, projectQueryService, properties, assistant);
    }

    public ChatStreamService(
            SimpMessagingTemplate messagingTemplate,
            WorkspaceMembershipChecker membershipChecker,
            TaskBreakdownService taskBreakdownService,
            ProjectQueryService projectQueryService,
            AiProperties properties) {
        this(messagingTemplate, membershipChecker, taskBreakdownService, projectQueryService, properties, null);
    }

    @Autowired
    public ChatStreamService(
            SimpMessagingTemplate messagingTemplate,
            WorkspaceMembershipChecker membershipChecker,
            TaskBreakdownService taskBreakdownService,
            ProjectQueryService projectQueryService,
            AiProperties properties,
            AssistantService assistant) {
        this.assistant = assistant;
        this.messagingTemplate = messagingTemplate;
        this.membershipChecker = membershipChecker;
        this.taskBreakdownService = taskBreakdownService;
        this.projectQueryService = projectQueryService;
        this.properties = properties;
        AtomicInteger threadIds = new AtomicInteger();
        // No queue: a stream either starts on a worker right away or is refused; it never waits unbounded.
        this.executor = new ThreadPoolExecutor(0, properties.getChat().getMaxConcurrentStreams(),
                60, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
                    Thread thread = new Thread(runnable, "ai-chat-" + threadIds.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
    }

    /**
     * Validates the message and starts streaming its answer on a worker thread.
     */
    public void handleChat(UUID userId, ChatMessageRequest request) {
        handleChat(userId, request, frame -> {
            messagingTemplate.convertAndSendToUser(userId.toString(), CHAT_DESTINATION, frame);
            return true;
        });
    }

    /**
     * Same as {@link #handleChat(UUID, ChatMessageRequest)}, with the frames going to {@code outlet}.
     *
     * @return the answer in progress, or {@code null} when the message was refused
     */
    public RunningAnswer handleChat(UUID userId, ChatMessageRequest request, ChatOutlet outlet) {
        if (userId == null) {
            log.warn("Unauthenticated chat message received");
            return null;
        }
        if (request == null || request.conversationId() == null) {
            log.warn("Invalid chat request received from user={}", userId);
            return null;
        }

        UUID conversationId = request.conversationId();
        UUID workspaceId = request.targetWorkspaceId();

        if (workspaceId == null) {
            sendError(outlet, conversationId, "WORKSPACE_REQUIRED", "workspaceId is required.");
            return null;
        }

        String rawMessage = request.message();
        if (rawMessage == null || rawMessage.isBlank()) {
            sendError(outlet, conversationId, "AI_MESSAGE_REQUIRED", "Message is required.");
            return null;
        }

        if (rawMessage.length() > ChatMessageRequest.MAX_MESSAGE_LENGTH) {
            sendError(outlet, conversationId, "AI_MESSAGE_TOO_LONG", "Message must not exceed "
                    + ChatMessageRequest.MAX_MESSAGE_LENGTH + " characters.");
            return null;
        }

        try {
            ReaderTime.zone(request.timeZone(), properties.getDefaultTimeZone());
        } catch (AiApiException invalid) {
            sendError(outlet, conversationId, invalid.code(), invalid.getMessage());
            return null;
        }

        StreamKey key = new StreamKey(userId, conversationId);
        // A new message in the same conversation silently replaces the caller's own running stream.
        ActiveStream previous = activeStreams.remove(key);
        if (previous != null) {
            previous.abort();
        }

        if (!tryAcquire(userId)) {
            log.info("Chat stream refused: per-user limit reached user={}", userId);
            sendError(outlet, conversationId, "AI_CHAT_STREAMS_LIMIT", "You already have "
                    + properties.getChat().getMaxStreamsPerUser()
                    + " answers in progress. Wait for one to finish or stop it.");
            return null;
        }

        String message = rawMessage.strip();
        AtomicReference<ActiveStream> self = new AtomicReference<>();
        ActiveStream stream = new ActiveStream(key, outlet,
                () -> outlet.around(() -> processMessage(self.get(), workspaceId, message, request)));
        self.set(stream);
        ActiveStream displaced = activeStreams.put(key, stream);
        if (displaced != null) {
            // Two frames for the same conversation raced past the removal above: keep only the newest.
            displaced.abort();
        }
        try {
            executor.execute(stream);
            return stream;
        } catch (RejectedExecutionException busy) {
            stream.abort();
            log.warn("Chat stream refused: worker pool saturated user={}", userId);
            sendError(outlet, conversationId, "AI_CHAT_BUSY",
                    "The AI assistant is busy. Please try again in a moment.");
            return null;
        }
    }

    /**
     * Cancels the caller's own stream for {@code conversationId}; other users' streams are never touched.
     */
    public void cancel(UUID userId, UUID conversationId) {
        if (userId == null || conversationId == null) {
            return;
        }
        ActiveStream stream = activeStreams.remove(new StreamKey(userId, conversationId));
        if (stream != null) {
            stream.abort();
            log.info("Cancelled chat stream conversationId={} user={}", conversationId, userId);
            stream.outlet.send(ChatMessageResponse.end(conversationId, -1));
        }
    }

    /** Streams currently holding one of the user's slots; for tests and diagnostics. */
    int activeStreamCount(UUID userId) {
        return streamsPerUser.getOrDefault(userId, 0);
    }

    private void processMessage(ActiveStream stream, UUID workspaceId, String message, ChatMessageRequest request) {
        UUID userId = stream.key.userId();
        UUID conversationId = stream.key.conversationId();
        try {
            // 1. Membership first (IDOR guard), checked once here; downstream services accept verified members.
            membershipChecker.requireMember(userId, workspaceId);

            // 2. Classify intent and detect language (never log raw user messages).
            ChatIntent intent = ChatIntentClassifier.classify(message);
            Language language = LanguageDetector.detect(message);

            UUID taskId = request.contextTaskId();
            if (taskId != null) {
                if (assistant == null) {
                    throw AiApiException.forbidden();
                }
                assistant.requireTaskOf(workspaceId, taskId);
                // A conversation about a task asks about that task; breakdown and project answers do not apply.
                if (intent != ChatIntent.GREETING) {
                    streamChunks(stream, assistant.discuss(userId, workspaceId, taskId, message,
                            language == Language.VI ? "vi" : "en", request.history(), request.timeZone()));
                    return;
                }
            }

            switch (intent) {
                case GREETING -> {
                    // No LLM call: exempt from AiRateLimiter (membership & stream-concurrency guards still apply).
                    streamChunks(stream, language == Language.VI ? GREETING_VI : GREETING_EN);
                }
                case TASK_BREAKDOWN -> {
                    TaskBreakdownProposal proposal =
                            taskBreakdownService.proposeVerifiedMember(userId, workspaceId, message);
                    String intro = language == Language.VI ? PROPOSAL_INTRO_VI : PROPOSAL_INTRO_EN;
                    Map<String, Object> metadata = Map.of("proposals", proposal.subtasks());
                    stream.emit(ChatMessageResponse.proposal(conversationId, 0, intro, metadata));
                    stream.emit(ChatMessageResponse.end(conversationId, 1));
                }
                case PROJECT_QA -> {
                    ProjectQueryAnswer answer =
                            projectQueryService.answerVerifiedMember(userId, workspaceId, message,
                                    request.timeZone(), request.history());
                    streamChunks(stream, answer.answer());
                }
            }
        } catch (AiApiException apiEx) {
            log.warn("AI API error during chat user={} conversationId={} status={} code={}",
                    userId, conversationId, apiEx.status(), apiEx.code());
            stream.emit(ChatMessageResponse.error(conversationId, apiEx.code(), apiEx.getMessage()));
        } catch (AiProviderUnavailableException unavailable) {
            if (stream.isCancelled()) {
                log.debug("Chat stream ended after cancel conversationId={}", conversationId);
                return;
            }
            log.warn("AI provider unavailable during chat user={} conversationId={} exceptionType={}",
                    userId, conversationId, unavailable.getClass().getSimpleName());
            stream.emit(ChatMessageResponse.error(
                    conversationId, "AI_PROVIDER_UNAVAILABLE", ERROR_PROVIDER_UNAVAILABLE));
        } catch (AiPromptRejectedException rejected) {
            if (stream.isCancelled()) {
                log.debug("Chat stream ended after cancel conversationId={}", conversationId);
                return;
            }
            String code = (rejected.getCode() == null || rejected.getCode().isBlank())
                    ? "AI_PROMPT_REJECTED"
                    : rejected.getCode();
            log.warn("AI prompt rejected during chat user={} conversationId={} code={} exceptionType={}",
                    userId, conversationId, code, rejected.getClass().getSimpleName());
            stream.emit(ChatMessageResponse.error(conversationId, code, safePromptRejectedMessage(code)));
        } catch (RuntimeException ex) {
            if (stream.isCancelled()) {
                log.debug("Chat stream ended after cancel conversationId={}", conversationId);
                return;
            }
            log.error("Unexpected error in chat stream user={} conversationId={} exceptionType={}",
                    userId, conversationId, ex.getClass().getSimpleName());
            stream.emit(ChatMessageResponse.error(conversationId, "AI_CHAT_FAILED",
                    "An error occurred while processing your message."));
        }
    }

    private void streamChunks(ActiveStream stream, String fullText) {
        UUID conversationId = stream.key.conversationId();
        List<String> chunks = splitIntoChunks(fullText, DEFAULT_CHUNK_SIZE);
        long delay = properties.getChat().getStreamDelayMs();
        for (int seq = 0; seq < chunks.size(); seq++) {
            if (!stream.emit(ChatMessageResponse.chunk(conversationId, seq, chunks.get(seq)))) {
                log.debug("Stream aborted conversationId={}", conversationId);
                return;
            }
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        stream.emit(ChatMessageResponse.end(conversationId, chunks.size()));
    }

    static List<String> splitIntoChunks(String text, int targetSize) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        List<String> chunks = new ArrayList<>();
        String[] words = text.split("(?<=\\s)");
        StringBuilder current = new StringBuilder();
        for (String word : words) {
            if (current.length() + word.length() > targetSize && current.length() > 0) {
                chunks.add(current.toString());
                current.setLength(0);
            }
            current.append(word);
        }
        if (current.length() > 0) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    private static String safePromptRejectedMessage(String code) {
        return switch (code) {
            case "AI_PROMPT_EMPTY" -> "The request for the AI assistant is empty.";
            case "AI_PROMPT_TOO_LARGE" -> "The request is too large for the AI assistant.";
            default -> "The request could not be processed by the AI assistant.";
        };
    }

    private boolean tryAcquire(UUID userId) {
        int limit = properties.getChat().getMaxStreamsPerUser();
        boolean[] acquired = {false};
        streamsPerUser.compute(userId, (id, count) -> {
            int current = count == null ? 0 : count;
            if (current >= limit) {
                return count;
            }
            acquired[0] = true;
            return current + 1;
        });
        return acquired[0];
    }

    private void release(UUID userId) {
        streamsPerUser.computeIfPresent(userId, (id, count) -> count <= 1 ? null : count - 1);
    }

    private static void sendError(ChatOutlet outlet, UUID conversationId, String code, String errorMessage) {
        outlet.send(ChatMessageResponse.error(conversationId, code, errorMessage));
    }

    @Override
    public void destroy() {
        activeStreams.values().forEach(ActiveStream::abort);
        activeStreams.clear();
        executor.shutdownNow();
    }

    private record StreamKey(UUID userId, UUID conversationId) {
    }

    /**
     * One running answer. {@link #done()} runs exactly once however the stream ends (completed, failed,
     * aborted while running, or aborted before it started), so the user's slot and the registry entry are
     * always released.
     */
    private final class ActiveStream extends FutureTask<Void> implements RunningAnswer {

        private final StreamKey key;
        private final ChatOutlet outlet;
        private final CountDownLatch ended = new CountDownLatch(1);
        private boolean aborted;

        private ActiveStream(StreamKey key, ChatOutlet outlet, Runnable work) {
            super(work, null);
            this.key = key;
            this.outlet = outlet;
        }

        @Override
        public void run() {
            try {
                super.run();
            } finally {
                ended.countDown();
            }
        }

        @Override
        public boolean awaitEnd(Duration timeout) throws InterruptedException {
            return ended.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
        }

        /** Sends the frame unless the stream was aborted; an aborted stream never emits again. */
        synchronized boolean emit(ChatMessageResponse response) {
            aborted = aborted || !outlet.send(response);
            return !aborted;
        }

        /** Stops emitting (waiting for an in-flight frame), then interrupts the worker. */
        @Override
        public void abort() {
            synchronized (this) {
                aborted = true;
            }
            cancel(true);
        }

        @Override
        protected void done() {
            activeStreams.remove(key, this);
            release(key.userId());
        }
    }
}
