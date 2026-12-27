package io.devflow.split;

import static io.devflow.split.RealtimeRelayBatch.CONTENT_TYPE;
import static io.devflow.split.RealtimeRelayBatch.MAX_BYTES;
import static io.devflow.split.RealtimeRelayBatch.PATH;
import static io.devflow.split.RealtimeRelayBatch.SIGNATURE_SECONDS;

import io.devflow.split.ws.StompSessions;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.env.Environment;

/** Private connector and signed ingress. No MVC route is registered for the relay. */
public final class GatewayRelayReceiver implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {
    private static final Set<String> CALLERS = Set.of("board", "notification", "ai", "gitci");
    private static final int MAX_STREAMS = 16_384;
    private static final int RETIRED_INSTANCES_PER_STREAM = 8;
    private static final long STREAM_IDLE_SECONDS = 60;
    private static final int MAX_BATCHES = 8;
    private final Map<StreamKey, Stream> streams = new LinkedHashMap<>(16, 0.75f, true);
    private final Semaphore batches = new Semaphore(MAX_BATCHES);
    private final StompSessions sessions;
    private final byte[] key;
    private final int port;
    private boolean stopped;

    GatewayRelayReceiver(StompSessions sessions, Environment env) {
        this.sessions = sessions;
        boolean gateway = env.getProperty("devflow.split.owner", "").isBlank();
        key = gateway ? SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty("devflow.split.internal-secret-file",
                System.getenv("SPLIT_INTERNAL_SECRET_FILE"))) : null;
        // A gateway on an ephemeral public port gets an ephemeral private one, so two can share a host.
        boolean ephemeral = env.getProperty("server.port", Integer.class, 8080) == 0;
        port = env.getProperty("devflow.split.relay-port", Integer.class, ephemeral ? 0 : 8083);
    }

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        if (key == null) return;

        var relay = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
        relay.setPort(port);
        relay.setProperty("maxConnections", "64");
        relay.setProperty("maxThreads", "16");
        relay.setProperty("connectionTimeout", "2500");
        relay.setProperty("keepAliveTimeout", "2500");
        factory.addAdditionalTomcatConnectors(relay);
        factory.addEngineValves(new ValveBase(true) {
            @Override
            public void invoke(Request request, Response response) throws IOException, ServletException {
                if (request.getConnector() != relay) {
                    getNext().invoke(request, response);
                    return;
                }
                // Connector identity is local. Neither Host nor forwarding headers select the private path.
                int status = receive(request);
                if (status != 204) sessions.rejectedRelay();
                response.setStatus(status);
                response.setHeader("Cache-Control", "no-store");
                response.setContentLength(0);
            }
        });
    }

    private int receive(HttpServletRequest request) {
        if (!PATH.equals(request.getRequestURI()) || request.getQueryString() != null) return 404;
        if (!"POST".equals(request.getMethod())) return 405;
        if (!CONTENT_TYPE.equals(RequestSignature.single(request, "Content-Type"))) return 415;
        String caller = RequestSignature.single(request, RequestSignature.CALLER);
        if (caller == null || !CALLERS.contains(caller)) return 403;
        if (!batches.tryAcquire()) return 503;
        try (var body = RequestSignature.readBody(request, MAX_BYTES)) {
            if (body.status() != 200) return body.status();
            Instant deadline = deadline(request);
            if (deadline == null || !RequestSignature.verify(key, caller, RequestSignature.withBody(request, body.bytes()))) {
                return 403;
            }
            var batch = RealtimeRelayBatch.decode(body.bytes());
            if (batch == null) return 400;
            if (!batch.target().allows(caller)) return 403;
            return dispatch(caller, batch, deadline);
        } catch (IOException malformed) {
            return 400;
        } finally {
            batches.release();
        }
    }

    private static Instant deadline(HttpServletRequest request) {
        String expiry = RequestSignature.single(request, RequestSignature.DEADLINE);
        String timestamp = RequestSignature.single(request, RequestSignature.TIME);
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

    private int dispatch(String caller, RealtimeRelayBatch batch, Instant deadline) {
        var streamKey = new StreamKey(caller, batch.target());
        boolean reset;
        Stream stream;
        synchronized (streams) {
            Instant now = Instant.now();
            if (!now.isBefore(deadline)) return 403;
            if (stopped) return 503;
            stream = streams.get(streamKey);
            if (stream == null) {
                if (streams.size() >= MAX_STREAMS && !expireIdleStream(now)) return 503;
                stream = new Stream(batch.producerId(), now);
                streams.put(streamKey, stream);
            }
            boolean replaced = !stream.producer.equals(batch.producerId());
            if (!replaced && batch.sequence() <= stream.sequence) return 409;
            if (stream.busy) return 503;
            if (replaced) {
                stream.retired.values().removeIf(expiry -> !now.isBefore(expiry));
                if (stream.retired.containsKey(batch.producerId())) return 409;
                if (stream.retired.size() >= RETIRED_INSTANCES_PER_STREAM) return 503;
                stream.retired.put(stream.producer, now.plusSeconds(2 * SIGNATURE_SECONDS));
                stream.producer = batch.producerId();
                stream.sequence = 0;
            }
            reset = replaced || batch.sequence() - stream.sequence != 1;
            stream.sequence = batch.sequence();
            stream.lastActivity = now;
            stream.busy = true;
        }
        try {
            if (reset) {
                sessions.invalidate(batch.target(), batch.messages().size());
            } else {
                sessions.deliver(batch.target(), batch.messages(), deadline);
            }
            return 204;
        } finally {
            synchronized (streams) {
                stream.busy = false;
            }
        }
    }

    /** Keep quiet streams unless there is pressure. Expired signatures cannot replay across an eviction. */
    private boolean expireIdleStream(Instant now) {
        var entries = streams.values().iterator();
        while (entries.hasNext()) {
            var stream = entries.next();
            if (!stream.busy && !now.isBefore(stream.lastActivity.plusSeconds(STREAM_IDLE_SECONDS))) {
                entries.remove();
                return true;
            }
        }
        return false;
    }

    @PreDestroy
    void clear() {
        synchronized (streams) {
            stopped = true;
            streams.clear();
        }
    }

    private record StreamKey(String caller, RealtimeTarget target) {}

    private static final class Stream {
        private final Map<UUID, Instant> retired = new HashMap<>();
        private UUID producer;
        private Instant lastActivity;
        private long sequence;
        private boolean busy;

        Stream(UUID producer, Instant lastActivity) {
            this.producer = producer;
            this.lastActivity = lastActivity;
        }
    }
}
