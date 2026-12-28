package io.devflow.auth.internal.verification;

import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.EmailLanguage;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class ExistingAccountEmailSenderTest {

    @SuppressWarnings("unchecked")
    private static ObjectProvider<JavaMailSender> providerOf(JavaMailSender sender) {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        return provider;
    }

    @Test
    void sendsEscapedHtmlAndPlainTextWithLoginAndForgotPasswordLinks() throws Exception {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        AuthMetrics metrics = mock(AuthMetrics.class);
        VerificationProperties props = new VerificationProperties();
        props.setFrontendBaseUrl("https://devflow.example");
        props.setMailFrom("DevFlow <no-reply@devflow.example>");
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));

        ExistingAccountEmailSender sender = new ExistingAccountEmailSender(providerOf(mailSender), props, metrics);
        sender.send(new ExistingAccountRegistrationEmailRequestedEvent(
                UUID.randomUUID(), "owner@devflow.example", "Alex <script>", EmailLanguage.EN));

        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        MimeMessage message = captor.getValue();
        message.saveChanges();
        assertThat(message.getAllRecipients()[0].toString()).isEqualTo("owner@devflow.example");
        Multipart root = (Multipart) message.getContent();
        String html = part(root, "text/html");
        String text = part(root, "text/plain");
        assertThat(html).contains("https://devflow.example/login")
                .contains("https://devflow.example/forgot-password")
                .contains("&lt;script&gt;")
                .doesNotContain("<script>")
                .doesNotContain("token=");
        assertThat(text).contains("https://devflow.example/login")
                .contains("https://devflow.example/forgot-password")
                .doesNotContain("token=");
        verify(metrics).existingAccountEmail("sent");
    }

    @Test
    void writesTheEmailInVietnamese() throws Exception {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        MimeMessage message = new MimeMessage((Session) null);
        when(mailSender.createMimeMessage()).thenReturn(message);

        new ExistingAccountEmailSender(providerOf(mailSender), new VerificationProperties(), mock(AuthMetrics.class))
                .send(new ExistingAccountRegistrationEmailRequestedEvent(
                        UUID.randomUUID(), "owner@devflow.example", "Lan", EmailLanguage.VI));

        message.saveChanges();
        assertThat(message.getSubject()).isEqualTo("Có người vừa đăng ký DevFlow bằng email của bạn");
        for (String type : new String[] {"text/plain", "text/html"}) {
            assertThat(part((Multipart) message.getContent(), type))
                    .contains("Chào Lan", "/login", "/forgot-password").doesNotContain("{{");
        }
    }

    @Test
    void fallbackLogsNeverContainRecipientAddress(CapturedOutput output) {
        AuthMetrics metrics = mock(AuthMetrics.class);
        ExistingAccountEmailSender sender = new ExistingAccountEmailSender(
                providerOf(null), new VerificationProperties(), metrics);

        sender.sendFallback(
                new ExistingAccountRegistrationEmailRequestedEvent(
                        UUID.randomUUID(), "secret-owner@devflow.example", "Owner", EmailLanguage.EN),
                new MailSendException("SMTP rejected secret-owner@devflow.example"));

        verify(metrics).existingAccountEmail("failed");
        assertThat(output).doesNotContain("secret-owner@devflow.example");
    }

    private static String part(Multipart multipart, String mimeType) throws Exception {
        for (int i = 0; i < multipart.getCount(); i++) {
            Part part = multipart.getBodyPart(i);
            if (part.isMimeType(mimeType)) {
                return part.getContent().toString();
            }
            if (part.getContent() instanceof Multipart nested) {
                String found = part(nested, mimeType);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
