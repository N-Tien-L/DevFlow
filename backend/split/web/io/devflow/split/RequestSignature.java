package io.devflow.split;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import org.springframework.http.HttpHeaders;

/** Signs a call between two processes: who calls, what, until when, and every input that changes its effect. */
final class RequestSignature {
    static final String CALLER = "X-Split-Caller";
    static final String TIME = "X-Split-Ts";
    static final String SIGNATURE = "X-Split-Sig";
    static final String DEADLINE = "X-Split-Deadline";
    static final String CLIENT_ADDRESS = "X-Split-Client-Ip";
    /** Who an MCP request is for. Only the gateway states it, after Auth accepted the access token. */
    static final String ACTOR = "X-Split-Actor";
    static final String TOKEN_ID = "X-Split-Token-Id";
    static final String SCOPES = "X-Split-Scopes";
    static final int MAX_BODY_BYTES = 1 << 20;
    private static final int MAX_CLOCK_SKEW_SECONDS = 60;
    /** Room in KiB for all bodies held at once. Virtual threads put no other bound on them. */
    static final int BODY_ROOM_KIB = 48 * 1024;
    private static final Semaphore BODY_ROOM = new Semaphore(BODY_ROOM_KIB);
    private static final List<String> SIGNED_HEADERS = List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.COOKIE,
            HttpHeaders.CONTENT_TYPE, HttpHeaders.IF_MATCH, "Idempotency-Key", HttpHeaders.ORIGIN,
            "X-GitHub-Event", "X-GitHub-Delivery", "X-Hub-Signature-256", ACTOR, TOKEN_ID, SCOPES);
    private static final String BODY = RequestSignature.class.getName() + ".body";

    private RequestSignature() {
    }

    /** The raw path with its query. An empty query counts as none, because a client may drop its question mark. */
    static String target(String path, String query) {
        return query == null || query.isEmpty() ? path : path + "?" + query;
    }

    /**
     * Headers to add to the call. {@code target} comes from {@link #target}.
     *
     * @throws IllegalArgumentException when a signed header holds anything but visible ASCII
     */
    static Map<String, String> sign(byte[] key, String caller, String method, String target, Instant deadline,
            String clientAddress, Function<String, List<String>> headers, byte[] body) {
        String time = Long.toString(Instant.now().getEpochSecond());
        var signed = new LinkedHashMap<String, String>();
        signed.put(CALLER, caller);
        signed.put(TIME, time);
        if (deadline != null) {
            signed.put(DEADLINE, deadline.toString());
        }
        if (clientAddress != null) {
            signed.put(CLIENT_ADDRESS, clientAddress);
        }
        signed.put(SIGNATURE, SplitRuntimeEndpoints.hmac(key, text(caller, method, target, time,
                signed.get(DEADLINE), clientAddress, headers, body)));
        return signed;
    }

    static boolean verify(byte[] key, String expectedCaller, HttpServletRequest request) {
        byte[] body = (byte[]) request.getAttribute(BODY);
        if (body == null && (request.getContentLengthLong() > 0
                || request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null)) {
            return false; // Nothing buffered this body, so it cannot be checked.
        }
        return verify(key, expectedCaller, request.getMethod(),
                target(request.getRequestURI(), request.getQueryString()),
                name -> Collections.list(request.getHeaders(name)), body == null ? new byte[0] : body);
    }

    static boolean verify(byte[] key, String expectedCaller, String method, String target,
            Function<String, List<String>> headers, byte[] body) {
        String caller = single(headers, CALLER);
        String time = single(headers, TIME);
        String signature = single(headers, SIGNATURE);
        if (caller == null || !caller.equals(expectedCaller) || time == null || signature == null
                || headers.apply(DEADLINE).size() > 1 || headers.apply(CLIENT_ADDRESS).size() > 1) {
            return false;
        }
        try {
            if (Math.abs(Instant.now().getEpochSecond() - Long.parseLong(time)) > MAX_CLOCK_SKEW_SECONDS) {
                return false;
            }
        } catch (NumberFormatException malformed) {
            return false;
        }
        String expected;
        try {
            expected = SplitRuntimeEndpoints.hmac(key, text(caller, method, target, time,
                    single(headers, DEADLINE), single(headers, CLIENT_ADDRESS), headers, body));
        } catch (IllegalArgumentException unsupportedHeader) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                signature.getBytes(StandardCharsets.US_ASCII));
    }

    private static String text(String caller, String method, String target, String time, String deadline,
            String clientAddress, Function<String, List<String>> headers, byte[] body) {
        var input = sha256();
        for (String name : SIGNED_HEADERS) {
            var values = headers.apply(name);
            if (HttpHeaders.COOKIE.equals(name) && values.size() > 1) {
                values = List.of(String.join("; ", values)); // An HTTP client may join them the same way.
            }
            for (String value : values) {
                if (!value.chars().allMatch(c -> c == '\t' || c >= ' ' && c < 127)) {
                    throw new IllegalArgumentException("Unsupported character in " + name);
                }
                input.update((name + ":" + value.strip() + "\n").getBytes(StandardCharsets.US_ASCII));
            }
        }
        input.update((byte) '\n');
        input.update(body);
        return String.join("\n", caller, method, target, time, deadline == null ? "" : deadline,
                clientAddress == null ? "" : clientAddress,
                Base64.getUrlEncoder().withoutPadding().encodeToString(input.digest()));
    }

    /** A body in memory. Close it when the request ends. Any status but 200 refuses the request. */
    record Body(byte[] bytes, int status, String code, int room) implements AutoCloseable {
        private static Body refused(int status, String code) {
            return new Body(null, status, code, 0);
        }

        @Override
        public void close() {
            BODY_ROOM.release(room);
        }
    }

    static Body readBody(HttpServletRequest request) throws IOException {
        return readBody(request, MAX_BODY_BYTES);
    }

    static Body readBody(HttpServletRequest request, int limit) throws IOException {
        long declared = request.getContentLengthLong();
        boolean chunked = request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null;
        if (declared <= 0 && !chunked) {
            return new Body(new byte[0], 200, null, 0);
        }
        if ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod())) {
            return Body.refused(400, "BODY_NOT_ALLOWED");
        }
        if (declared > limit) {
            return Body.refused(413, "PAYLOAD_TOO_LARGE");
        }
        int room = (int) ((chunked ? limit : declared) / 1024) + 1;
        if (!BODY_ROOM.tryAcquire(room)) {
            return Body.refused(503, "SERVICE_BUSY");
        }
        boolean kept = false;
        try {
            byte[] bytes = request.getInputStream().readNBytes(limit + 1);
            if (bytes.length > limit) {
                return Body.refused(413, "PAYLOAD_TOO_LARGE");
            }
            kept = true;
            return new Body(bytes, 200, null, room);
        } finally {
            if (!kept) {
                BODY_ROOM.release(room);
            }
        }
    }

    /** Lets {@link #verify} check the body and the controller still read it. */
    static HttpServletRequest withBody(HttpServletRequest request, byte[] body) {
        request.setAttribute(BODY, body);
        return new HttpServletRequestWrapper(request) {
            @Override
            public ServletInputStream getInputStream() {
                var bytes = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override public int read() { return bytes.read(); }
                    @Override public int read(byte[] target, int offset, int length) {
                        return bytes.read(target, offset, length);
                    }
                    @Override public boolean isFinished() { return bytes.available() == 0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) {
                        throw new IllegalStateException("The body is already buffered");
                    }
                };
            }

            @Override
            public BufferedReader getReader() {
                return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
            }
        };
    }

    static String single(HttpServletRequest request, String name) {
        return single(header -> Collections.list(request.getHeaders(header)), name);
    }

    static String single(Function<String, List<String>> headers, String name) {
        var values = headers.apply(name);
        return values.size() == 1 ? values.getFirst() : null;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
