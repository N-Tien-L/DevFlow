package io.devflow.split;

import io.devflow.ai.api.ChatMessageRequest;
import io.devflow.ai.api.ChatMessageResponse;
import io.devflow.ai.api.ChatMessageType;
import io.devflow.ai.internal.ChatStreamService;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiCallBudget;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.MDC;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Answers one chat question for the gateway. The call stays open until the answer ends and carries only signs of life,
 * so a gateway that hangs up stops the answer and its provider call. The frames go through the realtime relay.
 */
@RestController
final class AiChatEndpoint {
    private static final Duration SIGN_OF_LIFE = Duration.ofMillis(200);

    private final ChatStreamService chat;
    private final AiOwnerReads reads;
    private final SplitRuntimeEndpoints endpoints;
    private final RealtimeRelay relay;
    /** At most the provider calls that one REST request may make. */
    private final Supplier<AiCallBudget> budget;
    private final boolean offline;

    AiChatEndpoint(ChatStreamService chat, AiOwnerReads reads, SplitRuntimeEndpoints endpoints, RealtimeRelay relay,
            Supplier<AiCallBudget> budget, boolean offline) {
        this.chat = chat;
        this.reads = reads;
        this.endpoints = endpoints;
        this.relay = relay;
        this.budget = budget;
        this.offline = offline;
    }

    /** The authentication filter has verified the gateway's signature and the session. */
    @PostMapping(SplitRuntimeEndpoints.AI_CHAT_PATH + "{streamId}")
    void answer(@PathVariable UUID streamId, @RequestBody ChatMessageRequest question, HttpServletRequest request,
            HttpServletResponse response) throws IOException, InterruptedException {
        var gateway = endpoints.verifyGateway(request, Instant.now().plus(SplitRuntimeEndpoints.CHAT_BUDGET));
        if (gateway.status() != 200) throw AiApiException.membershipCheckUnavailable();
        UUID user = AiOwnerReads.session(request).actorUserId();
        response.setContentType("text/plain");
        var signs = response.getOutputStream();
        signs.write('.');
        response.flushBuffer();

        var answer = chat.handleChat(user, question, new Outlet(streamId, user, request, gateway.expiresAt()));
        if (answer == null) return;
        boolean stopped = false;
        try {
            // The worker reads the request, so this thread stays until the worker is done.
            while (!answer.awaitEnd(SIGN_OF_LIFE)) {
                if (stopped) continue;
                stopped = !Instant.now().isBefore(gateway.expiresAt());
                try {
                    signs.write('.');
                    signs.flush();
                } catch (IOException hungUp) {
                    stopped = true;
                }
                if (stopped) answer.abort();
            }
        } finally {
            answer.abort();
        }
    }

    /** Otherwise a graceful shutdown would wait for answers whose frames can no longer be sent. */
    @EventListener
    void stop(ContextClosedEvent event) {
        // The management server has a child context, whose events arrive here too.
        if (event.getApplicationContext().getParent() == null) chat.destroy();
    }

    private final class Outlet implements ChatStreamService.ChatOutlet {
        private final UUID stream;
        private final UUID user;
        private final HttpServletRequest request;
        private final Instant deadline;
        private final RequestAttributes attributes = RequestContextHolder.currentRequestAttributes();
        private final String correlation = MDC.get("correlationId");
        private long sequence;

        private Outlet(UUID stream, UUID user, HttpServletRequest request, Instant deadline) {
            this.stream = stream;
            this.user = user;
            this.request = request;
            this.deadline = deadline;
        }

        @Override
        public void around(Runnable work) {
            RequestContextHolder.setRequestAttributes(attributes);
            if (correlation != null) MDC.put("correlationId", correlation);
            try (var calls = budget.get()) {
                work.run();
            } finally {
                MDC.remove("correlationId");
                RequestContextHolder.resetRequestAttributes();
            }
        }

        /**
         * Asks Auth about the session and the membership before every frame, as often as the monolith checks a session.
         * A refusal replaces the frame, and the answer ends with it.
         */
        @Override
        public boolean send(ChatMessageResponse frame) {
            if (!Instant.now().isBefore(deadline)) return false;
            ChatMessageResponse outgoing = frame;
            boolean open = true;
            // A question can fail before anybody asked about its workspace. That ERROR says nothing about it.
            if (frame.type() != ChatMessageType.ERROR || AiOwnerReads.authorized(request).isPresent()) {
                try {
                    reads.requireAccess(request);
                } catch (AiApiException refused) {
                    outgoing = ChatMessageResponse.error(frame.conversationId(), refused.code(), refused.getMessage());
                    open = false;
                }
            }
            if (offline && outgoing.type() == ChatMessageType.END) {
                outgoing = new ChatMessageResponse(frame.conversationId(), frame.seq(), frame.type(), frame.content(),
                        Map.of("offline", true));
            }
            try {
                return relay.send(stream, ++sequence, RealtimeTarget.CHAT, user, outgoing) && open;
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }
}
