package io.devflow.notification.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message.RecipientType;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

@Component
class NotificationEmailSender {
    /** @param title as the user wrote it, or null when it could not be read */
    record Detail(Category category, UUID board, UUID task, String title) {}
    record Delivery(boolean digest, Map<Category, Long> counts, List<Detail> details, long total,
            String language) {}
    record Handoff(Delivery delivery, long expiresNanos) {}

    static final class PermanentFailure extends RuntimeException {}
    static final class TransportUnavailable extends RuntimeException {}

    private static final Set<String> LOCAL_SMTP = Set.of("localhost", "127.0.0.1", "::1", "mailpit");
    private static final Set<String> LOCAL_FRONTEND = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final String UTF8 = StandardCharsets.UTF_8.name();

    private final Function<UUID, Optional<String>> verifiedEmail;
    private final Supplier<JavaMailSender> mail;
    private final NotificationSmtpTransport smtp;
    private final CircuitBreaker breaker;
    private final URI origin;
    private final InternetAddress from;
    private final boolean allowLocal;

    @Autowired
    NotificationEmailSender(AuthApi auth, ObjectProvider<JavaMailSender> mail, NotificationSmtpTransport smtp,
            MeterRegistry metrics,
            @Value("${devflow.verification.frontend-base-url:http://localhost:5173}") String origin,
            @Value("${devflow.verification.mail-from:DevFlow <no-reply@devflow.local>}") String from,
            @Value("${devflow.notification.email.allow-insecure-local:false}") boolean allowLocal) {
        this(auth, (Supplier<JavaMailSender>) mail::getIfAvailable, smtp, metrics, origin, from, allowLocal);
    }

    NotificationEmailSender(AuthApi auth, Supplier<JavaMailSender> mail, NotificationSmtpTransport smtp, MeterRegistry metrics,
            String origin, String from, boolean allowLocal) {
        this(auth::findVerifiedEmail, mail, smtp, metrics, origin, from, allowLocal);
    }

