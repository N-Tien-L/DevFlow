package io.devflow.split;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** A loopback SMTP server that keeps what it receives and can refuse, fail or delay a delivery. */
final class FakeSmtpServer implements AutoCloseable {

    /** The decoded message text, with the envelope recipient. */
    record Mail(String to, String text) {
        String field(String pattern) {
            var match = java.util.regex.Pattern.compile(pattern).matcher(text);
            if (!match.find()) {
                throw new AssertionError("the message lacks the expected link");
            }
            return match.group(1);
        }

        @Override
        public String toString() {
            return "Mail[redacted]";
        }
    }

    private final ServerSocket server;
    private final List<Mail> inbox = new CopyOnWriteArrayList<>();
    private final AtomicInteger refused = new AtomicInteger();
    private volatile boolean down;
    private volatile long delayMillis;
    private volatile Runnable onMessage = () -> {};

    FakeSmtpServer() {
        try {
            server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        Thread.ofVirtual().name("fake-smtp").start(() -> {
            while (!server.isClosed()) {
                try {
                    Socket client = server.accept();
                    Thread.ofVirtual().start(() -> serve(client));
                } catch (IOException closed) {
                    return;
                }
            }
        });
    }

    int port() {
        return server.getLocalPort();
    }

    void reset() {
        inbox.clear();
        refused.set(0);
        down = false;
        delayMillis = 0;
        onMessage = () -> {};
    }

    void down(boolean value) {
        down = value;
    }

    void delay(long millis) {
        delayMillis = millis;
    }

    void onMessage(Runnable check) {
        onMessage = check;
    }

    int refused() {
        return refused.get();
    }

    List<Mail> to(String address) {
        return inbox.stream().filter(mail -> mail.to().equals(address)).toList();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }

    private void serve(Socket client) {
        try (client; var in = new BufferedReader(new InputStreamReader(client.getInputStream(),
                StandardCharsets.UTF_8))) {
            client.setSoTimeout(10_000);
            if (down) {
                refused.incrementAndGet();
                say(client, "421 mail is down");
                return;
            }
            say(client, "220 fake");
            String to = "";
            String line;
            while ((line = in.readLine()) != null) {
                String command = line.length() < 4 ? line : line.substring(0, 4).toUpperCase(java.util.Locale.ROOT);
                switch (command) {
                    case "RCPT" -> {
                        to = line.substring(line.indexOf('<') + 1, line.indexOf('>'));
                        say(client, "250 ok");
                    }
                    case "DATA" -> {
                        say(client, "354 go");
                        var raw = new StringBuilder();
                        while ((line = in.readLine()) != null && !line.equals(".")) {
                            raw.append(line).append('\n');
                        }
                        onMessage.run();
                        Thread.sleep(delayMillis);
                        // Undo quoted-printable, which the mail library picks for long lines.
                        inbox.add(new Mail(to, raw.toString().replace("=\n", "").replace("=3D", "=")));
                        say(client, "250 kept");
                    }
                    case "QUIT" -> {
                        say(client, "221 bye");
                        return;
                    }
                    default -> say(client, "250 ok");
                }
            }
        } catch (IOException closed) {
            // The client gave up. A missing message fails the test.
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    private static void say(Socket client, String line) {
        try {
            client.getOutputStream().write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().flush();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
