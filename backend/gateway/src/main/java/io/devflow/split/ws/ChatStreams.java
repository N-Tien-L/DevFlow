package io.devflow.split.ws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.RealtimeTarget;
import io.devflow.split.SplitRuntimeEndpoints;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeAccess;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * The chat answers in progress. Each belongs to the socket that asked and holds one call to AI open. That call carries
 * only signs of life, so either side notices when the other one is gone. The frames come through the relay, numbered
 * from 1 within their stream. Whatever breaks a stream ends it with one ERROR frame, and nothing asks AI again.
 *
 * <p>The monitor guards the map and the streams. No method holds it while it calls a connection. A connection may call
 * {@link #claim} with its own monitor held.
 */
final class ChatStreams {
    /** As in the monolith. */
    static final int STREAMS_PER_USER = 2;
    static final int MAX_STREAMS = 32;
    /** AI sends a sign of life five times per second, after a session check of at most two seconds. */
    private static final long SILENCE_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final long LONGEST_NANOS = SplitRuntimeEndpoints.CHAT_BUDGET.toNanos();
    private static final Reason INTERRUPTED = new Reason("AI_CHAT_FAILED",
            "The answer was interrupted. Please ask again.");
    private static final Reason UNVERIFIED = new Reason("MEMBERSHIP_CHECK_UNAVAILABLE",
            "Workspace access could not be verified. Please try again later.");
    private static final Reason SIGNED_OUT = new Reason("AUTHENTICATION_REQUIRED", "A valid access token is required.");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private final Map<UUID, Stream> streams = new HashMap<>();
    private final StompSessions sessions;
    private final Counter interrupted;
    private boolean stopped;

    ChatStreams(StompSessions sessions, MeterRegistry meters) {
        this.sessions = sessions;
        interrupted = meters.counter("devflow.split.chat.interrupted");
        Gauge.builder("devflow.split.chat.streams", this, ChatStreams::size).register(meters);
    }

    private synchronized int size() {
        return streams.size();
    }

    /** Whether this question may cost calls to other services. If not, its reader has been told. */
    boolean admits(UUID user, String body) {
        UUID conversation = conversation(read(body));
        if (conversation == null) {
            sessions.refused(); // As in the monolith: without a conversation there is nothing to answer to.
            return false;
        }
        if (sessions.maySubscribe(user, System.nanoTime())) return true;
        refuse(user, conversation, error(conversation, "AI_RATE_LIMITED",
                "Too many AI requests. Please wait before trying again."));
        return false;
    }

    /** Whether the user has an answer in progress in this conversation. */
    synchronized boolean answers(UUID user, String body) {
        return !select(user, conversation(read(body))).isEmpty();
    }

    /** Auth did not say whether the session that asked is still valid. */
    void unverified(UUID user, String body) {
        UUID conversation = conversation(read(body));
        refuse(user, conversation, UNVERIFIED.in(conversation));
    }

    /** An answer in progress goes on, so its conversation gets no ERROR: that would look like the end of the answer. */
    private void refuse(UUID user, UUID conversation, String error) {
        sessions.refused();
        synchronized (this) {
            if (!select(user, conversation).isEmpty()) return;
        }
        sessions.say(RealtimeTarget.chat(user), error);
    }

    /** For an admitted question of a live session. {@code asker} must read the chat queue, because
     * the stream ends when it stops doing so. */
    void start(StompConnection asker, UUID user, String authorization, RealtimeAccess access, String body) {
        JsonNode question = read(body);
        UUID conversation = conversation(question);
        var target = RealtimeTarget.chat(user);
        var stream = new Stream(asker, target, conversation);
        String refusal = null;
        Runnable replaced = () -> {};
        synchronized (this) {
            if (stopped) return;
            // A new question in a conversation silently replaces the answer in progress.
            for (var previous : select(user, conversation)) {
                replaced = finish(previous, null);
            }
            if (select(other -> other.target.equals(target)).size() >= STREAMS_PER_USER) {
                refusal = error(conversation, "AI_CHAT_STREAMS_LIMIT", "You already have " + STREAMS_PER_USER
                        + " answers in progress. Wait for one to finish or stop it.");
            } else if (streams.size() >= MAX_STREAMS) {
                refusal = error(conversation, "AI_CHAT_BUSY", "The AI assistant is busy. Please try again in a moment.");
            } else {
                streams.put(stream.id, stream);
            }
        }
        replaced.run();
        if (refusal != null) {
            sessions.refused();
            sessions.say(target, refusal);
            return;
        }
        if (asker.select(target).isEmpty()) {
            // The reader left before the stream was known.
            end(stream, null);
            return;
        }

        var forwarded = JSON.createObjectNode();
        for (String field : List.of("conversationId", "workspaceId", "projectId", "message", "timeZone", "history",
                "contextTaskId")) {
            if (question.has(field)) forwarded.set(field, question.get(field));
        }
        var call = access.streamChat(authorization, stream.id, forwarded.toString().getBytes(StandardCharsets.UTF_8),
                () -> stream.heard = System.nanoTime());
        boolean ended;
        synchronized (this) {
            stream.call = call;
            ended = stream.ended;
        }
        if (ended) call.cancel(true);
        call.whenComplete((answer, failure) -> sessions.execute(() -> hungUp(stream, answer)));
    }

    /** Only the user's own stream. Nothing tells whether somebody else has one with this ID. */
    void cancel(UUID user, String body) {
        UUID conversation = conversation(read(body));
        List<Runnable> work;
        synchronized (this) {
            work = select(user, conversation).stream()
                    .map(stream -> finish(stream, frame(conversation, "END", "", null))).toList();
        }
        work.forEach(Runnable::run);
    }

    /** The socket closed or left the chat queue. */
    void readerLeft(StompConnection asker) {
        List<Stream> orphans;
        synchronized (this) {
            orphans = select(stream -> stream.asker == asker);
        }
        // Another tab of the user may show the same answer.
        orphans.forEach(stream -> interrupt(stream, INTERRUPTED));
    }

    /**
     * Takes one frame from AI and returns the relay status. Anything but 204 ends the stream at AI. The checks for order
     * are strict because a frame that is lost, late or repeated must not change the text of an answer.
     */
    int receive(UUID id, long sequence, UUID recipient, String message, Instant deadline) {
        JsonNode frame = read(message);
        Stream stream;
        boolean broken;
        synchronized (this) {
            stream = streams.get(id);
            if (stream == null || !stream.target.recipientUserId().equals(recipient)) return 410;
            if (sequence <= stream.sequence) return 409;
            if (stream.busy) return 503;
            broken = sequence != stream.sequence + 1 || !stream.conversation.equals(conversation(frame));
            if (!broken) {
                stream.sequence = sequence;
                stream.busy = true;
            }
        }
        if (broken) {
            interrupt(stream, INTERRUPTED);
            return 410;
        }
        String type = frame.path("type").asText();
        boolean last = "END".equals(type) || "ERROR".equals(type);
        boolean delivered = false;
        try {
            delivered = sessions.deliver(stream.target, List.of(message), deadline, () -> claim(stream, last));
        } finally {
            settle(stream, delivered, last);
        }
        synchronized (this) {
            return delivered && !stream.ended || stream.complete ? 204 : 410;
        }
    }

    /**
     * Whether a frame may still go out. The check of the reader takes time, and meanwhile the stream may have been
     * stopped or replaced. The page tells streams apart by their conversation only, so it would take an old END for the
     * end of the new answer. The caller holds the socket's monitor until the frame is queued, so a farewell or a frame of
     * the new answer comes after it. A last frame that one tab got goes to the others too, unless a new answer began.
     */
    private synchronized boolean claim(Stream stream, boolean last) {
        if (stream.ended) return stream.said && stream.farewell != null;
        stream.said |= last;
        return true;
    }

    private void settle(Stream stream, boolean delivered, boolean last) {
        Runnable farewell = () -> {};
        synchronized (this) {
            stream.busy = false;
            if (delivered && last && (stream.said || !stream.ended)) {
                stream.complete = true;
                // AI closes its call by itself now.
                stream.call = null;
                farewell = finish(stream, null);
            } else if (stream.ended) {
                // Another tab got the last frame, so finish() said nothing.
                String words = stream.said ? stream.farewell : null;
                if (words != null) farewell = () -> say(stream, words);
            } else if (!delivered) {
                stream.said = false;
                interrupted.increment();
                farewell = finish(stream, UNVERIFIED.in(stream.conversation));
            }
        }
        farewell.run();
    }

    /** The call to AI ended. After a complete answer the stream is already gone. */
    private void hungUp(Stream stream, HttpResponse<Void> answer) {
        interrupt(stream, switch (answer == null ? 0 : answer.statusCode()) {
            case 401 -> SIGNED_OUT;
            case 503 -> UNVERIFIED;
            default -> INTERRUPTED;
        });
    }

    void checkLiveness(long monotonic) {
        List<Stream> silent;
        synchronized (this) {
            silent = select(stream -> monotonic - stream.heard >= SILENCE_NANOS
                    || monotonic - stream.started >= LONGEST_NANOS);
        }
        silent.forEach(stream -> interrupt(stream, INTERRUPTED));
    }

    void close() {
        List<Runnable> work;
        synchronized (this) {
            stopped = true;
            work = select(stream -> true).stream().map(stream -> finish(stream, null)).toList();
        }
        work.forEach(Runnable::run);
    }

    private void interrupt(Stream stream, Reason reason) {
        if (end(stream, reason.in(stream.conversation))) interrupted.increment();
    }

    private boolean end(Stream stream, String farewell) {
        Runnable work;
        synchronized (this) {
            if (stream.ended) return false;
            work = finish(stream, farewell);
        }
        work.run();
        return true;
    }

    /** Call it with the monitor held for a stream that has not ended, and run the result without the monitor. */
    private Runnable finish(Stream stream, String farewell) {
        streams.remove(stream.id);
        stream.ended = true;
        stream.farewell = farewell;
        var call = stream.call;
        // The last frame of AI is the last word, even if it is still on its way to another tab.
        boolean speak = farewell != null && !stream.said;
        return () -> {
            if (call != null) call.cancel(true);
            if (speak) say(stream, farewell);
        };
    }

    /** Not to a tab that has a new answer in the conversation by now: the page would take this for its end. */
    private void say(Stream stream, String farewell) {
        sessions.say(stream.target, farewell, () -> {
            synchronized (this) {
                return select(stream.target.recipientUserId(), stream.conversation).isEmpty();
            }
        });
    }

    private List<Stream> select(Predicate<Stream> wanted) {
        return streams.values().stream().filter(wanted).toList();
    }

    private List<Stream> select(UUID user, UUID conversation) {
        var target = RealtimeTarget.chat(user);
        return select(stream -> stream.target.equals(target) && stream.conversation.equals(conversation));
    }

    private static JsonNode read(String json) {
        try {
            return JSON.readTree(json);
        } catch (JsonProcessingException malformed) {
            return null;
        }
    }

    private static UUID conversation(JsonNode message) {
        return message == null ? null : RealtimeTarget.exactUuid(message.path("conversationId").textValue());
    }

    private static String error(UUID conversation, String code, String content) {
        return frame(conversation, "ERROR", content, code);
    }

    /** The shape of the monolith's ChatMessageResponse. -1 marks an ERROR and the END of a cancelled answer. */
    private static String frame(UUID conversation, String type, String content, String code) {
        var frame = JSON.createObjectNode().put("conversationId", conversation.toString()).put("seq", -1)
                .put("type", type).put("content", content);
        if (code == null) frame.putNull("metadata");
        else frame.putObject("metadata").put("code", code);
        return frame.toString();
    }

    private record Reason(String code, String content) {
        String in(UUID conversation) {
            return error(conversation, code, content);
        }
    }

    private static final class Stream {
        /** Made here and known only to AI, so a late frame of an earlier answer never fits a newer one. */
        private final UUID id = UUID.randomUUID();
        private final StompConnection asker;
        private final RealtimeTarget target;
        private final UUID conversation;
        private final long started = System.nanoTime();
        private volatile long heard = started;
        private CompletableFuture<HttpResponse<Void>> call;
        private long sequence;
        private boolean busy;
        private boolean ended;
        private boolean complete;
        /** The last frame of AI has reached a socket's queue. */
        private boolean said;
        private String farewell;

        private Stream(StompConnection asker, RealtimeTarget target, UUID conversation) {
            this.asker = asker;
            this.target = target;
            this.conversation = conversation;
        }
    }
}
