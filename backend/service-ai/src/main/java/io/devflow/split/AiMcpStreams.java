package io.devflow.split;

import io.devflow.ai.internal.mcp.McpSessionOwnershipFilter;
import io.devflow.ai.internal.mcp.McpSessionRegistry;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * What the MCP SDK does not do for its streams: a limit on how many are open, a heartbeat, a longest lifetime, and an
 * end for a stream whose session is no longer bound. It also stops a message that nobody answers.
 */
final class AiMcpStreams extends OncePerRequestFilter implements AutoCloseable {
    private static final byte[] HEARTBEAT = ": \n\n".getBytes(StandardCharsets.US_ASCII);
    private static final String BUSY = "{\"message\":\"Too many open MCP sessions, retry later\"}";

    private final McpSessionRegistry sessions;
    private final Semaphore room;
    private final Duration lifetime;
    private final Set<Stream> streams = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("mcp-streams").factory());

    AiMcpStreams(McpSessionRegistry sessions, int maxStreams, Duration heartbeat, Duration lifetime) {
        this.sessions = sessions;
        this.room = new Semaphore(maxStreams);
        this.lifetime = lifetime;
        // One slow client must not hold up the others, so each write gets its own thread.
        clock.scheduleWithFixedDelay(() -> streams.forEach(stream -> Thread.startVirtualThread(stream::beat)),
                heartbeat.toMillis(), heartbeat.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!room.tryAcquire()) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setHeader("Retry-After", "60");
            response.setContentType("application/json");
            response.getOutputStream().write(BUSY.getBytes(StandardCharsets.UTF_8));
            return;
        }
        var stream = new Stream(response);
        try {
            chain.doFilter(request, stream);
        } finally {
            if (request.isAsyncStarted()) {
                stream.follow(request);
            } else {
                stream.release();
            }
        }
    }

    interface Handling {
        void run() throws ServletException, IOException;
    }

    /** Interrupts the current thread when the handling takes longer than this. */
    void interruptAt(Instant deadline, Handling handling) throws ServletException, IOException {
        var thread = Thread.currentThread();
        var over = new AtomicBoolean();
        var alarm = clock.schedule(() -> {
            synchronized (over) {
                if (!over.get()) thread.interrupt();
            }
        }, Math.max(0, Duration.between(Instant.now(), deadline).toMillis()), TimeUnit.MILLISECONDS);
        try {
            handling.run();
        } finally {
            synchronized (over) {
                over.set(true);
            }
            alarm.cancel(false);
            Thread.interrupted(); // The thread goes back to the server without the mark.
        }
    }

    @Override
    public void close() {
        clock.shutdownNow();
    }

    /** The SDK writes each event with one call. The lock keeps heartbeats and the end of the stream between them. */
    private final class Stream extends HttpServletResponseWrapper implements AsyncListener {
        private final long opened = System.nanoTime();
        private final ReentrantLock writing = new ReentrantLock();
        private final AtomicBoolean released = new AtomicBoolean();
        private volatile AsyncContext async;
        private volatile String session;
        private ServletOutputStream out;
        private boolean betweenEvents = true;

        Stream(HttpServletResponse response) {
            super(response);
        }

        void follow(HttpServletRequest request) {
            session = request.getAttribute(McpSessionOwnershipFilter.SESSION_ID) instanceof String id ? id : null;
            try {
                async = request.getAsyncContext();
                async.addListener(this);
                streams.add(this);
                if (released.get()) streams.remove(this);
            } catch (IllegalStateException alreadyOver) {
                release();
            }
        }

        void release() {
            if (released.compareAndSet(false, true)) {
                streams.remove(this);
                room.release();
            }
        }

        void beat() {
            if (!writing.tryLock()) return; // An event is on its way, which is as good.
            try {
                if (released.get() || !betweenEvents) return;
                if (System.nanoTime() - opened > lifetime.toNanos() || session == null || !sessions.isBound(session)) {
                    async.complete();
                    return;
                }
                getResponse().getOutputStream().write(HEARTBEAT);
                getResponse().getOutputStream().flush();
            } catch (IOException | IllegalStateException clientGone) {
                try {
                    async.complete();
                } catch (IllegalStateException alreadyOver) {
                    release();
                }
            } finally {
                writing.unlock();
            }
        }

        @Override
        public synchronized ServletOutputStream getOutputStream() throws IOException {
            if (out == null) out = new EventStream(super.getOutputStream());
            return out;
        }

        @Override public void onComplete(AsyncEvent event) { release(); }

        @Override public void onTimeout(AsyncEvent event) { release(); }

        @Override public void onError(AsyncEvent event) { release(); }

        @Override public void onStartAsync(AsyncEvent event) { event.getAsyncContext().addListener(this); }

        private final class EventStream extends ServletOutputStream {
            private final ServletOutputStream target;

            EventStream(ServletOutputStream target) {
                this.target = target;
            }

            private void exclusively(IoAction action) throws IOException {
                writing.lock();
                try {
                    if (released.get()) throw new IOException("The stream has ended");
                    action.run();
                } finally {
                    writing.unlock();
                }
            }

            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                if (length == 0) return;
                exclusively(() -> {
                    betweenEvents = length > 1 && bytes[offset + length - 1] == '\n' && bytes[offset + length - 2] == '\n';
                    target.write(bytes, offset, length);
                });
            }

            @Override public void flush() throws IOException { exclusively(target::flush); }

            @Override public void close() throws IOException { exclusively(target::close); }

            @Override public boolean isReady() { return target.isReady(); }

            @Override public void setWriteListener(WriteListener listener) { target.setWriteListener(listener); }
        }
    }

    private interface IoAction {
        void run() throws IOException;
    }
}
