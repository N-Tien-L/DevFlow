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
import java.util.function.Function;
import org.springframework.http.HttpHeaders;

/** Signs a call between two processes: who calls, what, until when, and every input that changes its effect. */
final class RequestSignature {
    static final String CALLER = "X-Split-Caller";
    static final String TIME = "X-Split-Ts";
    static final String SIGNATURE = "X-Split-Sig";
    static final String DEADLINE = "X-Split-Deadline";
    static final String CLIENT_ADDRESS = "X-Split-Client-Ip";
    static final int MAX_BODY_BYTES = 1 << 20;
    private static final int MAX_CLOCK_SKEW_SECONDS = 60;
    private static final List<String> SIGNED_HEADERS = List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.COOKIE,
            HttpHeaders.CONTENT_TYPE, HttpHeaders.IF_MATCH, "Idempotency-Key", HttpHeaders.ORIGIN);
    private static final String BODY = RequestSignature.class.getName() + ".body";

    private RequestSignature() {
    }

    /** Headers to add to the call. {@code target} is the raw path with its query. */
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
        String caller = single(request, CALLER);
        String time = single(request, TIME);
        String signature = single(request, SIGNATURE);
        if (caller == null || !caller.equals(expectedCaller) || time == null || signature == null
                || repeated(request, DEADLINE) || repeated(request, CLIENT_ADDRESS)) {
            return false;
        }
        byte[] body = (byte[]) request.getAttribute(BODY);
        if (body == null && (request.getContentLengthLong() > 0
                || request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null)) {
            return false; // Nothing buffered this body, so it cannot be checked.
        }
        try {
            if (Math.abs(Instant.now().getEpochSecond() - Long.parseLong(time)) > MAX_CLOCK_SKEW_SECONDS) {
                return false;
            }
        } catch (NumberFormatException malformed) {
            return false;
        }
        String query = request.getQueryString();
        String expected = SplitRuntimeEndpoints.hmac(key, text(caller, request.getMethod(),
                request.getRequestURI() + (query == null ? "" : "?" + query), time, single(request, DEADLINE),
                single(request, CLIENT_ADDRESS), name -> Collections.list(request.getHeaders(name)),
                body == null ? new byte[0] : body));
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                signature.getBytes(StandardCharsets.US_ASCII));
    }

    private static String text(String caller, String method, String target, String time, String deadline,
            String clientAddress, Function<String, List<String>> headers, byte[] body) {
        var input = sha256();
        for (String name : SIGNED_HEADERS) {
            for (String value : headers.apply(name)) {
                // The HTTP client sends ASCII, so both sides must hash what survives that encoding.
                input.update((name + ":" + value.strip() + "\n").getBytes(StandardCharsets.US_ASCII));
            }
        }
        input.update((byte) '\n');
        input.update(body);
        return String.join("|", caller, method, target, time, deadline == null ? "" : deadline,
                clientAddress == null ? "" : clientAddress,
                Base64.getUrlEncoder().withoutPadding().encodeToString(input.digest()));
    }

    /** Reads the whole body, or returns null when it is larger than {@link #MAX_BODY_BYTES}. */
    static byte[] readBody(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        return body.length > MAX_BODY_BYTES ? null : body;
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
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) {
            return null;
        }
        String value = values.nextElement();
        return values.hasMoreElements() ? null : value;
    }

    private static boolean repeated(HttpServletRequest request, String name) {
        return request.getHeader(name) != null && single(request, name) == null;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