    NotificationEmailSender(Function<UUID, Optional<String>> verifiedEmail, Supplier<JavaMailSender> mail,
            NotificationSmtpTransport smtp, MeterRegistry metrics, String origin, String from, boolean allowLocal) {
        this.verifiedEmail = verifiedEmail;
        this.mail = mail;
        this.smtp = smtp;
        this.origin = validateOrigin(origin);
        try {
            this.from = singleAddress(from, true);
        } catch (MessagingException | PermanentFailure invalid) {
            throw new IllegalArgumentException("Invalid MAIL_FROM address");
        }
        this.allowLocal = allowLocal;
        this.breaker = CircuitBreaker.of("notificationEmail", CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(3)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMinutes(1))
                .permittedNumberOfCallsInHalfOpenState(1)
                .ignoreExceptions(PermanentFailure.class)
                .build());
        metrics.gauge("devflow.notification.email.breaker", breaker,
                value -> value.getState() == CircuitBreaker.State.CLOSED ? 0 : 1);
    }

    boolean send(UUID recipient, UUID job, Supplier<Handoff> handoff) {
        var verified = verifiedEmail.apply(recipient);
        if (verified.isEmpty()) {
            return false;
        }
        JavaMailSender transport = mail.get();
        validateTransport(transport);
        MimeMessage message = transport.createMimeMessage();
        // Resolve transport and account details first. A setting committed while they load applies to this send.
        Handoff authorized = handoff.get();
        if (authorized.delivery().total() == 0) {
            return false;
        }
        populate(message, job, verified.get(), authorized.delivery());
        breaker.executeRunnable(() -> {
            try {
                smtp.send(transport, message, authorized.expiresNanos());
            } catch (RuntimeException failure) {
                if (permanent(failure)) {
                    throw new PermanentFailure();
                }
                // Transport responses can repeat credentials, addresses, and message fragments.
                throw new TransportUnavailable();
            }
        });
        return true;
    }

    MimeMessage message(JavaMailSender transport, UUID job, String recipient, Delivery delivery) {
        MimeMessage message = transport.createMimeMessage();
        populate(message, job, recipient, delivery);
        return message;
    }

    private void populate(MimeMessage message, UUID job, String recipient, Delivery delivery) {
        var words = NotificationEmailText.in(delivery.language());
        try {
            InternetAddress address = singleAddress(recipient, false);
            message.setFrom(from);
            message.setRecipient(RecipientType.TO, address);
            message.setSubject(delivery.digest() ? words.digestSubject()
                    : "DevFlow: " + words.label(delivery.details().getFirst().category()), UTF8);

            var text = new StringBuilder();
            var html = new StringBuilder("<html lang=\"" + words.language() + "\"><body>");
            if (delivery.digest()) {
                text.append(words.digestHeading()).append('\n');
                html.append("<h1>").append(escape(words.digestHeading())).append("</h1><ul>");
                for (Category category : Category.values()) {
                    Long count = delivery.counts().get(category);
                    if (count != null) {
                        line(text, html, words, words.label(category) + " (" + count + ")", null);
                    }
                }
                html.append("</ul>");
            }
            html.append("<ul>");
            for (Detail item : delivery.details()) {
                String tab = item.category() == Category.CI_FAILURE ? "&tab=ai" : "";
                String url = origin.resolve("/boards/" + item.board() + "?task=" + item.task() + tab).toASCIIString();
                String title = NotificationEmailText.safeTitle(item.title());
                String label = words.label(item.category());
                line(text, html, words, title.isEmpty() ? label : label + ": " + title, url);
            }
            if (delivery.total() > delivery.details().size()) {
                line(text, html, words, words.more(), origin.resolve("/boards").toASCIIString());
            }
            html.append("</ul></body></html>");

            var plain = new MimeBodyPart();
            plain.setText(text.toString(), UTF8);
            var rich = new MimeBodyPart();
            rich.setText(html.toString(), UTF8, "html");
            var multipart = new MimeMultipart("alternative");
            multipart.addBodyPart(plain);
            multipart.addBodyPart(rich);
            message.setContent(multipart);
            message.saveChanges();
            // JavaMailSenderImpl preserves this explicit ID across its own saveChanges call.
            message.setHeader("Message-ID", "<" + job + "@" + origin.getHost() + ">");
        } catch (MessagingException exception) {
            throw new PermanentFailure();
        }
    }

    private static void line(StringBuilder text, StringBuilder html, NotificationEmailText words, String label, String url) {
        text.append(label);
        html.append("<li>").append(escape(label));
        if (url != null) {
            text.append(" — ").append(url);
            html.append(" — <a href=\"").append(escape(url)).append("\">")
                    .append(escape(words.open())).append("</a>");
        }
        text.append('\n');
        html.append("</li>");
    }

    /** Naming the charset leaves Vietnamese letters as they are. */
    private static String escape(String value) {
        return HtmlUtils.htmlEscape(value, UTF8);
    }

    private static InternetAddress singleAddress(String value, boolean displayNameAllowed) throws MessagingException {
        if (value == null || value.length() > 320 || value.chars().anyMatch(Character::isISOControl)) {
            throw new PermanentFailure();
        }
        InternetAddress[] parsed = InternetAddress.parse(value, true);
        if (parsed.length != 1 || parsed[0].isGroup()
                || !displayNameAllowed && (!value.equals(parsed[0].getAddress()) || parsed[0].getPersonal() != null)) {
            throw new PermanentFailure();
        }
        parsed[0].validate();
        return parsed[0];
    }

    private static URI validateOrigin(String value) {
        URI uri = URI.create(value);
        if (uri.getScheme() == null || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || !Set.of("", "/").contains(uri.getRawPath())
                || !Set.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Invalid notification frontend origin");
        }
        return uri;
    }

    private void validateTransport(JavaMailSender transport) {
        if (transport == null) {
            throw new TransportUnavailable();
        }
        if (transport instanceof JavaMailSenderImpl smtp) {
            var session = smtp.getSession();
            var properties = session.getProperties();
            if (session.getDebug() || Boolean.parseBoolean(properties.getProperty("mail.debug"))
                    || properties.containsKey("mail.smtp.ssl.trust") || properties.getProperty("mail.smtp.ssl.trust") != null) {
                throw new TransportUnavailable();
            }
            String host = smtp.getHost();
            boolean local = allowLocal && host != null && LOCAL_SMTP.contains(host.toLowerCase(Locale.ROOT));
            boolean https = "https".equalsIgnoreCase(origin.getScheme());
            if (local && (https || LOCAL_FRONTEND.contains(origin.getHost().toLowerCase(Locale.ROOT)))) {
                return;
            }
            if (!https || !StringUtils.hasText(smtp.getUsername()) || !StringUtils.hasText(smtp.getPassword())
                    || !enabled(properties, "mail.smtp.auth")
                    || !enabled(properties, "mail.smtp.starttls.enable")
                    || !enabled(properties, "mail.smtp.starttls.required")
                    || !enabled(properties, "mail.smtp.ssl.checkserveridentity")) {
                throw new TransportUnavailable();
            }
        }
    }

    private static boolean enabled(Properties properties, String key) {
        // The transport copies explicit session properties for each attempt.
        return properties.get(key) instanceof String value && Boolean.parseBoolean(value);
    }

    private static boolean permanent(RuntimeException failure) {
        var pending = new ArrayDeque<Throwable>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(failure);
        boolean rejected = false;
        while (!pending.isEmpty() && seen.size() < 20) {
            var current = pending.removeFirst();
            if (!seen.add(current)) {
                continue;
            }
            int code = switch (current) {
                case SMTPAddressFailedException addressFailure -> addressFailure.getReturnCode();
                case SMTPSendFailedException sendFailure -> sendFailure.getReturnCode();
                default -> 0;
            };
            // Relay authentication can fail for every recipient until the connection or credentials are fixed.
            if (current instanceof MailAuthenticationException || current instanceof AuthenticationFailedException
                    || code == 530 || code == 534 || code == 535 || code == 538) {
                return false;
            }
            rejected |= code >= 500 && code < 600;
            if (current instanceof MailSendException errors) {
                pending.addAll(List.of(errors.getMessageExceptions()));
            }
            if (current instanceof MessagingException messaging && messaging.getNextException() != null) {
                pending.add(messaging.getNextException());
            }
            if (current.getCause() != null) {
                pending.add(current.getCause());
            }
        }
        return rejected && pending.isEmpty();
    }
}
