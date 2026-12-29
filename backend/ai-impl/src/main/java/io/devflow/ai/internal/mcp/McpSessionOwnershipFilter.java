package io.devflow.ai.internal.mcp;

import io.devflow.common.security.AuthenticatedActor;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * Binds each MCP session to the user who opened it (T-035, design D2). Runs after Spring Security, so the
 * request is already authenticated with a personal access token.
 *
 * <ul>
 *   <li>{@code GET <sse-endpoint>}: reads the session id from the {@code endpoint} event the SDK writes, records
 *       {@code sessionId -> userId} before the bytes reach the client, and forgets it when the stream ends.</li>
 *   <li>{@code POST <message-endpoint>?sessionId=}: a session with no recorded owner (unknown, expired) and a
 *       session owned by someone else get the same 404, so a leaked session id reveals nothing. The SDK only
 *       sees messages from the session's owner.</li>
 * </ul>
 */
public class McpSessionOwnershipFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(McpSessionOwnershipFilter.class);

    /** Request attribute with the session ID of a stream that was opened. */
    public static final String SESSION_ID = McpSessionOwnershipFilter.class.getName() + ".sessionId";

    static final String SESSION_NOT_FOUND_BODY = "{\"message\":\"Session not found\"}";
    static final String SESSION_MISSING_BODY = "{\"message\":\"Session ID missing in message endpoint\"}";
    static final String SERVER_BUSY_BODY = "{\"message\":\"Too many open MCP sessions, retry later\"}";

    private final String sseEndpoint;
    private final String messageEndpoint;
    private final McpSessionRegistry registry;

    public McpSessionOwnershipFilter(String sseEndpoint, String messageEndpoint, McpSessionRegistry registry) {
        this.sseEndpoint = sseEndpoint;
        this.messageEndpoint = messageEndpoint;
        this.registry = registry;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = path(request);
        return !path.equals(sseEndpoint) && !path.equals(messageEndpoint);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<AuthenticatedActor> caller = currentCaller();
        if (caller.isEmpty()) {
            // Spring Security has already refused unauthenticated MCP requests; never bind or forward anonymously.
            reject(response, HttpServletResponse.SC_NOT_FOUND, SESSION_NOT_FOUND_BODY);
            return;
        }
        String path = path(request);
        if (path.equals(sseEndpoint) && "GET".equals(request.getMethod())) {
            if (!registry.hasCapacity()) {
                log.warn("Refused MCP stream: session capacity reached userId={}", caller.get().userId());
                response.setHeader("Retry-After", "60");
                reject(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, SERVER_BUSY_BODY);
                return;
            }
            openStream(request, response, chain, caller.get());
        } else if (path.equals(messageEndpoint) && "POST".equals(request.getMethod())) {
            postMessage(request, response, chain, caller.get());
        } else {
            chain.doFilter(request, response);
        }
    }

    private void openStream(HttpServletRequest request, HttpServletResponse response, FilterChain chain,
            AuthenticatedActor caller) throws ServletException, IOException {
        SessionCapturingResponse capturing = new SessionCapturingResponse(response, sessionId -> {
            registry.register(sessionId, caller.userId(), tokenId(caller));
            request.setAttribute(SESSION_ID, sessionId);
        });
        try {
            chain.doFilter(request, capturing);
        } finally {
            String sessionId = capturing.sessionId();
            if (sessionId != null) {
                if (request.isAsyncStarted()) {
                    request.getAsyncContext().addListener(new CleanupListener(registry, sessionId));
                } else {
                    registry.remove(sessionId);
                }
            }
        }
    }

    private void postMessage(HttpServletRequest request, HttpServletResponse response, FilterChain chain,
            AuthenticatedActor caller) throws ServletException, IOException {
        String sessionId = request.getParameter("sessionId");
        if (sessionId == null || sessionId.isBlank()) {
            reject(response, HttpServletResponse.SC_BAD_REQUEST, SESSION_MISSING_BODY);
            return;
        }
        if (!registry.isOwnedBy(sessionId, caller.userId(), tokenId(caller))) {
            if (registry.isBound(sessionId)) {
                log.warn("Rejected MCP message to a session of another user or token userId={}", caller.userId());
            }
            reject(response, HttpServletResponse.SC_NOT_FOUND, SESSION_NOT_FOUND_BODY);
            return;
        }
        chain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response, int status, String body) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    }

    private static UUID tokenId(AuthenticatedActor caller) {
        return caller instanceof McpCaller known ? known.tokenId() : null;
    }

    private static Optional<AuthenticatedActor> currentCaller() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AuthenticatedActor actor && actor.userId() != null) {
            return Optional.of(actor);
        }
        return Optional.empty();
    }

    /**
     * Decoded, normalized path within the application, the same form the container's url-pattern, Spring Security
     * and the SDK's router match against. Comparing the raw URI would let {@code /mcp/%6Dessage} skip the check.
     */
    private static String path(HttpServletRequest request) {
        return URL_PATH_HELPER.getPathWithinApplication(request);
    }

    private static final UrlPathHelper URL_PATH_HELPER = new UrlPathHelper();

    /** Removes the binding when the SSE stream completes, times out or fails. */
    private record CleanupListener(McpSessionRegistry registry, String sessionId) implements AsyncListener {

        @Override
        public void onComplete(AsyncEvent event) {
            registry.remove(sessionId);
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            registry.remove(sessionId);
        }

        @Override
        public void onError(AsyncEvent event) {
            registry.remove(sessionId);
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            // Re-registers itself on a new async cycle.
            event.getAsyncContext().addListener(this);
        }
    }

    /**
     * Passes every byte straight through (so SSE flushing is unchanged) and scans the first bytes for the
     * {@code sessionId=} the SDK announces in its {@code endpoint} event.
     */
    static final class SessionCapturingResponse extends HttpServletResponseWrapper {

        private static final Pattern SESSION_ID = Pattern.compile("sessionId=([0-9a-fA-F-]{36})");
        private static final int SCAN_LIMIT = 4096;

        private final Consumer<String> onSession;
        private final ByteArrayOutputStream head = new ByteArrayOutputStream();
        private volatile String sessionId;
        private ServletOutputStream stream;

        SessionCapturingResponse(HttpServletResponse response, Consumer<String> onSession) {
            super(response);
            this.onSession = onSession;
        }

        String sessionId() {
            return sessionId;
        }

        @Override
        public synchronized ServletOutputStream getOutputStream() throws IOException {
            if (stream == null) {
                stream = new ScanningOutputStream(super.getOutputStream());
            }
            return stream;
        }

        private void scan(byte[] bytes, int offset, int length) {
            if (sessionId != null || head.size() >= SCAN_LIMIT) {
                return;
            }
            head.write(bytes, offset, Math.min(length, SCAN_LIMIT - head.size()));
            Matcher matcher = SESSION_ID.matcher(head.toString(StandardCharsets.ISO_8859_1));
            if (matcher.find()) {
                sessionId = matcher.group(1);
                onSession.accept(sessionId);
            }
        }

        private final class ScanningOutputStream extends ServletOutputStream {

            private final ServletOutputStream delegate;

            ScanningOutputStream(ServletOutputStream delegate) {
                this.delegate = delegate;
            }

            @Override
            public void write(int b) throws IOException {
                scan(new byte[] {(byte) b}, 0, 1);
                delegate.write(b);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                scan(bytes, offset, length);
                delegate.write(bytes, offset, length);
            }

            @Override
            public void flush() throws IOException {
                delegate.flush();
            }

            @Override
            public void close() throws IOException {
                delegate.close();
            }

            @Override
            public boolean isReady() {
                return delegate.isReady();
            }

            @Override
            public void setWriteListener(WriteListener listener) {
                delegate.setWriteListener(listener);
            }
        }
    }
}
