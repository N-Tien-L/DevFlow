package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

class NotificationSmtpTransportTest {
    @Test
    void successfulSmtpHandoffUsesTheCapturedSocketAndStableMessageId() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                var relay = Executors.newSingleThreadExecutor();
                var smtp = new NotificationSmtpTransport(Duration.ofSeconds(3))) {
            server.setSoTimeout(3000);
            var accepted = relay.submit(() -> {
                try (var connection = server.accept()) {
                    connection.setSoTimeout(3000);
                    var input = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
                    var output = new PrintWriter(connection.getOutputStream(), true, StandardCharsets.US_ASCII);
                    reply(output, "220 localhost ready");
                    assertThat(input.readLine()).startsWith("EHLO ");
                    reply(output, "250 localhost");
                    assertThat(input.readLine()).startsWith("MAIL FROM:");
                    reply(output, "250 sender ok");
                    assertThat(input.readLine()).startsWith("RCPT TO:");
                    reply(output, "250 recipient ok");
                    assertThat(input.readLine()).isEqualTo("DATA");
                    reply(output, "354 send content");
                    var data = new StringBuilder();
                    for (String line = input.readLine(); line != null && !line.equals("."); line = input.readLine()) {
                        data.append(line).append('\n');
                    }
                    reply(output, "250 queued");
                    return data.toString();
                }
            });
            var mail = mailFor(server);
            var message = fixtureMessage(mail);
            message.setHeader("Message-ID", "<fixture@example.test>");

            smtp.send(mail, message, System.nanoTime() + Duration.ofSeconds(5).toNanos());

            assertThat(accepted.get(3, TimeUnit.SECONDS)).contains("Message-ID: <fixture@example.test>", "fixture");
        }
    }

    @Test
    void deadlineClosesTheSocketDuringSmtpDialogueBeforeTheReadTimeout() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                var relay = Executors.newSingleThreadExecutor();
                var smtp = new NotificationSmtpTransport(Duration.ofMillis(600))) {
            server.setSoTimeout(3000);
            var closed = relay.submit(() -> {
                try (var connection = server.accept()) {
                    connection.setSoTimeout(3000);
                    var input = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
                    var output = new PrintWriter(connection.getOutputStream(), true, StandardCharsets.US_ASCII);
                    reply(output, "220 localhost ready");
                    assertThat(input.readLine()).startsWith("EHLO ");
                    // Hang mid-dialogue. The old per-read limit would hold the socket for five seconds.
                    return input.readLine() == null;
                }
            });
            var mail = mailFor(server);

            long start = System.nanoTime();
            assertThatThrownBy(() -> smtp.send(mail, fixtureMessage(mail),
                    System.nanoTime() + Duration.ofSeconds(5).toNanos()))
                    .isInstanceOf(NotificationEmailSender.TransportUnavailable.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
            assertThat(closed.get(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void reply(PrintWriter output, String response) {
        output.print(response + "\r\n");
        output.flush();
    }

    private static JavaMailSenderImpl mailFor(ServerSocket server) {
        var mail = new JavaMailSenderImpl();
        mail.setHost(server.getInetAddress().getHostAddress());
        mail.setPort(server.getLocalPort());
        mail.getJavaMailProperties().setProperty("mail.smtp.timeout", "5000");
        return mail;
    }

    private static jakarta.mail.internet.MimeMessage fixtureMessage(JavaMailSenderImpl sender)
            throws jakarta.mail.MessagingException {
        var message = sender.createMimeMessage();
        var helper = new MimeMessageHelper(message);
        helper.setFrom("devflow@example.test");
        helper.setTo("fixture@example.test");
        helper.setText("fixture");
        return message;
    }
}
