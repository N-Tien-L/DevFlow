package io.devflow.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.internal.security.JwtTokenProvider;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * T-050 (design D2): scheduled jobs fire from the explicit, named platform-thread scheduler, and STOMP frames are
 * handled on the configured channel pools, apart from the heartbeat scheduler.
 *
 * <p>Before D2 the jobs ran on Spring's anonymous fallback ({@code pool-N-thread-1}) and every STOMP frame was
 * handled on {@code devflow-stomp-heartbeat-1}, because Boot routed both channels to the only executor bean.
 *
 * <p>Channel threads are recorded in {@link ExecutorChannelInterceptor#beforeHandle}, which runs on the channel's
 * executor; {@code preSend} would run on the sender's thread. The test configurer only adds interceptors, so the
 * channel pools under test are the application's own.
 *
 * <p>The scheduler gets two threads here, so the no-self-overlap assertion could fail if fixed-delay runs did overlap;
 * {@code ConcurrencySettingsTest} checks the default of one. The context is closed after the class so its
 * test jobs (one throws every 20 ms) stop instead of running for the rest of the suite.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "devflow.scheduling.pool-size=2")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("Scheduler and STOMP channel threads (full app)")
class SchedulingAndStompThreadingIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtTokenProvider tokenProvider;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TestJobs jobs;

    @Autowired
    private ChannelThreads channelThreads;

    private WebSocketStompClient client;
    private ThreadPoolTaskScheduler clientHeartbeats;

    @TestConfiguration
    static class Config {
        @Bean
        TestJobs testJobs() {
            return new TestJobs();
        }

        @Bean
        ChannelThreads channelThreads() {
            return new ChannelThreads();
        }

        @Bean
        WebSocketMessageBrokerConfigurer channelThreadRecorder(ChannelThreads threads) {
            return new WebSocketMessageBrokerConfigurer() {
                @Override
                public void configureClientInboundChannel(ChannelRegistration registration) {
                    registration.interceptors(threads.inbound);
                }

                @Override
                public void configureClientOutboundChannel(ChannelRegistration registration) {
                    registration.interceptors(threads.outbound);
                }
            };
        }
    }

    /** Test-only jobs in this context: one outlasts its interval, one always throws. */
    static class TestJobs {
        final Set<String> threads = ConcurrentHashMap.newKeySet();
        final AtomicInteger virtualRuns = new AtomicInteger();
        final AtomicInteger inFlight = new AtomicInteger();
        final AtomicInteger maxInFlight = new AtomicInteger();
        final AtomicInteger slowRuns = new AtomicInteger();
        final AtomicInteger failingRuns = new AtomicInteger();

        @Scheduled(fixedDelay = 20)
        void slowJob() throws InterruptedException {
            record();
            int running = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(running, Math::max);
            try {
                Thread.sleep(100);
            } finally {
                inFlight.decrementAndGet();
                slowRuns.incrementAndGet();
            }
        }

        @Scheduled(fixedDelay = 20)
        void failingJob() {
            record();
            failingRuns.incrementAndGet();
            throw new IllegalStateException("test job failure");
        }

        private void record() {
            threads.add(Thread.currentThread().getName());
            if (Thread.currentThread().isVirtual()) {
                virtualRuns.incrementAndGet();
            }
        }
    }

    /** Thread names seen while handling client frames, and while sending heartbeats. */
    static class ChannelThreads {
        final Set<String> inboundHandlers = ConcurrentHashMap.newKeySet();
        final Set<String> outboundHandlers = ConcurrentHashMap.newKeySet();
        final Set<String> heartbeatSenders = ConcurrentHashMap.newKeySet();

        final ExecutorChannelInterceptor inbound = new ExecutorChannelInterceptor() {
            @Override
            public Message<?> beforeHandle(Message<?> message, MessageChannel channel, MessageHandler handler) {
                inboundHandlers.add(Thread.currentThread().getName());
                return message;
            }
        };

        final ExecutorChannelInterceptor outbound = new ExecutorChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                if (SimpMessageHeaderAccessor.getMessageType(message.getHeaders()) == SimpMessageType.HEARTBEAT) {
                    // The broker's heartbeat task sends on its own scheduler thread.
                    heartbeatSenders.add(Thread.currentThread().getName());
                }
                return message;
            }

            @Override
            public Message<?> beforeHandle(Message<?> message, MessageChannel channel, MessageHandler handler) {
                outboundHandlers.add(Thread.currentThread().getName());
                return message;
            }
        };
    }

    @AfterEach
    void stopClient() {
        if (client != null) {
            client.stop();
        }
        if (clientHeartbeats != null) {
            clientHeartbeats.shutdown();
        }
    }

    @Test
    void scheduledJobsRunSeriallyOnTheNamedPlatformScheduler() {
        await(Duration.ofSeconds(10), "slow and failing test jobs to run several times",
                () -> jobs.slowRuns.get() >= 3 && jobs.failingRuns.get() >= 3);

        assertThat(jobs.threads).isNotEmpty().allMatch(name -> name.startsWith("devflow-scheduling-"));
        assertThat(jobs.virtualRuns).hasValue(0);
        // A fixed-delay run that outlasts its interval never overlaps the next one, though a second thread is free.
        assertThat(jobs.maxInFlight).hasValue(1);
        // A job that throws keeps its schedule (failingRuns >= 3 above).
    }

    @Test
    void stompFramesAreHandledOnTheChannelPoolsAndHeartbeatsOnTheirOwnScheduler() throws Exception {
        UUID userId = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at) "
                        + "VALUES (?, ?, 'test-hash', 'Thread Probe', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                userId, "thread-probe-" + userId + "@devflow.test");

        StompSession session = connect(userId);
        session.subscribe("/user/queue/notifications", new StompSessionHandlerAdapter() { });

        await(Duration.ofSeconds(5), "inbound and outbound frames to be handled",
                () -> !channelThreads.inboundHandlers.isEmpty() && !channelThreads.outboundHandlers.isEmpty());
        // The broker writes a heartbeat after 10 s of silence; its task checks every 10 s.
        await(Duration.ofSeconds(25), "a server heartbeat", () -> !channelThreads.heartbeatSenders.isEmpty());

        assertThat(channelThreads.inboundHandlers).allMatch(name -> name.startsWith("clientInboundChannel-"));
        assertThat(channelThreads.outboundHandlers).allMatch(name -> name.startsWith("clientOutboundChannel-"));
        assertThat(channelThreads.heartbeatSenders).allMatch(name -> name.startsWith("devflow-stomp-heartbeat-"));
    }

    private StompSession connect(UUID userId) throws Exception {
        clientHeartbeats = new ThreadPoolTaskScheduler();
        clientHeartbeats.setThreadNamePrefix("test-client-heartbeat-");
        clientHeartbeats.initialize();
        client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new MappingJackson2MessageConverter());
        client.setTaskScheduler(clientHeartbeats);
        // The client never sends heartbeats but asks to receive them every 10 s (the server minimum).
        client.setDefaultHeartbeat(new long[] {0, 10_000});
        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization",
                "Bearer " + tokenProvider.generateAccessToken(userId, "thread-probe-" + userId + "@devflow.test"));
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        handshakeHeaders.setOrigin("http://localhost:5173");
        return client.connectAsync(URI.create("ws://localhost:" + port + "/ws"), handshakeHeaders, connectHeaders,
                new StompSessionHandlerAdapter() { }).get(5, TimeUnit.SECONDS);
    }

    private static void await(Duration timeout, String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for " + what);
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted waiting for " + what, e);
            }
        }
    }
}
