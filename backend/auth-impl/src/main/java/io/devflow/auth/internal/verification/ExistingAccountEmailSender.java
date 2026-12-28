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
 * Sends the "account already exists" notification when someone registers an active account's email.
 * Shares the {@code verificationEmail} Resilience4j retry and circuit breaker configuration.
 */
@Component
public class ExistingAccountEmailSender {

    static final String RESILIENCE_NAME = VerificationEmailSender.RESILIENCE_NAME;

    private static final Logger log = LoggerFactory.getLogger(ExistingAccountEmailSender.class);

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final VerificationProperties properties;
    private final AuthMetrics metrics;
    private final Map<EmailLanguage, Template> templates;

    private record Template(String subject, String html, String text) {}

    public ExistingAccountEmailSender(
            ObjectProvider<JavaMailSender> mailSenderProvider,
            VerificationProperties properties,
            AuthMetrics metrics) {
        this.mailSenderProvider = mailSenderProvider;
        this.properties = properties;
        this.metrics = metrics;
        this.templates = Map.of(
                EmailLanguage.EN, load(EmailLanguage.EN, "Someone tried to register with your DevFlow email"),
                EmailLanguage.VI, load(EmailLanguage.VI, "Có người vừa đăng ký DevFlow bằng email của bạn"));
    }

    @Retry(name = RESILIENCE_NAME, fallbackMethod = "sendFallback")
    @CircuitBreaker(name = RESILIENCE_NAME)
    public void send(ExistingAccountRegistrationEmailRequestedEvent event) {
        JavaMailSender mailSender = mailSenderProvider.getIfAvailable();
        if (mailSender == null) {
            metrics.existingAccountEmail("failed");
            log.warn("No mail sender configured (spring.mail.host); existing-account email for user {} not sent",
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
            metrics.existingAccountEmail("failed");
            log.error("Could not build existing-account email for user {}: {}",
                    event.userId(), LogMasking.describeFailure(e));
            return;
        }

        metrics.existingAccountEmail("sent");
        log.info("Existing-account email sent for user {}", event.userId());
    }

    @SuppressWarnings("unused") // invoked reflectively by Resilience4j
    void sendFallback(ExistingAccountRegistrationEmailRequestedEvent event, Throwable cause) {
        metrics.existingAccountEmail("failed");
        log.error("Existing-account email delivery failed for user {} after retries: {}",
                event.userId(), LogMasking.describeFailure(cause));
    }

    String buildLoginUrl() {
        return UriComponentsBuilder.fromUriString(properties.getFrontendBaseUrl())
                .path("/login")
                .build()
                .toUriString();
    }

    String buildForgotPasswordUrl() {
        return UriComponentsBuilder.fromUriString(properties.getFrontendBaseUrl())
                .path("/forgot-password")
                .build()
                .toUriString();
    }

    private String render(String template, ExistingAccountRegistrationEmailRequestedEvent event, boolean html) {
        String name = event.fullName();
        String loginUrl = buildLoginUrl();
        String forgotPasswordUrl = buildForgotPasswordUrl();
        return template
                .replace("{{fullName}}", html ? HtmlUtils.htmlEscape(name) : name)
                .replace("{{loginUrl}}", html ? HtmlUtils.htmlEscape(loginUrl) : loginUrl)
                .replace("{{forgotPasswordUrl}}", html ? HtmlUtils.htmlEscape(forgotPasswordUrl) : forgotPasswordUrl);
    }

    private static Template load(EmailLanguage language, String subject) {
        return new Template(subject, loadTemplate(language.template("account-exists", "html")),
                loadTemplate(language.template("account-exists", "txt")));
    }

    private static String loadTemplate(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Missing email template: " + path, e);
        }
    }
}
