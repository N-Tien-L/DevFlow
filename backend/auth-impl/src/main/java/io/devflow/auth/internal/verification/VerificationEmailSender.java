package io.devflow.auth.internal.verification;

import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.EmailLanguage;
import io.devflow.auth.internal.support.LogMasking;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Renders and delivers the account verification email over SMTP.
 *
 * <p>Wrapped by Resilience4j: transient SMTP failures are retried with exponential backoff, and a
 * circuit breaker stops hammering a provider that is down. Exhausted retries end in
 * {@link #sendFallback}, which records the failure; the user can always request a resend.
 */
@Component
public class VerificationEmailSender {

    static final String RESILIENCE_NAME = "verificationEmail";

    private static final Logger log = LoggerFactory.getLogger(VerificationEmailSender.class);

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final VerificationProperties properties;
    private final AuthMetrics metrics;
    private final Clock clock;
    private final Map<EmailLanguage, Template> templates;

    private record Template(String subject, String html, String text) {}

    public VerificationEmailSender(
            ObjectProvider<JavaMailSender> mailSenderProvider,
            VerificationProperties properties,
            AuthMetrics metrics,
            Clock clock) {
        this.mailSenderProvider = mailSenderProvider;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
        this.templates = Map.of(
                EmailLanguage.EN, load(EmailLanguage.EN, "Verify your DevFlow account"),
                EmailLanguage.VI, load(EmailLanguage.VI, "Xác minh tài khoản DevFlow của bạn"));
    }

    @Retry(name = RESILIENCE_NAME, fallbackMethod = "sendFallback")
    @CircuitBreaker(name = RESILIENCE_NAME)
    public void send(VerificationEmailRequestedEvent event) {
        JavaMailSender mailSender = mailSenderProvider.getIfAvailable();
        if (mailSender == null) {
            metrics.verificationEmail("failed");
            log.warn("No mail sender configured (spring.mail.host); verification email for user {} not sent",
                    event.userId());
            return;
        }

        Template template = templates.get(event.language());
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(properties.getMailFrom());
            helper.setTo(event.email());
            helper.setSubject(template.subject());
            helper.setText(render(template.text(), event, false), render(template.html(), event, true));
            mailSender.send(message);
        } catch (MessagingException e) {
            // Malformed message (e.g. bad sender address config): not transient, so do not retry.
            metrics.verificationEmail("failed");
            log.error("Could not build verification email for user {}: {}",
                    event.userId(), LogMasking.describeFailure(e));
            return;
        }

        metrics.verificationEmail("sent");
        log.info("Verification email sent to {} (user {})", LogMasking.maskEmail(event.email()), event.userId());
    }

    @SuppressWarnings("unused") // invoked reflectively by Resilience4j
    void sendFallback(VerificationEmailRequestedEvent event, Throwable cause) {
        metrics.verificationEmail("failed");
        log.error("Verification email delivery failed for user {} after retries: {}",
                event.userId(), LogMasking.describeFailure(cause));
    }

    String buildVerificationUrl(String rawToken) {
        return UriComponentsBuilder.fromUriString(properties.getFrontendBaseUrl())
                .path("/verify-email")
                .queryParam("token", rawToken)
                .build()
                .toUriString();
    }

    private String render(String template, VerificationEmailRequestedEvent event, boolean html) {
        String url = buildVerificationUrl(event.rawToken());
        String name = event.fullName();
        long hours = Math.max(1, Duration.between(clock.instant(), event.expiresAt()).toHours());
        return template
                .replace("{{fullName}}", html ? HtmlUtils.htmlEscape(name) : name)
                .replace("{{verifyUrl}}", html ? HtmlUtils.htmlEscape(url) : url)
                .replace("{{expiresInHours}}", String.valueOf(hours));
    }

    private static Template load(EmailLanguage language, String subject) {
        return new Template(subject, loadTemplate(language.template("verify-email", "html")),
                loadTemplate(language.template("verify-email", "txt")));
    }

    private static String loadTemplate(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Missing email template: " + path, e);
        }
    }
}
