package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message.RecipientType;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class NotificationEmailSenderTest {
    private final UUID user = UUID.randomUUID();
    private final UUID job = UUID.randomUUID();
    private final AuthApi auth = mock(AuthApi.class);
    private final NotificationSmtpTransport smtp = mock(NotificationSmtpTransport.class);
    private final JavaMailSenderImpl transport = relay();
    private final NotificationEmailSender sender = sender("https://app.example.test", false);

    @Test
    void buildsPrivateMultipartMailWithFixedHeadersAndApplicationLinks() throws Exception {
        var board = UUID.randomUUID();
        var task = UUID.randomUUID();
        var item = new NotificationEmailSender.Detail(Category.MENTION, board, task, null);
        var digest = new NotificationEmailSender.Delivery(true, Map.of(Category.MENTION, 70L), List.of(item), 70, "en");

        MimeMessage message = sender.message(transport, job, "one@example.test", digest);

        assertThat(message.getMessageID()).isEqualTo("<" + job + "@app.example.test>");
        assertThat(message.getRecipients(RecipientType.TO)).hasSize(1);
        assertThat(message.getSubject()).isEqualTo("Your DevFlow daily digest");
        var alternatives = (Multipart) message.getContent();
        assertThat(alternatives.getBodyPart(0).getContentType()).startsWith("text/plain");
        assertThat(alternatives.getBodyPart(1).getContentType()).startsWith("text/html");
        assertThat(alternatives.getBodyPart(1).getContent().toString())
                .contains("https://app.example.test/boards/" + board + "?task=" + task, "70")
                .doesNotContain("one@example.test");
    }

    @Test
    void writesTheAlertInVietnameseWithTheTaskTitle() throws Exception {
        MimeMessage message = alert("vi", "Sửa lỗi đăng nhập & <b>phiên</b>");

        assertThat(message.getSubject()).isEqualTo("DevFlow: Bạn được nhắc tên");
        assertThat(part(message, 0)).contains("Bạn được nhắc tên: Sửa lỗi đăng nhập & <b>phiên</b> — https://app.example.test/");
        assertThat(part(message, 1))
                .contains("<html lang=\"vi\">", "Sửa lỗi đăng nhập &amp; &lt;b&gt;phiên&lt;/b&gt;", ">Mở trong DevFlow</a>")
                .doesNotContain("<b>", "Open in DevFlow");
    }

    @Test
    void writesTheVietnameseDigest() throws Exception {
        var item = new NotificationEmailSender.Detail(Category.CI_FAILURE, UUID.randomUUID(), UUID.randomUUID(), null);
        var message = sender.message(transport, job, "one@example.test", new NotificationEmailSender.Delivery(true,
                Map.of(Category.CI_FAILURE, 2L), List.of(item), 2, "vi"));

        assertThat(message.getSubject()).isEqualTo("Bản tin hằng ngày của DevFlow");
        assertThat(part(message, 0)).contains("?task=" + item.task() + "&tab=ai");
        assertThat(part(message, 0)).contains("CI thất bại (2)", "Mở DevFlow để xem thêm hoạt động");
    }

    @Test
    void aHostileTitleStaysOneShortLineWithoutLinksAndOutOfTheHeaders() throws Exception {
        MimeMessage message = alert("en", "Fix\r\nBcc: victim@evil.example\u2028\u202E v1.2 https://evil.example/a www.evil.example "
                + "x".repeat(200));

        String text = part(message, 0);
        assertThat(message.getSubject()).isEqualTo("DevFlow: Comment mention");
        assertThat(message.getHeader("Bcc")).isNull();
        assertThat(text.lines()).hasSize(1);
        assertThat(text).contains("Comment mention: Fix Bcc: ", " v1.2 ", "x… — https://app.example.test/")
                .doesNotContain("evil.example", "victim@evil", "https://evil", "\u202E", "x".repeat(120));
        assertThat(part(message, 1)).doesNotContain("evil.example", "https://evil");
    }

    private MimeMessage alert(String language, String title) {
        var item = new NotificationEmailSender.Detail(Category.MENTION, UUID.randomUUID(), UUID.randomUUID(), title);
        return sender.message(transport, job, "one@example.test",
                new NotificationEmailSender.Delivery(false, Map.of(), List.of(item), 1, language));
    }

    private static String part(MimeMessage message, int index) throws Exception {
        return ((Multipart) message.getContent()).getBodyPart(index).getContent().toString();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "bad", "a@example.test, b@example.test", "sender@example.test\n"})
    void rejectsInvalidSenderAtStartup(String from) {
        assertThatThrownBy(() -> new NotificationEmailSender(auth, () -> transport, smtp,
                new SimpleMeterRegistry(), "https://app.example.test", from, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid MAIL_FROM address");
        verifyNoInteractions(smtp);
    }

    @Test
    void rejectsInjectedRecipientAndUntrustedOrigin() {
        assertThatThrownBy(() -> sender.message(transport, job, "one@example.test\r\nBcc: two@example.test",
                new NotificationEmailSender.Delivery(true, Map.of(), List.of(), 0, "en")))
                .isInstanceOf(NotificationEmailSender.PermanentFailure.class);
        assertThatThrownBy(() -> sender("https://app.example.test@other.example.test", false))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(auth);
    }

    @Test
    void absentVerifiedRecipientDoesNotStartTheTransport() {
        when(auth.findVerifiedEmail(user)).thenReturn(Optional.empty());
        assertThat(sender.send(user, job, () -> {
            throw new AssertionError("no handoff without a verified address");
        })).isFalse();
    }

    @Test
    void productionRequiresHttpsEvenWhenLocalModeIsOptedInForARemoteRelay() {
        assertThatThrownBy(() -> send(sender("http://localhost:3000", true)))
                .isInstanceOf(NotificationEmailSender.TransportUnavailable.class);
        assertThatThrownBy(() -> send(sender("http://app.example.test", false)))
                .isInstanceOf(NotificationEmailSender.TransportUnavailable.class);
        verifyNoInteractions(smtp);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " \t")
    void productionRequiresBothSmtpCredentials(String missing) {
        transport.setUsername(missing);
        assertThatThrownBy(() -> send(sender)).isInstanceOf(NotificationEmailSender.TransportUnavailable.class);

        transport.setUsername("fixture-user");
        transport.setPassword(missing);
        assertThatThrownBy(() -> send(sender)).isInstanceOf(NotificationEmailSender.TransportUnavailable.class);
        verifyNoInteractions(smtp);
    }

    @ParameterizedTest
    @ValueSource(strings = {"mail.smtp.auth", "mail.smtp.starttls.enable", "mail.smtp.starttls.required",
            "mail.smtp.ssl.checkserveridentity"})
    void productionRequiresAuthenticatedStartTlsWithServerIdentity(String property) {
        transport.getJavaMailProperties().remove(property);

        assertThatThrownBy(() -> send(sender)).isInstanceOf(NotificationEmailSender.TransportUnavailable.class);
        verifyNoInteractions(smtp);
    }

    @Test
    void productionRejectsTrustOverrideAndDebug() {
        var properties = transport.getJavaMailProperties();
        properties.setProperty("mail.smtp.ssl.trust", "*");
        assertThatThrownBy(() -> send(sender)).isInstanceOf(NotificationEmailSender.TransportUnavailable.class);

        properties.remove("mail.smtp.ssl.trust");
        transport.getSession().setDebug(true);
        assertThatThrownBy(() -> send(sender)).isInstanceOf(NotificationEmailSender.TransportUnavailable.class);
        verifyNoInteractions(smtp);
    }

    @Test
    void localMailpitAllowsHttpLoopbackOnlyWithExplicitOptIn() {
        transport.setHost("mailpit");
        transport.setUsername(null);
        transport.setPassword(null);
        transport.getJavaMailProperties().clear();
        String localOrigin = "http://localhost:3000";

        assertThatThrownBy(() -> send(sender(localOrigin, false)))
                .isInstanceOf(NotificationEmailSender.TransportUnavailable.class);
        assertThatThrownBy(() -> send(sender("http://app.example.test", true)))
                .isInstanceOf(NotificationEmailSender.TransportUnavailable.class);
        verifyNoInteractions(smtp);

        assertThat(send(sender(localOrigin, true))).isTrue();
        verify(smtp).send(eq(transport), any(MimeMessage.class), anyLong());
    }

    @ParameterizedTest
    @ValueSource(ints = {451, 530, 534, 535, 538})
    void transientAndAuthenticationSmtpRepliesAreRetryable(int code) {
        failWith(new SMTPSendFailedException("MAIL FROM", code, "private relay response", null, null, null, null));

        assertThatThrownBy(() -> send(sender)).isInstanceOf(NotificationEmailSender.TransportUnavailable.class)
                .hasNoCause().hasMessage(null);
    }

    @Test
    void nestedAuthenticationFailureTakesPrecedenceOverPermanentReply() {
        var rejected = new SMTPSendFailedException("MAIL FROM", 550, "private relay response",
                new AuthenticationFailedException("private auth response"), null, null, null);
        failWith(rejected);

        assertThatThrownBy(() -> send(sender)).isInstanceOf(NotificationEmailSender.TransportUnavailable.class)
                .hasNoCause().hasMessage(null);
    }

    @Test
    void permanentRecipientRejectionStaysPermanent() throws Exception {
        var rejected = new SMTPAddressFailedException(new InternetAddress("one@example.test"), "RCPT TO", 550,
                "private relay response");
        failWith(rejected);

        assertThatThrownBy(() -> send(sender)).isInstanceOf(NotificationEmailSender.PermanentFailure.class)
                .hasNoCause().hasMessage(null);
    }

    private NotificationEmailSender sender(String origin, boolean allowLocal) {
        return new NotificationEmailSender(auth, () -> transport, smtp, new SimpleMeterRegistry(), origin,
                "DevFlow <mail@example.test>", allowLocal);
    }

    private boolean send(NotificationEmailSender sender) {
        when(auth.findVerifiedEmail(user)).thenReturn(Optional.of("one@example.test"));
        var detail = new NotificationEmailSender.Detail(Category.MENTION, UUID.randomUUID(), UUID.randomUUID(), null);
        var delivery = new NotificationEmailSender.Delivery(false, Map.of(), List.of(detail), 1, "en");
        return sender.send(user, job, () -> new NotificationEmailSender.Handoff(delivery, Long.MAX_VALUE));
    }

    private void failWith(MessagingException exception) {
        doThrow(new MailSendException(Map.of(job, exception)))
                .when(smtp).send(eq(transport), any(MimeMessage.class), anyLong());
    }

    private static JavaMailSenderImpl relay() {
        var relay = new JavaMailSenderImpl();
        relay.setHost("smtp.example.test");
        relay.setUsername("fixture-user");
        relay.setPassword("fixture-password");
        var properties = relay.getJavaMailProperties();
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.starttls.enable", "true");
        properties.setProperty("mail.smtp.starttls.required", "true");
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        return relay;
    }
}
