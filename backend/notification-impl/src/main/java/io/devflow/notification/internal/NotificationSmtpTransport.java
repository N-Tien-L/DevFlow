package io.devflow.notification.internal;

import io.devflow.notification.internal.NotificationEmailSender.TransportUnavailable;
import jakarta.annotation.PreDestroy;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.SocketFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

@Component
class NotificationSmtpTransport implements AutoCloseable {
    static final Duration HANDOFF_BUDGET = Duration.ofSeconds(40);

    private final Duration deadline;
    // A stalled DNS lookup may ignore interruption. Limit how many can survive a timeout and never queue more.
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("notification-smtp-", 0).factory());

    NotificationSmtpTransport() {
        this(HANDOFF_BUDGET.minusSeconds(1));
    }

    NotificationSmtpTransport(Duration deadline) {
        this.deadline = deadline;
    }

    void send(JavaMailSender mail, MimeMessage message, long handoffExpiresNanos) {
        if (!(mail instanceof JavaMailSenderImpl smtp)
                || smtp.getProtocol() != null && !"smtp".equals(smtp.getProtocol())) {
            throw new TransportUnavailable();
        }
        Properties properties = smtp.getSession().getProperties();
        if (properties.containsKey("mail.smtp.proxy.host") || properties.containsKey("mail.smtp.socks.host")) {
            throw new TransportUnavailable();
        }
        long now = System.nanoTime();
        long remaining = Math.min(deadline.toNanos(), handoffExpiresNanos - now);
        if (remaining <= 0) {
            throw new TransportUnavailable();
        }
        long expires = now + remaining;
        try (var sockets = new AttemptSocketFactory(expires)) {
            var attempt = copyForAttempt(smtp, properties, sockets);
            var sending = executor.submit(() -> attempt.send(message));
            try {
                sending.get(Math.max(0, expires - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException exception) {
                sockets.close();
                sending.cancel(true);
                throw new TransportUnavailable();
            } catch (InterruptedException exception) {
                sockets.close();
                sending.cancel(true);
                Thread.currentThread().interrupt();
                throw new TransportUnavailable();
            } catch (ExecutionException exception) {
                if (exception.getCause() instanceof RuntimeException failure) {
                    throw failure;
                }
                throw new TransportUnavailable();
            }
        } catch (RejectedExecutionException exception) {
            throw new TransportUnavailable();
        }
    }

    private static JavaMailSenderImpl copyForAttempt(JavaMailSenderImpl smtp, Properties configured, SocketFactory sockets) {
        var attempt = new JavaMailSenderImpl();
        attempt.setHost(smtp.getHost());
        attempt.setPort(smtp.getPort());
        attempt.setUsername(smtp.getUsername());
        attempt.setPassword(smtp.getPassword());
        var properties = new Properties();
        properties.putAll(configured);
        properties.put("mail.smtp.socketFactory", sockets);
        properties.setProperty("mail.smtp.socketFactory.fallback", "false");
        properties.setProperty("mail.smtp.ssl.enable", "false");
        // STARTTLS wraps the tracked TCP socket. Closing it also aborts a stalled TLS handshake.
        properties.remove("mail.smtp.ssl.socketFactory");
        properties.remove("mail.smtp.ssl.socketFactory.class");
        properties.setProperty("mail.smtp.quitwait", "false");
        properties.setProperty("mail.debug", "false");
        attempt.setJavaMailProperties(properties);
        attempt.setProtocol("smtp");
        return attempt;
    }

    @Override
    @PreDestroy
    public void close() {
        executor.shutdownNow();
    }

    /** Angus creates an unconnected socket through this factory before doing DNS lookup or STARTTLS. */
    private static final class AttemptSocketFactory extends SocketFactory implements AutoCloseable {
        private final AtomicReference<Socket> socket = new AtomicReference<>();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final long expires;

        AttemptSocketFactory(long expires) {
            this.expires = expires;
        }

        @Override
        public Socket createSocket() throws IOException {
            var created = new Socket(Proxy.NO_PROXY);
            if (!socket.compareAndSet(null, created) || closed.get() || System.nanoTime() - expires >= 0) {
                created.close();
                throw new SocketTimeoutException("SMTP socket unavailable");
            }
            return created;
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            throw new IOException("SMTP requires an unconnected socket");
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
            throw new IOException("SMTP requires an unconnected socket");
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            throw new IOException("SMTP requires an unconnected socket");
        }

        @Override
        public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException {
            throw new IOException("SMTP requires an unconnected socket");
        }

        @Override
        public void close() {
            closed.set(true);
            Socket active = socket.getAndSet(null);
            if (active != null) {
                try {
                    active.close();
                } catch (IOException ignored) {
                    // Socket.close has already marked this socket as closed.
                }
            }
        }
    }
}
