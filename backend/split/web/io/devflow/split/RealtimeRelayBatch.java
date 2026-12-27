package io.devflow.split;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/** Wire envelope. Message contents are supplied by the destination owner. */
record RealtimeRelayBatch(UUID producerId, long sequence, RealtimeTarget target, List<String> messages) {
    static final String PATH = "/relay";
    static final String CONTENT_TYPE = "application/json";
    static final int MAX_BYTES = 64 * 1024;
    static final int MAX_MESSAGES = 64;
    static final long SIGNATURE_SECONDS = 5;

    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).build())
            .build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    /** The signed deadline, or null when the call is not fresh. Every relay call has the same short validity. */
    static Instant deadline(Function<String, List<String>> headers) {
        String expiry = RequestSignature.single(headers, RequestSignature.DEADLINE);
        String timestamp = RequestSignature.single(headers, RequestSignature.TIME);
        if (expiry == null || timestamp == null) return null;
        Instant now = Instant.now();
        try {
            Instant until = Instant.parse(expiry);
            long signedAt = Long.parseLong(timestamp);
            long second = now.getEpochSecond();
            return signedAt >= second - SIGNATURE_SECONDS && signedAt <= second + SIGNATURE_SECONDS
                    && until.isAfter(now) && !until.isAfter(now.plusSeconds(SIGNATURE_SECONDS))
                    && until.isBefore(Instant.ofEpochSecond(signedAt + SIGNATURE_SECONDS + 1)) ? until : null;
        } catch (java.time.DateTimeException | NumberFormatException invalid) {
            return null;
        }
    }

    static RealtimeRelayBatch decode(byte[] body) throws IOException {
        var message = JSON.readTree(body);
        if (message == null || !message.isObject() || message.size() != (message.has("recipientUserId") ? 5 : 4)) {
            return null;
        }
        UUID recipient = RealtimeTarget.exactUuid(message.path("recipientUserId").textValue());
        if (recipient == null && message.has("recipientUserId")) return null;
        UUID producer = RealtimeTarget.exactUuid(message.path("producerId").textValue());
        var sequence = message.path("sequence");
        var payload = message.path("messages");
        var target = RealtimeTarget.parse(message.path("destination").textValue(), recipient);
        if (target == null || producer == null || !sequence.isIntegralNumber() || !sequence.canConvertToLong()
                || sequence.longValue() < 1 || !payload.isArray() || payload.isEmpty() || payload.size() > MAX_MESSAGES) {
            return null;
        }
        var messages = new ArrayList<String>(payload.size());
        for (var item : payload) {
            if (item.isNull()) return null;
            messages.add(JSON.writeValueAsString(item));
        }
        return new RealtimeRelayBatch(producer, sequence.longValue(), target, List.copyOf(messages));
    }

    static byte[] encode(UUID producer, long sequence, RealtimeTarget target, Object payload) throws IOException {
        var body = JSON.createObjectNode().put("producerId", producer.toString()).put("sequence", sequence)
                .put("destination", target.destination());
        if (target.recipientUserId() != null) body.put("recipientUserId", target.recipientUserId().toString());
        body.putArray("messages").addPOJO(payload);
        // Enforce the bound while serializing so large business payloads cannot inflate the worker's buffers.
        var output = new ByteArrayOutputStream(1024) {
            @Override
            public synchronized void write(int b) {
                if (size() == MAX_BYTES) throw new IllegalArgumentException("Relay message too large");
                super.write(b);
            }

            @Override
            public synchronized void write(byte[] bytes, int start, int length) {
                if (length > MAX_BYTES - size()) throw new IllegalArgumentException("Relay message too large");
                super.write(bytes, start, length);
            }
        };
        JSON.writeValue(output, body);
        return output.toByteArray();
    }
}
